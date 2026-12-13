"""Check only the queue test signals. Native playback still needs its own evidence."""
from pathlib import Path
import shutil
import struct
import tempfile
import unittest
import wave

from make_fixtures import make_queue
from verify_favorite_files import compare


class QueueFixtures(unittest.TestCase):
    def test_distinct_tracks_match_the_manual_timeline(self):
        expected = {
            "01-Tide-A.wav": (3, 330),
            "02-Dawn-B.wav": (5, 440),
            "03-Tide-C.wav": (7, 550),
            "04-Tide-D.wav": (9, 660),
        }
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp) / "queue"
            make_queue(folder)
            self.assertEqual({p.name for p in folder.iterdir()}, set(expected))
            for name, (seconds, hz) in expected.items():
                with self.subTest(name=name), wave.open(str(folder / name), "rb") as wav:
                    self.assertEqual((wav.getnchannels(), wav.getsampwidth()), (1, 2))
                    rate = wav.getframerate()
                    self.assertEqual(wav.getnframes(), rate * seconds)
                    # Count rising zero crossings in a full second away from either fade.
                    wav.setpos(rate)
                    samples = struct.unpack(f"<{rate + 1}h", wav.readframes(rate + 1))
                    crossings = sum(a <= 0 < b for a, b in zip(samples, samples[1:]))
                    self.assertEqual(crossings, hz)
                    self.assertLessEqual(max(map(abs, samples)), 900)

    def test_existing_directory_is_never_overwritten(self):
        with tempfile.TemporaryDirectory() as temp:
            marker = Path(temp) / "01-Tide-A.wav"
            marker.write_bytes(b"not a test tone")
            with self.assertRaises(FileExistsError):
                make_queue(Path(temp))
            self.assertEqual(marker.read_bytes(), b"not a test tone")

    def test_media_retention_check_targets_all_four_and_never_repairs_files(self):
        with tempfile.TemporaryDirectory() as temp:
            before = Path(temp) / "original"
            after = Path(temp) / "observed"
            make_queue(before)
            shutil.copytree(before, after)
            self.assertEqual(compare(before, after, queue=True), [])
            self.assertEqual(len(compare(before, before, queue=True)), 4)
            missing = after / "02-Dawn-B.wav"
            missing.unlink()
            changed = after / "04-Tide-D.wav"
            data = bytearray(changed.read_bytes())
            data[-1] ^= 1
            changed.write_bytes(data)
            problems = compare(before, after, queue=True)
            self.assertEqual(len(problems), 2)
            self.assertTrue(any(p.startswith(missing.name + ":") for p in problems))
            self.assertIn(changed.name + ": SHA-256 mismatch", problems)
            self.assertFalse(missing.exists())
            self.assertEqual(changed.read_bytes(), data)
