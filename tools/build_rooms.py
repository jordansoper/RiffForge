#!/usr/bin/env python3
"""Works out the rooms that come with the convolution reverb: app/src/main/assets/rooms/*.wav.

They are calculated, not recorded. The first echoes are those of a box with one loudspeaker and two
microphones (image sources); the tail is noise that dies away at each pitch as fast as the walls would have it.
Needs numpy. The result is the same every time.
"""
import pathlib, wave
import numpy as np

RATE = 48000
BANDS = np.array([125, 500, 2000, 8000.0])
# name: size in metres, seconds to die away by 60 dB in each band, tail against echoes, distance between microphones
ROOMS = {
    "Vocal Booth": ((2.4, 3.1, 2.4), (0.28, 0.2, 0.16, 0.12), 0.5, 0.3),
    "Drum Room": ((7.5, 9.5, 4.2), (0.75, 0.7, 0.6, 0.38), 0.9, 1.8),
    "Wooden Studio": ((9, 13, 6), (1.2, 1.1, 0.95, 0.6), 0.9, 1.2),
    "Stairwell": ((3, 5.5, 14), (1.9, 2.1, 1.7, 0.8), 1.1, 0.8),
    "Concert Hall": ((24, 42, 17), (2.6, 2.3, 1.9, 1.0), 1.0, 2.5),
    "Stone Church": ((18, 55, 21), (5.0, 4.6, 3.3, 1.3), 1.2, 3.0),
}
SOUND = 343.0


def weights(n):
    """How much of each band every bin of a spectrum of n samples belongs to."""
    octave = np.log2(np.maximum(np.fft.rfftfreq(n, 1 / RATE), 1) / BANDS[0]) / 2
    return np.array([np.interp(octave, np.arange(4), np.eye(4)[b]) for b in range(4)])


def room(size, t60, tail, apart, rng):
    size, t60 = np.array(size), np.array(t60)
    n = int(RATE * min(6.0, max(t60) * 1.05))
    volume, area = size.prod(), 2 * (size[0] * size[1] + size[1] * size[2] + size[0] * size[2])
    bounce = np.sqrt(np.clip(1 - 0.161 * volume / (area * t60), 0.05, 0.98))  # what a wall gives back, after Sabine
    source, ear = size * (0.42, 0.25, 0.4), size * (0.55, 0.62, 0.38)
    mean_free = 4 * volume / area / SOUND
    mix = 3.5 * mean_free  # when single echoes have become a tail
    spread = weights(n)
    out = np.zeros((2, n))
    reach = [int(np.ceil(mix * 2 * SOUND / (2 * s))) + 1 for s in size]
    for side in range(2):
        mic = ear + ((side - 0.5) * apart, 0, 0)
        echoes = np.zeros((4, n + 1))
        for x in range(-reach[0], reach[0] + 1):
            for y in range(-reach[1], reach[1] + 1):
                for z in range(-reach[2], reach[2] + 1):
                    for flip in np.ndindex(2, 2, 2):
                        image = (1 - 2 * np.array(flip)) * source + 2 * np.array((x, y, z)) * size
                        far = np.linalg.norm(image - mic)
                        at = far / SOUND * RATE
                        if at >= n or at > mix * 2 * RATE:
                            continue
                        walls = abs(2 * np.array((x, y, z)) - np.array(flip)).sum()
                        k, f = int(at), at - int(at)
                        fade = min(1.0, max(0.0, 2 - at / RATE / mix))
                        g = bounce ** walls / far * fade
                        echoes[:, k] += g * (1 - f)
                        echoes[:, k + 1] += g * f
        first = np.linalg.norm(source - mic) / SOUND
        t = np.arange(n) / RATE
        rise = np.clip((t - first) / mix, 0, 1) ** 1.5
        noise = rng.standard_normal(n)
        spectrum = np.fft.rfft(noise)
        for b in range(4):
            early = np.fft.irfft(np.fft.rfft(echoes[b, :n]) * spread[b], n)
            late = np.fft.irfft(spectrum * spread[b], n) * rise * 10 ** (-3 * t / t60[b])
            # The tail carries on from where the echoes are.
            a, z = int(mix * 0.8 * RATE), int(mix * 1.2 * RATE)
            level = np.sqrt((early[a:z] ** 2).mean() / max(1e-20, (late[a:z] ** 2).mean()))
            out[side] += early + late * level * tail
        out[side] = np.roll(out[side], -max(0, int(first * RATE) - 24))
        out[side][-int(first * RATE) - 1:] = 0
    fade = int(0.05 * n)
    out[:, -fade:] *= np.linspace(1, 0, fade)
    return out / np.abs(out).max() * 0.95


def main():
    folder = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/rooms"
    folder.mkdir(parents=True, exist_ok=True)
    for i, (name, (size, t60, tail, apart)) in enumerate(ROOMS.items()):
        x = room(size, t60, tail, apart, np.random.default_rng(1000 + i))
        with wave.open(str(folder / f"{name}.wav"), "wb") as f:
            f.setnchannels(2); f.setsampwidth(2); f.setframerate(RATE)
            f.writeframes((x.T * 32767).round().astype("<i2").tobytes())
        e = np.cumsum(x[0][::-1] ** 2)[::-1]
        db = 10 * np.log10(e / e[0] + 1e-30)
        t = (np.argmax(db < -35) - np.argmax(db < -5)) / RATE * 2
        print(f"{name}: {x.shape[1] / RATE:.2f} s, dies away in {t:.2f} s, sides alike {np.corrcoef(x)[0, 1]:.2f}")


if __name__ == "__main__":
    main()
