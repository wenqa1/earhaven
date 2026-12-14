"""Fixture and source verification tests, not app-level picker tests."""
from pathlib import Path
import shutil
import tempfile
import unittest
import wave

from make_batch_fixtures import BAD, BAD_DATA, make, tracks, verify


class BatchFixtures(unittest.TestCase):
    def test_wav_identity_and_capacity_boundary(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "baseline"
            make(root, capacity=True)
            samples = tracks(capacity=True)
            self.assertEqual(len(samples), 5 + 98)
            self.assertEqual(len(set(name for name, _, _ in samples)), len(samples))
            self.assertEqual({name for name, _, _ in samples if name.startswith("capacity/")},
                             {f"capacity/{n:03}-limit.wav" for n in range(1, 99)})
            for name, _, duration in samples:
                with wave.open(str(root / name), "rb") as wav:
                    self.assertEqual(wav.getnframes(), wav.getframerate() * duration)
            self.assertEqual((root / BAD).read_bytes(), BAD_DATA)
            with self.assertRaises(FileExistsError):
                make(root)
            self.assertEqual((root / BAD).read_bytes(), BAD_DATA)

    def test_verify_requires_returned_copy_and_reports_invalid_and_modified_items(self):
        with tempfile.TemporaryDirectory() as tmp:
            before, after = Path(tmp) / "baseline", Path(tmp) / "returned"
            make(before)
            shutil.copytree(before, after)
            self.assertEqual(verify(before, after), [])
            self.assertEqual(len(verify(before, before)), 6)
            changed = after / "other/雾 & Tide.wav"
            raw = changed.read_bytes()
            changed.write_bytes(raw[:-1] + bytes([raw[-1] ^ 1]))
            (after / BAD).unlink()
            self.assertEqual(verify(before, after), [
                "other/雾 & Tide.wav: SHA-256 mismatch",
                f"{BAD}: missing or unreadable fixture",
            ])
            self.assertNotEqual(changed.read_bytes(), raw)
