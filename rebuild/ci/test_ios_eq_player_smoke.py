"""Host-only negative checks, no AVPlayer or simulator claims."""
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

import ios_eq_player_smoke as eq


class EQHostTest(unittest.TestCase):
    ticket = "0" * 32
    metrics = "125000000,48953548,9038055,0,0,-62500000,-24476774,4519028,0,0"

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.temp = Path(folder.name)
        self.marker = self.temp / "qa-eq-state"
        self.copy = self.temp / "copy.wav"
        self.go = self.temp / "qa-eq-play"
        self.digest = eq.fixture(self.temp / eq.CLIP)
        self.copy.write_bytes((self.temp / eq.CLIP).read_bytes())

    def submit(self, value):
        self.marker.write_text(self.ticket + ":" + value, encoding="ascii")

    def observe(self):
        return eq.observe(self.temp, self.copy, self.digest, self.ticket, self.temp, time.monotonic() + 1)

    def test_stereo_and_explicit_play(self):
        self.assertEqual(self.digest.hex(), "ba16f38f90a2bdb47b50139d8b8999cc1cfac8810554056840e3d83147d8ca26")
        self.submit("parked")

        def complete(_):
            self.assertEqual(self.go.read_text(encoding="ascii"), self.ticket)
            self.submit("pass:" + self.metrics)

        with patch.object(eq.time, "sleep", side_effect=complete):
            self.assertEqual(self.observe(), self.metrics)

    def test_no_command_for_wrong_bytes_or_premature_success(self):
        self.submit("pass:" + self.metrics)
        with self.assertRaises(RuntimeError):
            self.observe()
        self.submit("parked")
        self.copy.write_bytes(b"short")
        with self.assertRaises(RuntimeError):
            self.observe()
        self.assertFalse(self.go.exists())

    def test_no_render_is_not_a_pass(self):
        for reason in eq.REASONS:
            self.submit("fail:" + reason)
            with self.assertRaises(RuntimeError):
                self.observe()
            self.assertEqual((self.temp / "stage.txt").read_text().strip(), "fail:" + reason)
            self.assertFalse(self.go.exists())

    def test_reject_incomplete_stale_bypass_gain_only_and_mixed_channels(self):
        self.submit("parked")
        with self.assertRaises(RuntimeError):
            eq.receipt(self.marker, "f" * 32)
        for value in ["", "pass", "pass:0", "pass:" + "1" * 260, "fail:not-allowed"]:
            self.submit(value)
            with self.assertRaises(RuntimeError):
                eq.receipt(self.marker, self.ticket)
        for index, altered in enumerate([0, 125000000, 0, 200001, 1001, 62500000, -62500000, 0, 200001, 1001]):
            numbers = self.metrics.split(",")
            numbers[index] = str(altered)
            self.submit("pass:" + ",".join(numbers))
            with self.assertRaises(RuntimeError):
                eq.receipt(self.marker, self.ticket)


if __name__ == "__main__":
    unittest.main()
