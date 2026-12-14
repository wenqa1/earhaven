"""Exercise the read-only fixture check, not either platform's favorites code."""
from pathlib import Path
import shutil
import tempfile
import unittest

from make_fixtures import make
from verify_favorite_files import compare


class FavoriteFiles(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.before = Path(tmp.name) / "source"
        self.after = Path(tmp.name) / "returned"
        make(self.before)

    def test_identical_copies_and_flat_ios_layout(self):
        shutil.copytree(self.before, self.after)
        self.assertEqual(compare(self.before, self.after), [])
        for name in ("A/雾 & Tide.wav", "B/晴昼.wav"):
            shutil.copyfile(self.before / name, self.after / Path(name).name)
        self.assertEqual(compare(self.before, self.after, ios_copies=True), [])

    def test_missing_and_same_length_edit_are_reported_not_repaired(self):
        self.after.mkdir()
        data = bytearray((self.before / "A/雾 & Tide.wav").read_bytes())
        data[-1] ^= 1
        changed = self.after / "雾 & Tide.wav"
        changed.write_bytes(data)
        failures = compare(self.before, self.after, ios_copies=True)
        self.assertEqual(len(failures), 2)
        self.assertIn("A: SHA-256 mismatch", failures)
        self.assertEqual(changed.read_bytes(), data)
        self.assertFalse((self.after / "晴昼.wav").exists())

    def test_migration_covers_all_sources_and_distinguishes_same_names(self):
        shutil.copytree(self.before, self.after)
        self.assertEqual(compare(self.before, self.after, migration_sources=True), [])
        duplicate = self.after / "B/雾 & Tide.wav"
        data = bytearray(duplicate.read_bytes())
        data[-1] ^= 1
        duplicate.write_bytes(data)
        self.assertEqual(compare(self.before, self.after), [])
        self.assertEqual(compare(self.before, self.after, migration_sources=True),
                         ["B/雾 & Tide.wav: SHA-256 mismatch"])
        self.assertEqual(duplicate.read_bytes(), data)
        duplicate.unlink()
        self.assertEqual(compare(self.before, self.after, migration_sources=True),
                         ["B/雾 & Tide.wav: missing, linked or not a regular file"])

    def test_migration_never_flattens_same_names(self):
        with self.assertRaises(ValueError):
            compare(self.before, self.after, ios_copies=True, migration_sources=True)

    def test_self_comparison_cannot_count_as_evidence(self):
        self.assertEqual(len(compare(self.before, self.before)), 2)
