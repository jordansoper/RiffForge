#!/usr/bin/env python3
"""Builds the instrument packs in app/src/main/assets/instruments from openly licensed recordings.

    python3 -I tools/build_instruments.py <folder holding the clones> <output folder> [instrument ...]

Needs numpy, scipy and soundfile, and clones of these repositories:
    freepats/electric-guitar-FSBS-direct            (CC0)       guitar
    sfzinstruments/karoryfer.emilyguitar            (CC0)       muted strings
    sfzinstruments/karoryfer.growlybass             (CC0)       bass, pick scrapes
    sfzinstruments/karoryfer.big-rusty-drums        (CC0)       drums
    sfzinstruments/SalamanderGrandPiano             (CC BY 3.0) piano
    sfzinstruments/jlearman.jRhodes3c               (CC BY 4.0) electric piano

A pack is a text index, a blank line, then FLAC files end to end. Each index line is
    kind note cents velocity gain loopStart loopEnd offset size
where velocity is the highest (0-127) the recording serves, and cents is how sharp it is.
"""
import io, re, struct, sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path
import numpy as np
import soundfile as sf
from scipy.signal import resample_poly, sosfilt

NOTE, DEAD, SCRAPE = 0, 1, 2
STEPS = {'c': 0, 'd': 2, 'e': 4, 'f': 5, 'g': 7, 'a': 9, 'b': 11}
RATE = 44100
# Peak level of a full-force hit.
KIT = {36: 0.95, 38: 0.95, 40: 0.95, 37: 0.4, 42: 0.4, 44: 0.25, 46: 0.45, 49: 0.95, 57: 0.6, 52: 0.45, 51: 0.45, 53: 0.4}


def midi(name, middle_c=4):
    m = re.fullmatch(r'([a-g])([#b]?)(\d)', name.lower())
    return STEPS[m[1]] + {'#': 1, 'b': -1, '': 0}[m[2]] + 12 * (int(m[3]) + 5 - middle_c)


def read(path):
    x, rate = sf.read(path, always_2d=True)
    if rate != RATE:
        g = np.gcd(rate, RATE)
        x = resample_poly(x, RATE // g, rate // g, axis=0)
    return x


def biquad(kind, hz, q, db=0.0):
    a, w = 10 ** (db / 40), 2 * np.pi * hz / RATE
    c, s = np.cos(w), np.sin(w) / (2 * q)
    if kind == 'peak': b, d = [1 + s * a, -2 * c, 1 - s * a], [1 + s / a, -2 * c, 1 - s / a]
    elif kind == 'high': b, d = [(1 + c) / 2, -(1 + c), (1 + c) / 2], [1 + s, -2 * c, 1 - s]
    else:  # high shelf
        r = 2 * np.sqrt(a) * s
        b = [a * ((a + 1) + (a - 1) * c + r), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - r)]
        d = [(a + 1) - (a - 1) * c + r, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - r]
    return np.concatenate([b, d]) / d[0]


def period_cents(m, f0, at, length):
    """Pitch around `at` seconds against f0, by autocorrelation. None where there is no clear pitch."""
    x = m[int(at * RATE):int((at + length) * RATE)]
    lo, hi = int(RATE / f0 / 1.075), int(RATE / f0 * 1.075) + 2
    n = len(x) - hi
    if n < hi: return None
    r = np.array([(x[:n] * x[k:k + n]).sum() / np.sqrt((x[:n] ** 2).sum() * (x[k:k + n] ** 2).sum() + 1e-20) for k in range(lo, hi)])
    i = int(np.argmax(r[1:-1])) + 1
    if r[i] < 0.8: return None
    d = (r[i - 1] - r[i + 1]) / (2 * (r[i - 1] - 2 * r[i] + r[i + 1]))
    return 1200 * np.log2(RATE / (lo + i + d) / f0)


def tame(x, note):
    """Tunes a string. One hit hard starts sharp, by most of a semitone on a slack bass, and
    settles over a second. Keeps a little of that, since it is part of the sound."""
    f0 = 440 * 2 ** ((note - 69) / 12)
    m = x.mean(1)
    length = max(0.12, 9 / f0)
    points = [(t + length / 2, c) for t in (.02, .08, .16, .28, .45, .7, 1, 1.4, 2) if (c := period_cents(m, f0, t, length)) is not None]
    if len(points) < 3: return x, 0
    t, c = np.array(points).T
    best = None
    for tau in np.geomspace(0.15, 1.5, 16):  # settled pitch plus an exponential fall
        fit = np.linalg.lstsq(np.stack([np.ones_like(t), np.exp(-t / tau)], 1), c, rcond=None)[0]
        error = np.abs(fit[0] + fit[1] * np.exp(-t / tau) - c).sum()
        if best is None or error < best[0]: best = error, fit[0], fit[1], tau
    _, base, fall, tau = best
    if not -10 < fall < 200: base, fall = float(np.median(c)), 0.0
    keep = min(12.0, 0.4 * max(fall, 0)) / max(fall, 1e-9)
    n = np.arange(len(x)) / RATE
    cents = base + fall * (1 - keep) * np.exp(-n / tau)
    where = np.cumsum(2 ** (-cents / 1200)) - 1  # read slower where it was sharp
    where = where[where < len(x) - 3]
    k = where.astype(int); f = (where - k)[:, None]
    y = np.pad(x, ((1, 3), (0, 0)))
    a, b, d, e = y[k], y[k + 1], y[k + 2], y[k + 3]
    return ((((e - a) / 2 + 1.5 * (b - d)) * f + a - 2.5 * b + 2 * d - e / 2) * f + (d - a) / 2) * f + b, base + fall * 0.8


def shape(x, seconds, fade, pre=0.0004):
    """Starts just before the attack and fades the end out."""
    env = np.abs(x).max(1)
    on = max(0, int(np.argmax(env > env.max() * 0.02)) - int(pre * RATE))
    x = x[on:on + int(seconds * RATE)].copy()
    n = min(len(x), int(fade * RATE))
    x[-n:] *= (0.5 + 0.5 * np.cos(np.linspace(0, np.pi, n)))[:, None]
    k = int(0.0003 * RATE)
    x[:k] *= np.linspace(0, 1, k)[:, None]
    return x


def loudness(x, window):
    return np.sqrt((x[:int(window * RATE)] ** 2).mean()) + 1e-9


def encode(x):
    peak = np.abs(x).max()
    out = io.BytesIO()
    mono = x.shape[1] == 2 and np.allclose(x[:, 0], x[:, 1])
    sf.write(out, (x[:, :1] if mono else x) / peak * 0.98, RATE, format='FLAC', subtype='PCM_16')
    return out.getvalue(), peak / 0.98


def job(args):
    """One recording, or several microphones mixed: (index fields, how to make it)."""
    kind, notes, velocity, group, mics, seconds, fade, eq, window, tune, loop = args
    x = None
    for path, level in mics:
        y = read(path) * level
        if x is None: x = y
        else:
            n, c = min(len(x), len(y)), max(x.shape[1], y.shape[1])
            x = np.broadcast_to(x[:n], (n, c)) + np.broadcast_to(y[:n], (n, c))
    x = np.array(x)
    if eq: x = sosfilt(np.array([biquad(*e) for e in eq]), x, axis=0)
    if seconds: x = shape(x, seconds, fade)
    cents, was = 0, 0
    if tune: x, was = tame(x, notes[0][0])
    data, peak = encode(x)
    if '-v' in sys.argv and tune: print(notes[0][0], velocity, 'was sharp by %.0f' % was)
    return kind, notes, velocity, group, cents, peak, loudness(x, window), loop, data, len(x) / RATE


def recording(kind, notes, velocity, group, mics, seconds, fade=0.4, eq=(), window=0.3, tune=False, loop=None):
    return kind, notes, velocity, group, mics, seconds, fade, list(eq), window, tune, loop


def guitar(src):
    d = src / 'fsbs/samples/bridge'
    out = []
    for p in sorted(d.glob('*.wav')):
        m = re.fullmatch(r'(\w#?\d)_s(\d)(_soft)?_0(\d)', p.stem)
        note, soft, take = midi(m[1]), bool(m[3]), int(m[4])
        if take > (2 if soft else 4): continue
        top = 78 if soft else 127
        out.append(recording(NOTE, [(note, 0)], top, (note, soft), [(p, 1)], 7 if note < 60 else 4.5, 0.6, tune=True))
    for p in sorted((src / 'karoryfer.emilyguitar/noises').glob('muted*.wav')):
        string, take = int(p.stem[5]), int(p.stem[-1])
        if take <= 4: out.append(recording(DEAD, [([62, 57, 51, 45, 38][string - 1], 0)], 127, (f'dead{string}', 0), [(p, 1)], 0.4, 0.1, window=0.08))
    return out + scrapes(src)


def scrapes(src):
    return [recording(SCRAPE, [(60, 0)], 127, ('scrape' + p.stem[7], 0), [(p, 1)], 3, 0.2)
            for p in sorted((src / 'karoryfer.growlybass/scrape').glob('*_rr[12].wav'))]


# A direct bass has little of its lowest octave; an amp and a mix desk put it back.
WEIGHT = [('high', 28, .7), ('peak', 58, .7, 9), ('peak', 300, .8, -3)]


def bass(src):
    out = []
    tops = {'p': 55, 'f': 98, 'ff': 127}
    for p in sorted((src / 'karoryfer.growlybass/sustain').glob('*.wav')):
        name, layer, take = p.stem.split('_')
        note = midi(name) - 12  # named an octave above how they sound
        if layer not in tops or int(take[2:]) > (2 if layer == 'p' else 3): continue
        out.append(recording(NOTE, [(note, 0)], tops[layer], (note, layer), [(p, 1)], 5.5, 0.6, WEIGHT, tune=True))
    for p in sorted((src / 'karoryfer.emilyguitar/noises').glob('muted[1-5]_rr[1-3].wav')):
        out.append(recording(DEAD, [([50, 45, 39, 33, 26][int(p.stem[5]) - 1], 0)], 127, ('dead' + p.stem[5], 0), [(p, 1)], 0.4, 0.1, window=0.08))
    return out + scrapes(src)


def drums(src):
    root = src / 'karoryfer.big-rusty-drums/Samples'
    out = []

    def piece(notes, folder, stem, layers, takes, mics, seconds, eq=(), fade=0.3, window=0.15):
        tops = np.linspace(0, 127, len(layers) + 1)[1:].astype(int)
        for layer, top in zip(layers, tops):
            for take in range(1, takes + 1):
                paths = [(root / folder / m / f'{stem}_vl{layer}_rr{take}.flac', g) for m, g in mics]
                out.append(recording(NOTE, notes, int(top), (notes[0][0], layer), paths, seconds, fade, eq, window))

    # Voiced for metal: a clicking kick without boxiness, a snare with body and crack.
    kick = [('high', 32, .7), ('peak', 58, .9, 9), ('peak', 330, .8, -9), ('peak', 4200, .9, 9), ('shelf', 8000, .7, 4)]
    snare = [('high', 90, .7), ('peak', 200, 1.1, 3), ('peak', 520, 1.0, -4), ('peak', 4800, .8, 4), ('shelf', 9000, .7, 3)]
    tom = [('high', 45, .7), ('peak', 95, 1.0, 3), ('peak', 420, .8, -7), ('peak', 4500, .9, 6)]
    bright = [('high', 260, .7), ('shelf', 9000, .7, 2)]
    piece([(36, 0), (35, 0)], 'kick_24/kick', 'k', (4, 8, 11, 14), 4, [('kick', 1), ('oh', .25)], 0.9, kick)
    piece([(38, 0)], 'snare_14/center', 'sn_center', (3, 6, 8, 10), 4, [('top', 1), ('btm', .5), ('oh', .7)], 0.9, snare)
    piece([(40, 0)], 'snare_14/rimshot', 'sn_rims', (2, 4, 6), 4, [('top', 1), ('btm', .5), ('oh', .7)], 0.9, snare)
    piece([(37, 0)], 'snare_14/sidestick', 'sn_ss', (2, 4), 3, [('top', 1), ('oh', .6)], 0.6)
    piece([(48, 250), (50, 450)], 'tom_14/center', 't14', (2, 4, 6), 3, [('cl', 1), ('oh', .6)], 1.6, tom)
    piece([(45, 100), (47, 300)], 'tom_15/center', 't15', (2, 4, 7), 3, [('cl', 1), ('oh', .6)], 1.8, tom)
    piece([(43, 100)], 'tom_18/center', 't18', (2, 5, 8), 3, [('cl', 1), ('oh', .6)], 2.0, tom)
    piece([(41, 150)], 'tom_22/center', 't22', (2, 4, 7), 3, [('cl', 1), ('oh', .6)], 2.0, tom)
    piece([(42, 0)], 'hihat_14/tc', 'ht_tc', (2, 4, 6, 8), 4, [('cl', .6), ('oh', 1)], 0.6, bright, .1)
    piece([(44, 0)], 'hihat_14/chik', 'ht_chik', (3, 5), 3, [('cl', .6), ('oh', 1)], 0.5, bright, .1)
    piece([(46, 0)], 'hihat_14/open', 'ht_open', (2, 4, 6), 3, [('cl', .6), ('oh', 1)], 2.2, bright)
    piece([(49, 0), (55, 700)], 'crash_17/cr', 'cr', (2, 3, 5), 3, [('cl', .5), ('oh', 1)], 4.5, bright, 1.5)
    piece([(57, 0)], 'crash_sizzle_17/cr', 'crs', (2, 4, 6), 3, [('cl', .5), ('oh', 1)], 4.5, bright, 1.5)
    piece([(52, 0)], 'china_18/cn', 'cn', (2, 3, 5), 3, [('cl', .5), ('oh', 1)], 3.0, bright, 1)
    piece([(51, 0), (59, 0)], 'ride_22/rd', 'rd', (3, 6, 9), 3, [('cl', .8), ('oh', 1)], 3.0, bright, 1)
    piece([(53, 0)], 'ride_22/bl', 'rd_bl', (2, 4), 3, [('cl', .8), ('oh', 1)], 3.0, bright, 1)
    return out


def piano(src):
    out = []
    for p in sorted((src / 'SalamanderGrandPiano/Samples').glob('*v*.flac')):
        m = re.fullmatch(r'([A-G]#?\d)v(\d+)', p.stem)
        if not m or m[1][:-1] not in ('A', 'D#', 'C', 'F#'): continue
        note, layer = midi(m[1]), int(m[2])
        if m[1][:-1] in ('C', 'F#') and layer != 8: continue  # the usual middle layer gets every root
        seconds = float(np.interp(note, [21, 60, 84, 108], [9, 7, 4, 1.5]))
        out.append(recording(NOTE, [(note, 0)], {4: 50, 8: 92, 12: 127}[layer], (note, layer), [(p, 1)], seconds, seconds * .35))
    return out


def embedded_loop(path):
    head = path.read_bytes()[:8192]
    at = head.find(b'smpl')
    return struct.unpack_from('<II', head, at + 52) if at >= 0 else (0, 0)


def rhodes(src):
    d = src / 'jr/jRhodes3c-looped-flac-sfz'
    out, text = [], (d / '_jRhodes-stereo-looped.sfz').read_text(errors='replace')
    for region in re.split(r'<region>', text)[1:]:
        o = dict(re.findall(r'(\w+)=(\S+)', region))
        out.append(recording(NOTE, [(midi(o['pitch_keycenter']), 0)], int(o.get('hivel', 127)), (midi(o['pitch_keycenter']), o['sample']), [(d / o['sample'], 1)], 0, 0,
                             loop=embedded_loop(d / o['sample'])))
    return out


def build(name, src, out, pool):
    made = list(pool.map(job, {'guitar': guitar, 'bass': bass, 'drums': drums, 'piano': piano, 'rhodes': rhodes}[name](src), chunksize=4))
    # Every layer is brought to the loudness of one reference layer: the player's velocity sets
    # the level and the layer only the tone. Takes keep their small differences, and strings
    # keep their natural balance. Drums are balanced by peak instead, as a mixer would.
    loud, peaks = {}, {}
    for m in made:
        loud.setdefault(m[3], []).append(m[6])
        peaks.setdefault((m[3][0], m[2]), []).append(m[5])
    reference = {'piano': 92}.get(name, 127)
    target = {m[3][0]: np.mean(loud[m[3]]) for m in made if m[2] == reference}
    pitched = [v for k, v in target.items() if isinstance(k, int)]
    overall = 0.1 / np.mean(pitched)
    index, blobs, offset, ram = [], [], 0, 0
    for kind, notes, velocity, group, cents, peak, level, loop, data, seconds in made:
        gain = peak * target[group[0]] / np.mean(loud[group])
        if name == 'drums': gain *= KIT.get(notes[0][0], 0.8) / np.mean(peaks[group[0], 127])
        elif kind == NOTE: gain *= overall
        else: gain *= (0.12 if kind == DEAD else 0.08) / target[group[0]]
        for note, extra in notes:
            start, end = loop or (0, 0)
            index.append(f'{kind} {note} {cents - extra} {velocity} {gain:.4f} {start} {end} {offset} {len(data)}')
        blobs.append(data); offset += len(data); ram += seconds
        if '-v' in sys.argv: print(kind, notes, velocity, 'cents', cents, 'peak %.2f' % peak, 'loud %.1f dB' % (20 * np.log10(level)), 'crest %.1f' % (20 * np.log10(peak / level)), '%.1f s' % seconds)
    (out / f'{name}.pack').write_bytes(('\n'.join(index) + '\n\n').encode() + b''.join(blobs))
    print(f'{name}: {len(made)} recordings, {ram:.0f} s, {offset / 1e6:.1f} MB')


if __name__ == '__main__':
    args = [a for a in sys.argv[1:] if a != '-v']
    source, target = Path(args[0]), Path(args[1])
    target.mkdir(parents=True, exist_ok=True)
    with ProcessPoolExecutor(4) as workers:
        for instrument in args[2:] or ['guitar', 'bass', 'drums', 'piano', 'rhodes']: build(instrument, source, target, workers)
