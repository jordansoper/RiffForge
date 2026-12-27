#!/usr/bin/env python3
"""Builds the instrument packs in app/src/main/assets/instruments from openly licensed recordings.

    python3 -I tools/build_instruments.py <folder holding the clones> <output folder> [instrument ...]

Needs numpy, scipy and soundfile, and clones of these repositories:
    freepats/electric-guitar-FSBS-direct            (CC0)       guitar
    sfzinstruments/karoryfer.emilyguitar            (CC0)       muted strings
    sfzinstruments/karoryfer.growlybass             (CC0)       bass, pick scrapes
    sfzinstruments/DrumGizmo.MuldjordKit            (CC BY 4.0) drums
    sfzinstruments/DrumGizmo.DRSKit                 (CC BY 4.0) studio kit
    sfzinstruments/SalamanderGrandPiano             (CC BY 3.0) piano
    sfzinstruments/jlearman.jRhodes3c               (CC BY 4.0) electric piano
    sgossner/VSCO-2-CE                              (CC0)       orchestra, upright piano, organ, mallets
    freepats/spanish-classical-guitar               (CC0)       nylon guitar
    sfzinstruments/virtuosity_drums                 (CC0)       jazz kit
    sfzinstruments/MTG.SoloSax                      (CC BY 4.0) saxophones
    sparklecatta-lang/XSXB-Band-Samples             (CC0)       the voice the choirs are made from
    sfzinstruments/karoryfer.shinyguitar            (CC0)       acoustic guitar
    sfzinstruments/karoryfer-bigcat.cello           (CC0)       solo cello
    sfzinstruments/ganjo                            (CC0)       banjo
    sfzinstruments/aliexpress-erhu                  (CC0)       erhu
    sfzinstruments/jlearman.SteelDrum               (Unlicense) steel drum
    freepats/ukulele1, button-accordion-HN, hang-D-minor (CC0)  ukulele, accordion, handpan
    sgossner/VCSL                                   (CC0)       recorder, harmonica, harpsichord, dan tranh, kalimba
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
from scipy.signal import butter, correlate, lfilter, resample_poly, sosfilt

NOTE, DEAD, SCRAPE = 0, 1, 2
STEPS = {'c': 0, 'd': 2, 'e': 4, 'f': 5, 'g': 7, 'a': 9, 'b': 11}
RATE = 44100
SMALL = 32000  # the orchestra has next to nothing above 16 kHz
# Peak level of a full-force hit.
KIT = {36: 0.95, 41: 0.9, 45: 0.9, 47: 0.9, 48: 0.9, 35: 0.95, 59: 0.45, 38: 0.95, 40: 0.95, 37: 0.4, 42: 0.4, 44: 0.25, 46: 0.45, 49: 0.65, 57: 0.6, 55: 0.5, 52: 0.5, 51: 0.45, 53: 0.4}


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
    if args[-1] == 'choir': return choir(args)
    if args[-1] == 'better':  # of two takes, the one that can be held with less repeating
        return max((sustained(args[:4] + ([mic],) + args[5:]) for mic in args[4]), key=lambda made: made[7][1] - made[7][0])
    if args[-1] == 'miked': return miked(args)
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
    if tune == 'partial': cents = partial(x, notes[0][0])
    elif tune == 'measure': cents = sharpness(x, notes[0][0], (.15, .3, .5))  # kept as it is, and played that much lower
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


def partial(x, note):
    """For struck metal, whose overtones hide the pitch from `sharpness`: where its lowest partial is."""
    f0 = 440 * 2 ** ((note - 69) / 12)
    m = x.mean(1)[int(.03 * RATE):int(1.2 * RATE)]
    n = 1 << 18
    s = np.abs(np.fft.rfft(m * np.hanning(len(m)), n))
    lo, hi = (int(f0 * 2 ** (c / 1200) * n / RATE) for c in (-90, 90))
    return float(1200 * np.log2((lo + int(np.argmax(s[lo:hi]))) * RATE / n / f0))


def steadied(x, note, semitones=0.0):
    """A sung note with its slow wandering taken out, moved by `semitones`. Its vibrato stays."""
    f0 = 440 * 2 ** ((note - 69) / 12)
    m = x.mean(1); at = np.arange(.1, len(m) / RATE - .25, .05)
    found = [(t + .06, c) for t in at if (c := period_cents(m, f0, t, .12, .6)) is not None]
    t, c = np.array(found).T
    even = np.arange(0, len(m) / RATE, .05)
    slow = np.interp(even, t, c)
    slow = np.convolve(np.pad(slow, 5, 'edge'), np.ones(11) / 11, 'valid')
    rate = 2 ** ((semitones - np.interp(np.arange(len(m)) / RATE, even, slow) / 100) / 12)
    where = np.cumsum(rate) - rate[0]
    where = where[where < len(m) - 1]
    return np.interp(where, np.arange(len(m)), m)


def choir(args):
    """One singer's notes made into a section: every voice another take, size of singer, moment and place."""
    kind, notes, velocity, group, voices, seconds, *_ = args
    rng = np.random.default_rng(notes[0][0])
    out = np.zeros((int(5.2 * RATE), 2))
    for i, (path, sung, pan) in enumerate(voices):
        y = steadied(read(path), sung, notes[0][0] - sung + rng.normal(0, .07))
        # Voices come from different places in the take, so their vibratos do not move together.
        skip = int(rng.uniform(.25, .9) * RATE) if i else 0
        y = y[skip:]
        y = y[:len(out)].copy()
        n = int(rng.uniform(.05, .16) * RATE); y[:n] *= np.sin(np.linspace(0, np.pi / 2, n)) ** 2
        late = int(rng.uniform(0, .05) * RATE) if i else 0
        y = y[:len(out) - late] / np.sqrt((y ** 2).mean())
        a = (pan + 1) * np.pi / 4
        out[late:late + len(y)] += y[:, None] * np.array([[np.cos(a), np.sin(a)]])
    shortest = min(len(read(p)) / RATE for p, *_ in voices) - 1.1
    return sustained((kind, notes, velocity, group, [(out, 1)], shortest))


def sustained(args):
    """A bowed or blown note, made to go on for as long as it is held."""
    kind, notes, velocity, group, mics, seconds, *_ = args
    x = (mics[0][0] if isinstance(mics[0][0], np.ndarray) else read(mics[0][0])) * mics[0][1]
    if any(one in str(mics[0][0]) for one in ('Brass', 'Woodwinds', 'Solo Violin', 'cello/', 'erhu', 'accordion', 'Recorder')): x = x[:, [int(np.argmax((x ** 2).sum(0)))]]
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


# --- Kits recorded with a microphone on everything ------------------------------------------------
#
# DrumGizmo's kits have each hit as it reached every microphone, which makes them mixable. The close
# ones give the hit, the overheads (brought level with it in time) the shape and width, and the room
# its size, squeezed as a mix engineer would. Levels are what each microphone peaks at in the mix,
# against the drum's own, on the hardest hit.

def hits(root, piece):
    """The numbers of its hits, from softest to hardest. A few were left out."""
    return sorted(int(f.name.split('-')[0]) for f in (root / piece).glob(f'*-{piece}-OHL.flac'))


def squeeze(x, over, ratio, seconds=.012):
    """A compressor that hears both sides, starting `over` below the peak."""
    k = np.exp(-1 / (seconds * RATE))
    env = np.sqrt(np.maximum(lfilter([1 - k], [1, -k], (x ** 2).max(1)), 1e-12))
    return x * np.maximum(1, env / (env.max() * 10 ** (-over / 20)))[:, None] ** (1 / ratio - 1)


def miked(args):
    """A hit from all its microphones."""
    kind, notes, velocity, group, mics, seconds, fade, eq, window, drive, _ = args
    x = np.zeros((int((seconds + .1) * RATE), 2))
    for path, level, pan, early, voice, over in mics:
        y = read(path)[:, :1][early:][:len(x)]
        if voice: y = sosfilt(np.array([biquad(*e) for e in voice]), y, axis=0)
        if over: y = squeeze(y, over, 4)
        angle = (pan + 1) * np.pi / 4
        x[:len(y)] += y * level * np.array([[np.cos(angle), np.sin(angle)]]) * np.sqrt(2)
    if eq: x = sosfilt(np.array([biquad(*e) for e in eq]), x, axis=0)
    x = shape(x, seconds, fade)
    if drive:  # tape-like: rounds the tip of the hit off, so the rest of it can be louder
        top = np.abs(x).max()
        x = np.tanh(x / top * drive) * top / np.tanh(drive)
    data, peak = encode(x)
    return kind, notes, velocity, group, 0, peak, loudness(x, window), None, data, len(x) / RATE


def kit(root, pieces, voices):
    out = []
    for notes, piece, voice, layers, takes, seconds in pieces:
        folder, piece = (root, piece) if isinstance(piece, str) else piece
        v = voices[voice]
        numbers = hits(folder, piece)
        n = len(numbers)
        file = lambda hit, mic: folder / piece / f'{hit}-{piece}-{mic}.flac'
        reference = {m[0]: read(file(numbers[-1], m[0]))[:, 0] for m in v['mics']}
        lead = sosfilt(LOW, reference[v['mics'][0][0]])
        placed = []
        for mic, db, pan, *more in v['mics']:
            x = reference[mic]
            early, sign = 0, 1.0
            if mic != v['mics'][0][0] and not mic.startswith('Amb'):
                # Lined up with the close microphone, and the same way up.
                y = sosfilt(LOW, x)
                r = correlate(y[:16000], lead[:16000], method='fft')[15999:15999 + 330]
                early = int(np.argmax(np.abs(r))); sign = 1.0 if r[early] >= 0 else -1.0
            placed.append((mic, sign * 10 ** (db / 20) / np.abs(x).max(), pan, early, more[0] if more else (), 14 if mic.startswith('Amb') else 0))
        soft = max(1, round(n * .12))  # the very softest are mostly noise
        for layer in range(layers):
            top = int(127 * (layer + 1) / layers)
            centre = soft + (n - soft) * (layer + .5) / layers + .5
            chosen = sorted(range(soft, n + 1), key=lambda h: abs(h - centre))[:takes]
            for hit in sorted(chosen):
                mics = [(file(numbers[hit - 1], mic), *how) for mic, *how in placed]
                out.append((NOTE, notes, top, (notes[0][0], layer), mics, seconds, min(.5 * seconds, 1.5), v.get('eq', ()), v.get('window', .15), v.get('drive', 0), 'miked'))
    return out


LOW = butter(2, [50, 700], 'band', fs=RATE, output='sos')
ROOM = [('high', 60, .7), ('shelf', 7000, .7, -2)]
OVER = [('high', 90, .7)]


def overheads(db, room=None, voice=OVER, wide=.9):
    return [('OHL', db, -wide, voice), ('OHR', db, wide, voice)] + ([] if room is None else [('AmbL', room, -1, ROOM), ('AmbR', room, 1, ROOM)])


def cymbal(db=0, room=-16, **more):
    return dict({'mics': [('OHL', db, -.8), ('OHR', db, .8), ('AmbL', room, -1, ROOM), ('AmbR', room, 1, ROOM)], 'eq': [('high', 220, .7), ('peak', 3200, .8, -2), ('shelf', 10000, .7, 2.5)], 'window': 1.0}, **more)


def drums(src):
    """MuldjordKit, a Tama Superstar set up for metal. What it lacks comes from the studio kit."""
    root = src / 'DrumGizmo.MuldjordKit/DrumGizmo/MuldjordKit/Samples'
    other = src / 'DrumGizmo.DRSKit/DrumGizmo/DRSKit/Samples'
    def kick(mic): return {'mics': [(mic, 0, 0, [('peak', 62, 1.1, 4), ('peak', 300, .8, -7), ('peak', 4000, .9, 5)]), ('Trigger', -9, 0, [('high', 1500, .7)]), *overheads(-24, -13)],
                           'eq': [('high', 34, .8)], 'drive': 1.3}
    def tom(mic, pan, hz): return {'mics': [(mic, 0, pan, [('peak', hz, 1.2, 3), ('peak', 420, .8, -5), ('peak', 4200, .6, 11), ('shelf', 7000, .7, 4)]), *overheads(-11, -14)], 'eq': [('high', 50, .8)], 'drive': 1.1, 'window': .25}
    voices = {
        'kickR': kick('KdrumR'), 'kickL': kick('KdrumL'),
        'snare': {'mics': [('Snare_top', 0, 0, [('peak', 215, 1, -2), ('peak', 480, 1, -4), ('peak', 4800, .6, 11), ('shelf', 8000, .7, 4)]), ('Snare_bottom', -5, 0, [('high', 350, .7), ('shelf', 5000, .7, 5)]), *overheads(-8, -12, [('high', 200, .7), ('shelf', 5000, .7, 3)])],
                  'eq': [('high', 95, .8), ('shelf', 8000, .7, 3)], 'drive': 1.5},
        'tom1': tom('Tom1', -.45, 150), 'tom2': tom('Tom2', -.1, 118), 'tom3': tom('Tom3', .25, 105), 'tom4': tom('Tom4', .5, 80),
        'hat': {'mics': [('Hihat', 0, -.35, [('high', 300, .7)]), *overheads(-2, -20, [('high', 300, .7)])], 'eq': [('high', 350, .7), ('shelf', 9000, .7, 1.5)], 'window': .1},
        'crash': cymbal(), 'ride': cymbal(room=-20), 'foot': HAT, 'stick': STICK, 'spare': SNARE,
    }
    return kit(root, [
        ([(36, 0)], 'KdrumR', 'kickR', 5, 4, .9), ([(35, 0)], 'KdrumL', 'kickL', 4, 3, .9),
        ([(38, 0)], 'Snare', 'snare', 5, 5, 1.1), ([(40, 0)], (other, 'Snare'), 'spare', 4, 3, .8), ([(37, 0)], (other, 'Snare_rim'), 'stick', 2, 3, .25),
        ([(48, 0), (50, 220)], 'Tom1', 'tom1', 3, 3, 1.8), ([(47, 0)], 'Tom2', 'tom2', 3, 3, 1.8), ([(45, 0)], 'Tom3', 'tom3', 3, 3, 1.9), ([(41, 0), (43, 220)], 'Tom4', 'tom4', 3, 3, 2.2),
        ([(42, 0)], 'HihatClosed', 'hat', 5, 4, .45), ([(44, 0)], (other, 'Hihat_foot'), 'foot', 2, 3, .3), ([(46, 0)], 'HihatOpen', 'hat', 4, 3, 1.4),
        ([(49, 0)], 'CrashL', 'crash', 3, 2, 4.2), ([(57, 0), (55, 650)], 'CrashR', 'crash', 3, 2, 4.0), ([(52, 0)], 'China', 'crash', 3, 2, 2.6),
        ([(51, 0)], 'RideR', 'ride', 3, 2, 4.0), ([(59, 0)], 'RideL', 'ride', 2, 2, 4.0), ([(53, 0)], 'RideRBell', 'ride', 2, 2, 3.5),
    ], voices)


HAT = {'mics': [('Hihat', 0, -.35, [('high', 300, .7)]), *overheads(-3, None, [('high', 300, .7)])], 'eq': [('high', 350, .7), ('shelf', 9000, .7, 1.5)], 'window': .1}
STICK = {'mics': [('Snare_top', 0, 0, [('high', 250, .7)]), *overheads(-6, -14)], 'eq': [('high', 200, .7)]}
SNARE = {'mics': [('Snare_top', 0, 0, [('peak', 195, 1, -2), ('peak', 480, 1, -3), ('peak', 4800, .6, 11), ('shelf', 8000, .7, 4)]), ('Snare_bottom', -4, 0, [('high', 350, .7), ('shelf', 5000, .7, 5)]), *overheads(-7, -13, [('high', 200, .7), ('shelf', 5000, .7, 4)])],
         'eq': [('high', 95, .8), ('shelf', 8000, .7, 4)], 'drive': 1.3}


def studiokit(src):
    """DRSKit, a hand-made kit with open, singing drums."""
    root = src / 'DrumGizmo.DRSKit/DrumGizmo/DRSKit/Samples'
    other = src / 'DrumGizmo.MuldjordKit/DrumGizmo/MuldjordKit/Samples'
    kick = {'mics': [('Kdrum_front', 0, 0, [('peak', 65, 1, 4), ('peak', 300, .8, -5), ('peak', 3600, .6, 16), ('shelf', 6000, .7, 8)]), ('Kdrum_back', -3, 0, [('peak', 62, 1, 2)]), *overheads(-15, -16)],
            'eq': [('high', 32, .8)], 'drive': 1.1}
    def tom(mic, pan, hz): return {'mics': [(mic, 0, pan, [('peak', hz, 1.2, 2), ('peak', 400, .8, -4), ('peak', 4200, .6, 11), ('shelf', 7000, .7, 4)]), *overheads(-7, -16)], 'eq': [('high', 45, .8), ('shelf', 7000, .7, 3)], 'drive': .9, 'window': .25}
    voices = {'kick': kick, 'snare': SNARE, 'stick': STICK, 'hat': HAT, 'tom1': tom('Tom1', -.35, 134), 'tom2': tom('Tom2', .2, 86), 'tom3': tom('Tom3', .5, 72), 'cymbal': cymbal(), 'china': cymbal(),
              'ride': cymbal(room=-20, mics=[('OHL', 0, -.6), ('OHR', 0, .6), ('Ride', -6, .4, [('high', 400, .7)])])}
    return kit(root, [
        ([(36, 0)], 'Kdrum_with_contact', 'kick', 5, 4, 1.0), ([(35, 0)], 'Kdrum_without_contact', 'kick', 4, 3, 1.4),
        ([(38, 0)], 'Snare', 'snare', 5, 5, .85), ([(40, 0)], 'Snare_rest', 'snare', 2, 3, .7), ([(37, 0)], 'Snare_rim', 'stick', 2, 3, .25),
        ([(48, 0), (50, 200), (47, -220)], 'Tom1', 'tom1', 4, 3, 2.0), ([(45, 0)], 'Tom2', 'tom2', 4, 3, 2.3), ([(41, 0), (43, 200)], 'Tom3', 'tom3', 4, 3, 2.5),
        ([(42, 0)], 'Hihat_closed', 'hat', 4, 4, .4), ([(44, 0)], 'Hihat_foot', 'hat', 2, 3, .3), ([(46, 0)], 'Hihat_semi_open', 'hat', 3, 3, 2.0),
        ([(49, 0)], 'Crash_left_shank', 'cymbal', 3, 2, 4.0), ([(57, 0), (55, 650)], 'Crash_right_shank', 'cymbal', 3, 2, 4.0), ([(52, 0)], (other, 'China'), 'china', 2, 2, 2.6),
        ([(51, 0)], 'Ride_tip', 'ride', 3, 2, 4.0), ([(59, 0)], 'Ride_shank', 'ride', 2, 2, 4.0), ([(53, 0)], 'Ride_shank_bell', 'ride', 2, 2, 3.5),
    ], voices)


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


# --- Saxophones, voices, acoustic and world instruments -----------------------------------------

def saxophone(which):
    def make(src):
        d = src / 'MTG.SoloSax/MTG Solo Saxophones'
        out = []
        for layer, top in (('p', 80), ('f', 127)):
            for n, m in enumerate(re.finditer(r'key=(\d+) sample=(\w+)\.\S+(.*)', (d / f'Data/{which}_{layer}_rr1.txt').read_text())):
                tune = re.search(r'tune=(-?\d+)', m[3])
                if n % 3 != 1 or tune and abs(int(tune[1])) > 60: continue
                out.append(recording(NOTE, [(int(m[1]), 0)], top, (int(m[1]), top), [(d / f'Samples/{m[2]}.flac', 1)], 3.4, loop='sustain'))
        return out
    return make


def singers(vowel):
    """The higher recordings are the same singer made to sound smaller, each a third above what was sung."""
    def make(src):
        d = src / 'XSXB-Band-Samples/samples'
        low = {n: d / f'xsxb-voice/{vowel}-{n}-1.flac' for n in range(52, 77, 3)}
        high = {n + 4: d / f'xsxb-voice-f/{vowel}-{n}-1-f.flac' for n in range(52, 77, 3)}
        out = []
        for note in range(43, 86, 3):
            # Lower than this voice goes, larger singers; above, smaller ones.
            men = sorted(low, key=lambda n: (abs(n - note), n))[:4]
            women = sorted(high, key=lambda n: (abs(n - note), n))[:4]
            chosen = [(low[n], n) for n in men[:4 if note < 58 else 2 if note < 68 else 1]] + [(high[n], n) for n in women[:1 if note < 58 else 3 if note < 68 else 4]]
            pans = np.linspace(-.8, .8, len(chosen))[[(i * 2) % len(chosen) for i in range(len(chosen))]]
            out.append((NOTE, [(note, 0)], 127, (note, 0), [(p, n, float(pan)) for (p, n), pan in zip(chosen, pans)], 0, 'choir'))
        return out
    return make


def named(folder, pattern, layers={'': 127}, shift=0, seconds=3.0, fade=None, every=1, tune='measure', **more):
    """Notes named in the file by the first group of `pattern`, `shift` semitones below how they sound. A second group names the layer."""
    def make(src):
        out, seen = [], {}
        for p in sorted((src / folder).iterdir()):
            m = re.fullmatch(pattern, p.stem)
            if not m: continue
            layer = m[2] if m.re.groups > 1 else ''
            if layer not in layers: continue
            seen.setdefault(midi(m[1]) + shift, []).append((layers[layer], p))
        for note in sorted(seen)[::every]:
            for top, p in seen[note]:
                if seconds == 'held': out.append(recording(NOTE, [(note, 0)], top, (note, top), [(p, 1)], 3.4, loop='sustain'))
                else:
                    s = float(np.interp(note, *seconds)) if isinstance(seconds, tuple) else seconds
                    out.append(recording(NOTE, [(note, 0)], top, (note, top), [(p, 1)], s, fade or s * .4, tune=tune, loop='small', **more))
        return out
    return make


def erhu(src):
    d = src / 'aliexpress-erhu/Samples/st'
    takes = sorted((midi(re.match(r'erhu_([a-g]b?\d)', p.stem)[1]) - 12, p) for p in d.glob('erhu_*_st_rr1.wav'))
    return [recording(NOTE, [(note, 0)], 127, (note, 127), [(p, 1), (d / p.name.replace('rr1', 'rr2'), 1)], 3.4, loop='better') for note, p in takes[::2]]


def banjo(src):
    """Of the many takes, the one of each note that rings on best. Notes that were damped in all of them are left to their neighbours."""
    best = {}
    for p in sorted((src / 'ganjo/Common').glob('*.wav')):
        note = midi(re.search(r'- ([A-G]#?\d)', p.stem)[1]) - 12
        x = shape(read(p), 5, .01)
        part = lambda a, b: np.sqrt((x[int(a * RATE):int(b * RATE)] ** 2).mean() + 1e-12)
        ring = 20 * np.log10(part(.3, .5) / part(0, .1)) if len(x) > .6 * RATE else -99
        if ring > best.get(note, (-23,))[0]: best[note] = ring, p
    return [recording(NOTE, [(note, 0)], 127, (note, 0), [(p, 1)], 2.0, .2, tune='measure', loop='small') for note, (_, p) in sorted(best.items())]


def kalimba(src):
    return [recording(NOTE, [(midi(m[1]) + 12, 0)], 127, (midi(m[1]) + 12, 0), [(p, 1)], 2.5, 1.2, tune='partial', loop='small')
            for p in sorted((src / 'VCSL/Idiophones/Plucked Idiophones/Kalimba, Tanzania').rglob('*.wav'))
            if (m := re.search(r'Main_([A-G]#?\d)_k(\d+)', p.stem)) and 48 <= midi(m[1]) + 12 <= 89 and m[2] not in ('4', '3')]


def acoustic(src):
    made = named('karoryfer.shinyguitar/Samples/acoustic', r'([a-g]b?\d)_(vl2_rr1|vl4_rr[12])_1', {'vl2_rr1': 78, 'vl4_rr1': 127, 'vl4_rr2': 127}, seconds=([37, 60, 84], [6, 4.5, 2.5]))(src)
    return made + [r for r in guitar(src) if r[0] == DEAD]


def struck(folder, seconds, **more): return lambda src: orchestral(src, folder, {'': 127}, seconds=seconds, fade=seconds * .4, **more)


def wind(folder, layers, **more): return lambda src: orchestral(src, folder, layers, **more)


def clarinet(src):  # its top F is named F sharp
    fix = lambda r: r[:1] + ([(77 + 12, 0)],) + r[2:3] + ((89, r[2]),) + r[4:] if r[1][0][0] == 90 else r
    return [fix(r) for r in orchestral(src, 'Woodwinds/Clarinet/susLong', {'v1': 70, 'v3': 127})]


def jazzkit(src):
    root = src / 'virtuosity_drums/Samples'
    out = []

    def piece(notes, folder, stem, layers, mics, seconds, fade=.3, window=.15, eq=()):
        """`layers`: the file name endings of each velocity layer's takes, softest first."""
        for layer, top in zip(layers, np.linspace(0, 127, len(layers) + 1)[1:].astype(int)):
            for ending in layer:
                paths = [(root / m / folder / f'{m}_{stem}{ending}.flac', g) for m, g in mics]
                out.append(recording(NOTE, notes, int(top), (notes[0][0], int(top)), paths, seconds, fade, eq, window))

    takes = lambda layers, n=3: [[f'_vl{l}_rr{r}' for r in range(1, n + 1)] for l in range(1, layers + 1)]
    # Some pieces were hit ever harder instead of repeatedly, so neighbours serve as takes.
    climb = lambda hits, layers, n=3: [[f'_vl{round(top - i * hits / layers / n)}' for i in range(n)] for top in np.linspace(0, hits, layers + 1)[1:]]
    over = [('oh', 1), ('mid', .5)]
    # The microphones hear little of the beater, the wires or the sticks.
    beater = [('peak', 90, .8, -2), ('peak', 3200, .6, 16), ('shelf', 6000, .7, 8)]
    wires = [('high', 80, .7), ('peak', 480, 1, -3), ('peak', 4500, .6, 6), ('shelf', 8000, .7, 5)]
    sticks = [('peak', 4000, .6, 9), ('shelf', 7000, .7, 5)]
    metal = [('high', 180, .7), ('shelf', 9000, .7, 3)]
    piece([(36, 0), (35, 0)], 'kick', 'kick_snon', takes(4), [('kickmic', 1), ('oh', .6)], 1.0, eq=beater)
    piece([(38, 0)], 'snare', 'snare_center', climb(36, 5), [('snaremic', .7), ('oh', 1)], .9, eq=wires)
    piece([(40, 0)], 'snare', 'snare_rimshot', climb(12, 3), [('snaremic', .7), ('oh', 1)], .9, eq=wires)
    piece([(37, 0)], 'snare', 'snare_crossstick', climb(16, 3), [('snaremic', .7), ('oh', 1)], .6)
    piece([(48, 0), (50, 200), (47, -200)], 'htom', 'htom_center', climb(16, 4), over, 1.6, .5, eq=sticks)
    piece([(43, 0), (45, 200), (41, -200)], 'ltom', 'ltom_center', climb(16, 4), over, 2.0, .6, eq=sticks)
    piece([(42, 0)], 'hh', 'hh_closed', takes(4), over, .5, window=.1, eq=metal)
    piece([(44, 0)], 'hh', 'hh_pedal', takes(3), over, .5, window=.1, eq=metal)
    piece([(46, 0)], 'hh', 'hh_open', takes(4, 2), over, 2.0, .6, eq=metal)
    piece([(51, 0), (59, 0)], 'ride', 'ride_ride', takes(3), over, 3.0, 1.2, eq=metal)
    piece([(53, 0)], 'ride', 'ride_bell', takes(3, 2), over, 2.5, 1.2, eq=metal)
    piece([(49, 0), (52, -300)], 'crash', 'crash_crash', takes(3, 2), over, 3.5, 1.5, eq=metal)
    piece([(57, 0)], 'crash', 'crash_sizzle', takes(3, 2), over, 3.5, 1.5, eq=metal)
    piece([(55, 0)], 'hh', 'hh_splash', [['_rr1', '_rr2', '_rr3']], over, 1.5, .6, eq=metal)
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
    'nylon': nylon, 'uprightbass': uprightbass, 'upright': upright, 'organ': organ, 'jazzkit': jazzkit, 'drummachine': drummachine, 'studiokit': studiokit,
    'harp': struck('Strings/Harp', 4.5, shift=0), 'marimba': struck('Percussion/Marimba', 2.5), 'glockenspiel': struck('Percussion/Glock', 4),
    'strings': strings, 'pizzicato': pizzicato, 'violin': wind('Strings/Solo Violin/Arco Vib', {'p': 70, 'f': 127}, shift=0),
    'trumpet': wind('Brass/Trumpet/susvib', {'v1': 70, 'v2': 127}), 'trombone': wind('Brass/Tenor Trombone/sus', {'v1': 70, 'v2': 127}), 'horn': wind('Brass/F Horn/sus', {'v1': 60, 'v3': 127}),
    'tuba': wind('Brass/Tuba/sus', {'v1': 60, 'v3': 127}, lowest=30), 'flute': wind('Woodwinds/Flute/susvib', {'v1_1': 127}), 'clarinet': clarinet,
    'oboe': wind('Woodwinds/Oboe/Vib', {'v1': 70, 'v3': 127}), 'bassoon': wind('Woodwinds/Bassoon/vib', {'v1': 70, 'v2': 127}, take='_1$'),
    'sopranosax': saxophone('sop'), 'altosax': saxophone('alt'), 'tenorsax': saxophone('ten'), 'baritonesax': saxophone('bar'),
    'choiraah': singers('aa'), 'choirooh': singers('oo'), 'acoustic': acoustic, 'banjo': banjo, 'kalimba': kalimba,
    'ukulele': named('ukulele1/samples', r'([A-G]#?\d)', seconds=2.8), 'handpan': named('hang-D-minor/samples', r'([A-G]b?\d)_0[135]', seconds=3.2, tune='partial'),
    'steeldrum': named('jlearman.SteelDrum/flac', r'SteelDrum_(?!076)\d+_+([A-G]b?\d)_4(?:-1)?', seconds=1.8, tune='partial'),
    'cello': named('karoryfer-bigcat.cello/Samples/sus', r'([A-G]b?\d)_([pf])_g', {'p': 75, 'f': 127}, shift=12, seconds='held'),
    'erhu': erhu,
    'accordion': named('button-accordion-HN', r'Button Accordion HN ([A-G]#?\d)', shift=-12, seconds='held'),
    'recorder': named('VCSL/Aerophones/Edge-blown Aerophones/Baroque Alto Recorder/SusVib', r'AltRecorder_SusVib_([A-G]#?\d)_.*', shift=12, seconds='held'),
    'harmonica': named('VCSL/Aerophones/Free Aerophones/Harmonica-Hohner-Special20-C/Sustains/Normal', r'Hohner-Special20_Normal_([A-G]#?\d)', shift=12, seconds='held'),
    'dantranh': named('VCSL/Chordophones/Zithers/Dan Tranh/Normal', r'([A-Gb]#?\d)_(mf|ff)_1', {'mf': 78, 'ff': 127}, shift=12, seconds=([47, 72, 83], [4.5, 3.5, 1.8]), tune=True),
    'harpsichord': named('VCSL/Chordophones/Zithers/Harpsichord, French/Sustains', r'Harpsi2_Normal_([A-G]#?\d)_rr1_Main', shift=12, seconds=([26, 60, 84], [5, 4, 2])),
}
KITS = 'drums', 'jazzkit', 'drummachine', 'studiokit'
# How loud a held note is, against the 0.1 that plucked and struck ones have at first.
HELD = {'strings', 'violin', 'trumpet', 'trombone', 'horn', 'tuba', 'flute', 'clarinet', 'oboe', 'bassoon', 'organ', 'sopranosax', 'altosax', 'tenorsax', 'baritonesax', 'choiraah', 'choirooh', 'cello', 'erhu', 'accordion', 'recorder', 'harmonica'}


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
