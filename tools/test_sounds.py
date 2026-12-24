#!/usr/bin/env python3
"""Host checks for the generated UI sounds (no Android runtime).

Asserts that tools/gen_sounds.py produced the four WAV assets the app plays
through Sounds.java: they exist under app/src/main/res/raw/, parse as
RIFF/WAVE with the expected mono / 16-bit / 44100 Hz format, stay inside
their duration and size budgets, peak-normalize below clipping, and that
re-running the generator reproduces byte-identical files (determinism).

Standard library only. Run: python3 tools/test_sounds.py
"""

import hashlib
import os
import struct
import subprocess
import sys
import unittest
import wave

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAW_DIR = os.path.join(ROOT, "app", "src", "main", "res", "raw")
GENERATOR = os.path.join(ROOT, "tools", "gen_sounds.py")

# name -> (min ms, max ms) per the Task 3 budget: short and subtle
BOUNDS = {
    "tap.wav": (15, 60),
    "send.wav": (50, 150),
    "success.wav": (100, 300),
    "error.wav": (80, 250),
}
MAX_BYTES = 20 * 1024
MAX_PEAK = 0.6


def sha256(path):
    with open(path, "rb") as fh:
        return hashlib.sha256(fh.read()).hexdigest()


class SoundsAssetsTest(unittest.TestCase):

    def test_generator_and_raw_dir_exist(self):
        self.assertTrue(os.path.isfile(GENERATOR), "tools/gen_sounds.py is missing")
        self.assertTrue(os.path.isdir(RAW_DIR), "app/src/main/res/raw/ is missing")

    def test_four_wavs_exist_with_riff_wave_headers(self):
        for name in BOUNDS:
            path = os.path.join(RAW_DIR, name)
            self.assertTrue(os.path.isfile(path), "%s is missing" % name)
            with open(path, "rb") as fh:
                head = fh.read(12)
            self.assertEqual(head[:4], b"RIFF", "%s is not a RIFF file" % name)
            self.assertEqual(head[8:12], b"WAVE", "%s is not a WAVE file" % name)

    def test_wav_format_duration_size_and_peak(self):
        for name, (min_ms, max_ms) in BOUNDS.items():
            path = os.path.join(RAW_DIR, name)
            size = os.path.getsize(path)
            self.assertLess(size, MAX_BYTES, "%s exceeds the 20 KB budget" % name)
            with wave.open(path, "rb") as wav:
                self.assertEqual(wav.getnchannels(), 1, "%s must be mono" % name)
                self.assertEqual(wav.getsampwidth(), 2, "%s must be 16-bit" % name)
                self.assertEqual(wav.getframerate(), 44100, "%s must be 44100 Hz" % name)
                frames = wav.readframes(wav.getnframes())
            ms = 1000.0 * len(frames) / 2 / 44100
            self.assertGreaterEqual(ms, min_ms, "%s is shorter than %d ms" % (name, min_ms))
            self.assertLess(ms, max_ms, "%s is longer than %d ms" % (name, max_ms))
            samples = struct.unpack("<%dh" % (len(frames) // 2), frames)
            peak = max(abs(s) for s in samples) / 32768.0
            self.assertLessEqual(peak, MAX_PEAK, "%s peaks above %.1f" % (name, MAX_PEAK))
            self.assertGreater(peak, 0.3, "%s is near-silent: peak %.3f" % (name, peak))

    def test_generator_is_deterministic(self):
        before = {name: sha256(os.path.join(RAW_DIR, name)) for name in BOUNDS}
        run = subprocess.run([sys.executable, GENERATOR, ROOT],
                             capture_output=True, text=True, timeout=120)
        self.assertEqual(run.returncode, 0, "gen_sounds.py failed:\n" + run.stderr)
        after = {name: sha256(os.path.join(RAW_DIR, name)) for name in BOUNDS}
        self.assertEqual(before, after, "regenerated WAVs are not byte-identical")

    def test_playback_and_switch_are_wired(self):
        # the assets are useless without the player and the persisted off switch
        with open(os.path.join(ROOT, "app/src/main/java/ai/agentzero/a0lite/Sounds.java"),
                  encoding="utf-8") as fh:
            sounds = fh.read()
        for needle in ("R.raw.tap", "R.raw.send", "R.raw.success", "R.raw.error",
                       "USAGE_ASSISTANCE_SONIFICATION", "CONTENT_TYPE_SONIFICATION",
                       "setMaxStreams(4)", '"sounds"'):
            self.assertIn(needle, sounds, "Sounds.java lost " + needle)
        main = os.path.join(ROOT, "app/src/main/java/ai/agentzero/a0lite/MainActivity.java")
        with open(main, encoding="utf-8") as fh:
            activity = fh.read()
        for needle in ("Sounds.init(this)", "Sounds.release()",
                       "Sounds.play(this, Sounds.TAP)", "Sounds.play(this, Sounds.SEND)",
                       "Sounds.play(this, Sounds.SUCCESS)", "Sounds.play(this, Sounds.ERROR)",
                       'settingsAdd("Sounds"'):
            self.assertIn(needle, activity, "MainActivity.java lost " + needle)


if __name__ == "__main__":
    unittest.main(verbosity=2)
