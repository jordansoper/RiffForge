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
    sgossner/VSCO-2-CE                              (CC0)       orchestra, upright piano, organ, mallets
    freepats/spanish-classical-guitar               (CC0)       nylon guitar
    sfzinstruments/virtuosity_drums                 (CC0)       jazz kit
The drum machine is synthesised here.

A pack is a text index, a blank line, then FLAC files end to end. Each index line is
    kind note cents velocity gain loopStart loopEnd offset size
where velocity is the highest (0-127) the recording serves, and cents is how sharp it is.
"""
import io, os, re, struct, sys
os.environ.setdefault('OPENBLAS_NUM_THREADS', '1')  # its threads can hang the worker processes
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path
import numpy as np
import soundfile as sf
from scipy.signal import resample_poly, sosfilt

NOTE, DEAD, SCRAPE = 0, 1, 2
STEPS = {'c': 0, 'd': 2, 'e': 4, 'f': 5, 'g': 7, 'a': 9, 'b': 11}
RATE = 44100
SMALL = 32000  # the orchestra has next to nothing above 16 kHz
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


def period_cents(m, f0, at, length, clear=0.8):
    """Pitch around `at` seconds against f0, by autocorrelation. None where there is no clear pitch."""
    x = m[int(at * RATE):int((at + length) * RATE)]
    lo, hi = int(RATE / f0 / 1.075), int(RATE / f0 * 1.075) + 2
    n = len(x) - hi
    if n < hi: return None
    r = np.array([(x[:n] * x[k:k + n]).sum() / np.sqrt((x[:n] ** 2).sum() * (x[k:k + n] ** 2).sum() + 1e-20) for k in range(lo, hi)])
    i = int(np.argmax(r[1:-1])) + 1
    if r[i] < clear: return None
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


def encode(x, rate=RATE):
    peak = np.abs(x).max()
    out = io.BytesIO()
    mono = x.shape[1] == 2 and np.allclose(x[:, 0], x[:, 1])
    sf.write(out, (x[:, :1] if mono else x) / peak * 0.98, rate, format='FLAC', subtype='PCM_16')
    return out.getvalue(), peak / 0.98


def job(args):
    """One recording, or several microphones mixed: (index fields, how to make it)."""
    if args[-1] == 'sustain': return sustained(args)
    if args[-1] == 'machine': return machine(args)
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
    cents, was, level = 0, 0, loudness(x, window)
    if tune == 'measure': cents = sharpness(x, notes[0][0], (.15, .3, .5))  # kept as it is, and played that much lower
    elif tune: x, was = tame(x, notes[0][0])
    if small := loop == 'small': x, loop = resample_poly(x, SMALL // 100, RATE // 100, axis=0), None
    data, peak = encode(x, SMALL if small else RATE)
    if '-v' in sys.argv and tune: print(notes[0][0], velocity, 'was sharp by %.0f' % was)
    return kind, notes, velocity, group, cents, peak, level, loop, data, len(x) / (SMALL if small else RATE)


def sharpness(x, note, at):
    f0 = 440 * 2 ** ((note - 69) / 12)
    m = x.mean(1)
    found = [c for t in at if (c := period_cents(m, f0, t, max(0.12, 9 / f0), 0.4)) is not None]
    return float(np.median(found)) if found else 0.0


def sustained(args):
    """A bowed or blown note, made to go on for as long as it is held."""
    kind, notes, velocity, group, mics, seconds, *_ = args
    x = read(mics[0][0]) * mics[0][1]
    if any(one in str(mics[0][0]) for one in ('Brass', 'Woodwinds', 'Solo Violin')): x = x[:, [int(np.argmax((x ** 2).sum(0)))]]
    x = sosfilt(np.array([biquad('high', 0.6 * 440 * 2 ** ((notes[0][0] - 69) / 12), .7)]), x, axis=0)
    cents = sharpness(x[int(np.argmax(np.abs(x).max(1) > np.abs(x).max() * .3)):], notes[0][0], (.5, .8, 1.1, 1.4, 1.7))
    x = resample_poly(x, SMALL // 100, RATE // 100, axis=0)
    hop = SMALL // 100
    level = np.sqrt(np.convolve((x ** 2).mean(1), np.ones(4 * hop) / (4 * hop), 'same'))
    steady = np.median(level[level > level.max() * .3])
    # Players swell into a note. Keys should speak sooner, so it starts when a quarter of the way there.
    on = max(0, int(np.argmax(level > steady * .25)) - hop)
    x = x[on:].copy()
    n = 2 * hop
    x[:n] *= np.sin(np.linspace(0, np.pi / 2, n))[:, None] ** 2
    end = int(np.argmax(np.append(level[on + SMALL // 2:] < steady * .35, True))) + SMALL // 2 - hop  # where the player lets go
    end = min(end, len(x), int(seconds * SMALL))
    first = min(int(.95 * SMALL), int(.4 * end))
    fade = min(int(.3 * SMALL), int(.8 * first))
    longest = end - first; shortest = max(fade, int(.7 * longest))
    # From the loop on, the level is held where it was, which leaves vibrato but no dying away.
    slow = np.sqrt(np.convolve(np.pad((x ** 2).mean(1), int(.2 * SMALL), 'edge'), np.ones(int(.4 * SMALL) + 1) / int(.4 * SMALL), 'valid'))[:len(x)]
    hold = slow[first - fade] / np.maximum(slow[first - fade:first + longest], slow.max() * .05)
    x = x[:first + longest].copy()
    x[first - fade:] *= np.clip(hold, .3, 3)[:, None]
    # The loop ends where the wave looks most as it did before the loop began, then blends into that.
    m = x.mean(1); a = m[first - fade:first]
    ea = np.sqrt((a ** 2).sum())
    r = np.fft.irfft(np.fft.rfft(m[first + shortest - fade:], 1 << 18) * np.conj(np.fft.rfft(a, 1 << 18)))[:longest - shortest + 1]
    energy = np.convolve(m[first + shortest - fade:] ** 2, np.ones(fade), 'valid')[:len(r)]
    alike = r[:len(energy)] / (ea * np.sqrt(energy) + 1e-12)
    at = int(np.argmax(alike)); c = float(np.clip(alike[at], 0, 1))
    stop = first + shortest + at
    o = np.linspace(1, 0, fade, endpoint=False)[:, None]; i = 1 - o
    blend = (x[stop - fade:stop] * o + x[first - fade:first] * i) / np.sqrt(o * o + i * i + 2 * o * i * c)
    x = np.concatenate([x[:stop - fade], blend, x[first:first + 8]])  # a few frames past the end, for the interpolator
    data, peak = encode(x, SMALL)
    if '-v' in sys.argv: print(notes[0][0], velocity, 'loop alike %.2f, %.2f s' % (c, (stop - first) / SMALL))
    return kind, notes, velocity, group, cents, peak, np.sqrt((x[first:stop] ** 2).mean()), (first, stop), data, len(x) / SMALL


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


# --- The orchestra and friends ---------------------------------------------------------------

def orchestral(src, folder, layers, take='', shift=12, seconds=3.4, lowest=0, highest=127, **more):
    """Notes named in the file, `shift` semitones below how they sound. `layers` maps a pattern to the top velocity."""
    out = []
    for p in sorted((src / 'VSCO-2-CE' / folder).glob('*.wav')):
        m = re.search(r'(?:^|_)([A-G]#?\d)(?:_(.*))?$', p.stem)
        top = next((t for pattern, t in layers.items() if re.match(pattern, m[2] or '')), None) if m else None
        if top is None or not re.search(take, p.stem): continue
        note = midi(m[1]) + shift
        if not lowest <= note <= highest: continue
        kept = dict(loop='small', tune='measure', **more) if more else dict(loop='sustain')
        out.append(recording(NOTE, [(note, 0)], top, (note, top), [(p, 1)], seconds, **kept))
    return out


def strings(src):  # the four sections, each where it sounds best
    v = {'v1': 70, 'v[23]': 127}
    return (orchestral(src, 'Strings/Solo Contrabass/SusVib', v, highest=35) + orchestral(src, 'Strings/Cello Section/susvib', v, '_1$', lowest=36, highest=54) +
            orchestral(src, 'Strings/Viola Section/susvib', v, lowest=55, highest=59) + orchestral(src, 'Strings/Violin Section/susVib', v, lowest=60))


def pizzicato(src):
    v = {'v1': 70, 'v[23]': 127}; o = dict(seconds=1.6, fade=.5, window=.12)
    return (orchestral(src, 'Strings/Solo Contrabass/Pizz', v, highest=35, **o) + orchestral(src, 'Strings/Cello Section/pizzT', v, lowest=36, highest=54, **o) +
            orchestral(src, 'Strings/Viola Section/pizz', v, lowest=55, highest=59, **o) + orchestral(src, 'Strings/Violin Section/Pizz', v, lowest=60, **o))


def uprightbass(src):
    made = orchestral(src, 'Strings/Solo Contrabass/Pizz', {'v1': 90, 'v3': 127}, seconds=4, fade=1.2, eq=[('high', 30, .7), ('peak', 80, .8, 3)])
    dead = [recording(DEAD, [([50, 45, 39, 33, 26][int(p.stem[5]) - 1], 0)], 127, ('dead' + p.stem[5], 0), [(p, 1)], 0.4, 0.1, window=0.08)
            for p in sorted((src / 'karoryfer.emilyguitar/noises').glob('muted[1-5]_rr[1-2].wav'))]
    return made + dead


def nylon(src):
    out = [recording(NOTE, [(midi(p.stem), 0)], 127, (midi(p.stem), 0), [(p, 1)], float(np.interp(midi(p.stem), [40, 64, 84], [5, 3.5, 1.5])), .8, tune='measure')
           for p in sorted((src / 'spanish-classical-guitar/samples').glob('*.flac'))]
    return out + [r for r in guitar(src) if r[0] == DEAD]


def upright(src):
    out = []
    for p in sorted((src / 'VSCO-2-CE/Keys/Upright Piano').glob('Player_dyn[13]_rr1_*.wav')):
        note = 21 + 2 * int(p.stem[-3:])
        seconds = float(np.interp(note, [21, 60, 84, 108], [6, 4.5, 2.5, 1]))
        out.append(recording(NOTE, [(note, 0)], {'1': 75, '3': 127}[p.stem[10]], (note, p.stem[10]), [(p, 1)], seconds, seconds * .4, tune='measure' if note < 90 else False, loop='small'))
    return out


def organ(src):
    return [recording(NOTE, [(35 + int(p.stem[-2:]), 0)], 127, (35 + int(p.stem[-2:]), 0), [(p, 1)], 3.4, loop='sustain')
            for p in sorted((src / 'VSCO-2-CE/Keys/Organ/Loud').glob('Rode_Man3Open_*.wav'))]


def struck(folder, seconds, **more): return lambda src: orchestral(src, folder, {'': 127}, seconds=seconds, fade=seconds * .4, **more)


def wind(folder, layers, **more): return lambda src: orchestral(src, folder, layers, **more)


def clarinet(src):  # its top F is named F sharp
    fix = lambda r: r[:1] + ([(77 + 12, 0)],) + r[2:3] + ((89, r[2]),) + r[4:] if r[1][0][0] == 90 else r
    return [fix(r) for r in orchestral(src, 'Woodwinds/Clarinet/susLong', {'v1': 70, 'v3': 127})]


def jazzkit(src):
    root = src / 'virtuosity_drums/Samples'
    out = []

    def piece(notes, folder, stem, layers, mics, seconds, fade=.3, window=.15):
        """`layers`: the file name endings of each velocity layer's takes, softest first."""
        for layer, top in zip(layers, np.linspace(0, 127, len(layers) + 1)[1:].astype(int)):
            for ending in layer:
                paths = [(root / m / folder / f'{m}_{stem}{ending}.flac', g) for m, g in mics]
                out.append(recording(NOTE, notes, int(top), (notes[0][0], int(top)), paths, seconds, fade, (), window))

    takes = lambda layers, n=3: [[f'_vl{l}_rr{r}' for r in range(1, n + 1)] for l in range(1, layers + 1)]
    # Some pieces were hit ever harder instead of repeatedly, so neighbours serve as takes.
    climb = lambda hits, layers, n=3: [[f'_vl{round(top - i * hits / layers / n)}' for i in range(n)] for top in np.linspace(0, hits, layers + 1)[1:]]
    over = [('oh', 1), ('mid', .5)]
    piece([(36, 0), (35, 0)], 'kick', 'kick_snon', takes(4), [('kickmic', 1), ('oh', .6)], 1.0)
    piece([(38, 0)], 'snare', 'snare_center', climb(36, 5), [('snaremic', .7), ('oh', 1)], .9)
    piece([(40, 0)], 'snare', 'snare_rimshot', climb(12, 3), [('snaremic', .7), ('oh', 1)], .9)
    piece([(37, 0)], 'snare', 'snare_crossstick', climb(16, 3), [('snaremic', .7), ('oh', 1)], .6)
    piece([(48, 0), (50, 200), (47, -200)], 'htom', 'htom_center', climb(16, 4), over, 1.6, .5)
    piece([(43, 0), (45, 200), (41, -200)], 'ltom', 'ltom_center', climb(16, 4), over, 2.0, .6)
    piece([(42, 0)], 'hh', 'hh_closed', takes(4), over, .5, window=.1)
    piece([(44, 0)], 'hh', 'hh_pedal', takes(3), over, .5, window=.1)
    piece([(46, 0)], 'hh', 'hh_open', takes(4, 2), over, 2.0, .6)
    piece([(51, 0), (59, 0)], 'ride', 'ride_ride', takes(3), over, 3.0, 1.2)
    piece([(53, 0)], 'ride', 'ride_bell', takes(3, 2), over, 2.5, 1.2)
    piece([(49, 0), (52, -300)], 'crash', 'crash_crash', takes(3, 2), over, 3.5, 1.5)
    piece([(57, 0)], 'crash', 'crash_sizzle', takes(3, 2), over, 3.5, 1.5)
    piece([(55, 0)], 'hh', 'hh_splash', [['_rr1', '_rr2', '_rr3']], over, 1.5, .6)
    return out


def machine(args):
    """One voice of the drum machine: analogue-style circuits, worked out rather than recorded."""
    kind, notes, velocity, group, mics, seconds, fade, eq, window, *_ = args
    note = notes[0][0]
    rng = np.random.default_rng(note)
    t = np.arange(int(seconds * RATE)) / RATE
    noise = rng.uniform(-1, 1, len(t))
    tone = lambda f: np.sin(2 * np.pi * np.cumsum(np.broadcast_to(f, t.shape)) / RATE)
    square = lambda f: np.sign(np.sin(2 * np.pi * f * t + .3))
    fall = lambda tau: np.exp(-t / tau)
    band = lambda x, *bands: sosfilt(np.array([biquad(*b) for b in bands]), x)
    metal = sum(square(f) for f in (205.3, 304.4, 369.6, 522.7, 540, 800)) / 6
    if note == 36: x = tone(48 + 110 * fall(.018) + 30 * fall(.004)) * np.minimum(1, 1.25 * fall(.28)) + .25 * noise * fall(.002)
    elif note == 35: x = np.tanh(1.8 * tone(46 + 60 * fall(.03)) * fall(.55))
    elif note in (38, 40):
        body = tone(185 + 90 * fall(.01)) * fall(.07) + .6 * tone(330 + 60 * fall(.01)) * fall(.045)
        x = .8 * body + band(noise, ('high', 1800 if note == 38 else 900, .7), ('high', 1400, .7)) * fall(.09 if note == 38 else .16)
    elif note == 39: x = band(noise, ('high', 700, .8), ('peak', 1150, 1.2, 14)) * (sum(np.where(t >= d, np.exp(-(t - d) / .006), 0) for d in (0, .011, .022)) + 1.1 * np.where(t >= .03, np.exp(-(t - .03) / .07), 0)) * .3
    elif note == 37: x = (tone(1700) + tone(460)) * fall(.012)
    elif note in (42, 44, 46): x = band(metal + .35 * noise, ('high', 7000, .8), ('high', 6000, .7)) * fall({42: .035, 44: .025, 46: .28}[note])
    elif note in (49, 57, 55, 52): x = band(.6 * metal + noise, ('high', {49: 4200, 57: 5200, 55: 6000, 52: 3000}[note], .7)) * (fall({49: .7, 57: .8, 55: .25, 52: .5}[note]) + .3 * fall(.03))
    elif note in (51, 53): x = band(metal, ('high', 4500, .8)) * fall(.5) * .7 + tone(2900 if note == 51 else 1650) * fall(.06 if note == 51 else .3) * .4
    elif note == 56: x = band(square(540) + square(800), ('high', 500, .7), ('peak', 900, 1, 6)) * (.6 * fall(.02) + .4 * fall(.18))
    else: x = tone({41: 65, 43: 80, 45: 98, 47: 120, 48: 147, 50: 180}[note] * (1 + .7 * fall(.03))) * fall(.24) + .12 * noise * fall(.01)
    n = int(.25 * len(x)); x[-n:] *= np.linspace(1, 0, n) ** 2
    x[:16] *= np.linspace(0, 1, 16)
    x = x[:, None]
    data, peak = encode(x)
    return kind, notes, velocity, group, 0, peak, loudness(x, window), None, data, len(x) / RATE


def drummachine(src):
    long = {36: 1.4, 35: 2.5, 49: 2.5, 57: 2.5, 52: 1.8, 51: 1.8, 53: 1.2, 46: 1.0, 55: .9}
    notes = [[(51, 0), (59, 0)] if n == 51 else [(n, 0)] for n in (35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52, 53, 55, 56, 57)]
    return [recording(NOTE, n, 127, (n[0][0], 0), [], long.get(n[0][0], .8), window=.15, loop='machine') for n in notes]


MAKERS = {
    'guitar': guitar, 'bass': bass, 'drums': drums, 'piano': piano, 'rhodes': rhodes,
    'nylon': nylon, 'uprightbass': uprightbass, 'upright': upright, 'organ': organ, 'jazzkit': jazzkit, 'drummachine': drummachine,
    'harp': struck('Strings/Harp', 4.5, shift=0), 'marimba': struck('Percussion/Marimba', 2.5), 'glockenspiel': struck('Percussion/Glock', 4),
    'strings': strings, 'pizzicato': pizzicato, 'violin': wind('Strings/Solo Violin/Arco Vib', {'p': 70, 'f': 127}, shift=0),
    'trumpet': wind('Brass/Trumpet/susvib', {'v1': 70, 'v2': 127}), 'trombone': wind('Brass/Tenor Trombone/sus', {'v1': 70, 'v2': 127}), 'horn': wind('Brass/F Horn/sus', {'v1': 60, 'v3': 127}),
    'tuba': wind('Brass/Tuba/sus', {'v1': 60, 'v3': 127}, lowest=30), 'flute': wind('Woodwinds/Flute/susvib', {'v1_1': 127}), 'clarinet': clarinet,
    'oboe': wind('Woodwinds/Oboe/Vib', {'v1': 70, 'v3': 127}), 'bassoon': wind('Woodwinds/Bassoon/vib', {'v1': 70, 'v2': 127}, take='_1$'),
}
KITS = 'drums', 'jazzkit', 'drummachine'
# How loud a held note is, against the 0.1 that plucked and struck ones have at first.
HELD = {'strings', 'violin', 'trumpet', 'trombone', 'horn', 'tuba', 'flute', 'clarinet', 'oboe', 'bassoon', 'organ'}


def build(name, src, out, pool):
    made = list(pool.map(job, MAKERS[name](src), chunksize=4))
    # Every layer is brought to the loudness of one reference layer: the player's velocity sets
    # the level and the layer only the tone. Takes keep their small differences, and strings
    # keep their natural balance. Drums are balanced by peak instead, as a mixer would.
    loud, peaks = {}, {}
    for m in made:
        loud.setdefault(m[3], []).append(m[6])
        peaks.setdefault((m[3][0], m[2]), []).append(m[5])
    reference = {'piano': 92}.get(name, 127)
    target = {m[3][0]: np.mean(loud[m[3]]) for m in sorted(made, key=lambda m: (m[2] == reference, m[2]))}  # or its hardest layer
    pitched = [v for k, v in target.items() if isinstance(k, int)]
    overall = (0.07 if name in HELD else 0.1) / np.mean(pitched)
    even = 0.8 if name not in ('guitar', 'bass', 'piano', 'rhodes') else 0.0  # sampled in a hurry: bring the notes together
    if name in KITS: even = 0.0
    level = {k: v * (np.mean(pitched) / v) ** even if isinstance(k, int) else v for k, v in target.items()}
    if name in KITS: level = target
    index, blobs, offset, ram = [], [], 0, 0
    for kind, notes, velocity, group, cents, peak, loud1, loop, data, seconds in made:
        gain = peak * level[group[0]] / np.mean(loud[group])
        if name in KITS: gain *= KIT.get(notes[0][0], 0.8) / np.mean(peaks[group[0], max(v for k, v in peaks if k == group[0])])
        elif kind == NOTE: gain *= overall
        else: gain *= (0.12 if kind == DEAD else 0.08) / target[group[0]]
        for note, extra in notes:
            start, end = loop or (0, 0)
            index.append(f'{kind} {note} {cents - extra:.1f} {velocity} {gain:.4f} {start} {end} {offset} {len(data)}')
        blobs.append(data); offset += len(data); ram += seconds
        if '-v' in sys.argv: print(kind, notes, velocity, 'cents', cents, 'peak %.2f' % peak, 'loud %.1f dB' % (20 * np.log10(loud1)), 'crest %.1f' % (20 * np.log10(peak / loud1)), '%.1f s' % seconds)
    (out / f'{name}.pack').write_bytes(('\n'.join(index) + '\n\n').encode() + b''.join(blobs))
    print(f'{name}: {len(made)} recordings, {ram:.0f} s, {offset / 1e6:.1f} MB')


if __name__ == '__main__':
    args = [a for a in sys.argv[1:] if a != '-v']
    source, target = Path(args[0]), Path(args[1])
    target.mkdir(parents=True, exist_ok=True)
    with ProcessPoolExecutor(4) as workers:
        for instrument in args[2:] or MAKERS: build(instrument, source, target, workers)
