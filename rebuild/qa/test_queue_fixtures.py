"""Check only the queue test signals. Native playback still needs its own evidence."""
from pathlib import Path
import struct
import tempfile
import unittest
import wave

from make_fixtures import make_queue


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
