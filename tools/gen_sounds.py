#!/usr/bin/env python3
"""gen_sounds.py - synthesize the app's four subtle UI sounds as WAV assets.

Standard library only (wave, math, struct, random, os, sys). Deterministic: the
synthesis is pure arithmetic and the one noise source uses a fixed seed, so
running this script twice produces byte-identical files.

Output: app/src/main/res/raw/{tap,send,success,error}.wav
  tap.wav      ~25 ms   soft ~2 kHz blip, fast exponential decay (confirmed clicks)
  send.wav     ~80 ms   rising 600 -> 900 Hz sweep (a message was accepted)
  success.wav  ~150 ms  two-note major ding, E5 -> A5 (a turn or a test finished)
  error.wav    ~120 ms  low dull double thud, non-harsh (an error line appeared)

All files: 44100 Hz, 16-bit, mono, peak-normalized to ~0.5, well under 20 KB.
The sounds stay short and quiet on purpose: they complement the visual touch
halo (TouchFeedback.java), never replace it. Playback lives in Sounds.java.

Usage: python3 tools/gen_sounds.py [repo-root]
"""

import math
import os
import random
import struct
import sys
import wave

RATE = 44100        # sample rate, Hz
PEAK = 0.5          # peak-normalize every file to this amplitude (< 1.0: no clipping)
SEED = 20260101     # fixed seed: the noise texture is identical on every run
FADE_IN_MS = 0.5    # global raised-cosine edge fades: no click at start or end
FADE_OUT_MS = 2.0


def synth_tap(rng):
    """~25 ms soft 2 kHz blip with a fast exponential decay and a breath of air."""
    dur = 0.025
    n = int(RATE * dur)
    out = []
    for i in range(n):
        t = i / RATE
        env = math.exp(-t / 0.004) * min(1.0, t / 0.0005)   # 0.5 ms attack, 4 ms decay
        tone = math.sin(2 * math.pi * 2000 * t)
        air = rng.uniform(-1.0, 1.0) * 0.03
        out.append((tone * 0.9 + air) * env)
    return out


def synth_send(rng):
    """~80 ms linear rising sweep 600 -> 900 Hz: 'the message is on its way'."""
    dur = 0.080
    n = int(RATE * dur)
    f0, f1 = 600.0, 900.0
    out = []
    for i in range(n):
        t = i / RATE
        phase = 2 * math.pi * (f0 * t + (f1 - f0) * t * t / (2 * dur))  # linear chirp
        env = min(1.0, t / 0.003) * min(1.0, (dur - t) / 0.012)         # soft edges
        out.append(math.sin(phase) * env)
    return out


def synth_success(rng):
    """~150 ms two-note ding, E5 (659.25 Hz) then A5 (880 Hz): a major fourth.
    Quiet 2nd/3rd harmonics give a bell-ish timbre without any harshness."""
    dur = 0.150
    n = int(RATE * dur)
    out = [0.0] * n
    for freq, start in ((659.25, 0.0), (880.0, 0.075)):
        s0 = int(RATE * start)
        ln = int(RATE * 0.075)
        for i in range(ln):
            t = i / RATE
            env = math.exp(-t / 0.030) * min(1.0, t / 0.002)
            tone = (math.sin(2 * math.pi * freq * t)
                    + 0.25 * math.sin(2 * math.pi * 2 * freq * t)
                    + 0.08 * math.sin(2 * math.pi * 3 * freq * t))
            idx = s0 + i
            if idx < n:
                out[idx] += tone * env
    return out


def synth_error(rng):
    """~120 ms low dull double thud (110 Hz over a 55 Hz sub, no high content):
    clearly 'that failed' without being a harsh alarm."""
    dur = 0.120
    n = int(RATE * dur)
    out = [0.0] * n
    for start in (0.0, 0.060):
        s0 = int(RATE * start)
        ln = int(RATE * 0.055)
        for i in range(ln):
            t = i / RATE
            env = math.exp(-t / 0.012) * min(1.0, t / 0.003)
            thud = math.sin(2 * math.pi * 110 * t) + 0.3 * math.sin(2 * math.pi * 55 * t)
            grit = rng.uniform(-1.0, 1.0) * 0.05 * math.exp(-t / 0.006)
            idx = s0 + i
            if idx < n:
                out[idx] += (thud + grit) * env
    return out


def edge_fades(samples):
    """Raised-cosine fades on both edges so no file starts or ends with a click."""
    n = len(samples)
    fin = max(1, int(RATE * FADE_IN_MS / 1000.0))
    fout = max(1, int(RATE * FADE_OUT_MS / 1000.0))
    out = list(samples)
    for i in range(min(fin, n)):
        out[i] *= 0.5 - 0.5 * math.cos(math.pi * i / fin)
    for i in range(min(fout, n)):
        out[n - 1 - i] *= 0.5 - 0.5 * math.cos(math.pi * i / fout)
    return out


def quantize(samples):
    """Peak-normalize to PEAK and quantize to signed 16-bit little-endian frames."""
    peak = max((abs(s) for s in samples), default=0.0)
    scale = PEAK / peak if peak > 0 else 0.0
    frames = bytearray()
    for s in samples:
        v = max(-1.0, min(1.0, s * scale))
        q = int(math.floor(v * 32767.0 + 0.5))
        frames += struct.pack("<h", max(-32768, min(32767, q)))
    return bytes(frames)


def write_wav(path, samples):
    with wave.open(path, "wb") as wav:
        wav.setnchannels(1)          # mono
        wav.setsampwidth(2)          # 16-bit
        wav.setframerate(RATE)       # 44.1 kHz
        wav.writeframes(quantize(edge_fades(samples)))


def main(argv):
    root = argv[1] if len(argv) > 1 else os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    out_dir = os.path.join(root, "app", "src", "main", "res", "raw")
    os.makedirs(out_dir, exist_ok=True)
    rng = random.Random(SEED)        # one fixed-seed stream, consumed in a fixed order
    for name, synth in (("tap", synth_tap), ("send", synth_send),
                        ("success", synth_success), ("error", synth_error)):
        path = os.path.join(out_dir, name + ".wav")
        samples = synth(rng)
        write_wav(path, samples)
        ms = 1000.0 * len(samples) / RATE
        print("%-12s %6.1f ms  %6d bytes" % (name + ".wav", ms, os.path.getsize(path)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
