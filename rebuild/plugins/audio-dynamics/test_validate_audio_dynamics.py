import hashlib
import json
import math
from pathlib import Path
import random
import subprocess
import sys
import unittest

from validate_audio_dynamics import (
    BYPASS, LIMIT, LOCALES, MAX_FRAMES, render_fixture, resolve_package, validate, validate_controls,
)

HERE = Path(__file__).resolve().parent
NIGHT_RAW = (HERE / "gentle-night-compression.json").read_bytes()
PEAK_RAW = (HERE / "sample-peak-protection.json").read_bytes()
NIGHT = json.loads(NIGHT_RAW)["dynamics"]
PEAK = json.loads(PEAK_RAW)["dynamics"]
BYPASS_DATA = {"mode": "bypass"}


class DynamicsTests(unittest.TestCase):
    def reject_manifest(self, raw, path, values):
        for value in values:
            with self.subTest(path=path, value=value):
                doc = json.loads(raw)
                field = doc
                for key in path[:-1]:
                    field = field[key]
                field[path[-1]] = value
                with self.assertRaises(ValueError):
                    validate(json.dumps(doc, ensure_ascii=False).encode())

    def test_all_three_named_packages_and_exact_digest(self):
        expected = {"transparent-bypass": "bypass", "gentle-night-compression": "nightCompression",
                    "sample-peak-protection": "samplePeakProtection"}
        self.assertEqual({p.stem for p in HERE.glob("*.json")}, expected.keys())
        for key, mode in expected.items():
            with self.subTest(key=key):
                raw = (HERE / (key + ".json")).read_bytes()
                digest = hashlib.sha256(raw).hexdigest()
                item = validate(raw, expected_sha256=digest)
                self.assertEqual({locale for locale, _ in item.names}, LOCALES)
                self.assertEqual((item.identifier, item.revision, item.digest, item.dynamics.mode),
                                 ("audiodynamics.samples." + key, 1, digest, mode))

    def test_suspicious_and_unsigned_data_does_not_become_controls(self):
        self.reject_manifest(NIGHT_RAW, ["id"], ["https://example.invalid", "audiodynamics.earhaven.foo",
                                                "audiodynamics.builtin.foo", "audiodynamics.no./file"])
        self.reject_manifest(NIGHT_RAW, ["name"], [{"en-US": "Only one"}])
        self.reject_manifest(NIGHT_RAW, ["name", "en-US"], ["abc\u202e", " too early", "x ", "<code>", "x" * 33])
        for forbidden in ("widget", "code", "metadata", "sidechain", "file", "url", "auth", "media", "permissions"):
            self.reject_manifest(NIGHT_RAW, [forbidden], ["untrusted"])
        for forbidden in ("makeupGain", "lookaheadMs", "autoGain", "sidechain", "shelf", "coefficients"):
            self.reject_manifest(NIGHT_RAW, ["dynamics", forbidden], [0])
        self.reject_manifest(PEAK_RAW, ["dynamics", "attackMs"], [0])
        self.reject_manifest(PEAK_RAW, ["dynamics", "mode"], ["truePeak", "loudness", "binaural"])

    def test_raw_boundaries_and_escaped_duplicates(self):
        validate(NIGHT_RAW.ljust(LIMIT))
        for raw in (b"", b"\xff", b"\xef\xbb\xbf" + NIGHT_RAW, NIGHT_RAW[:-3],
                    NIGHT_RAW.ljust(LIMIT + 1), NIGHT_RAW + b"{}",
                    b"[" * 1700 + b"]" * 1700,
                    NIGHT_RAW.replace(b'"releaseMs":', br'"r\u0065leaseMs": 250, "releaseMs":', 1),
                    NIGHT_RAW.replace(b'"en-US":', br'"\u0065n-US": "Another", "en-US":', 1)):
            with self.subTest(length=len(raw), leading=raw[:6]), self.assertRaises(ValueError):
                validate(raw)
        self.reject_manifest(NIGHT_RAW, ["schemaVersion"], [True, 1.0, 2, "1"])
        self.reject_manifest(NIGHT_RAW, ["revision"], [0, 2147483648, 10000000000, float("nan")])

    def test_integer_bounds_and_mode_shapes(self):
        self.reject_manifest(NIGHT_RAW, ["dynamics", "ratioMilli"], [0, 1249, 4001, 1800.0, True])
        self.reject_manifest(NIGHT_RAW, ["dynamics", "thresholdDbfsTenths"], [-361, -59, "-180", float("inf")])
        self.reject_manifest(NIGHT_RAW, ["dynamics", "attackMs"], [-1, 1, 61])
        self.reject_manifest(NIGHT_RAW, ["dynamics", "releaseMs"], [49, 1001])
        self.reject_manifest(PEAK_RAW, ["dynamics", "ceilingDbfsTenths"], [-121, -4, -1, 0, False])
        self.reject_manifest(PEAK_RAW, ["dynamics", "releaseMs"], [29, 1001])
        with self.assertRaises(ValueError):
            validate_controls(dict(BYPASS_DATA, releaseMs=130))
        with self.assertRaises(ValueError):
            validate_controls({k: v for k, v in NIGHT.items() if k != "attackMs"})

    def test_absent_or_invalid_falls_back_without_claiming_success(self):
        self.assertEqual(resolve_package(None).dynamics, BYPASS)
        self.assertEqual(resolve_package(None).result, "bypass")
        self.assertEqual(resolve_package(NIGHT_RAW).result, "ready")
        digest = hashlib.sha256(NIGHT_RAW).hexdigest()
        for raw, pin in ((b'{"script":"unsafe"}', None), (NIGHT_RAW, digest.upper()),
                         (NIGHT_RAW+b" ", digest), (None, digest)):
            rejected = resolve_package(raw, expected_sha256=pin)
            self.assertEqual(rejected.result, "invalid_package")
            self.assertEqual(rejected.dynamics, BYPASS)

    def test_transparent_bypass_does_not_apply_old_gain(self):
        frames = [(-0.0, 0.0), (.03, -.25), (1, -1), (1e-310, -1e-310)]
        outcome = render_fixture(BYPASS_DATA, frames, sample_rate_hz=48000, start_gain=.2)
        self.assertEqual(outcome.frames, tuple(frames))
        self.assertEqual(math.copysign(1.0, outcome.frames[0][0]), -1.0)
        self.assertEqual(outcome.next_gain, 1.0)

    def test_stereo_linked_peak_protection_catches_instant_overshoot(self):
        rnd = random.Random(86)
        frames = [(0.001, -0.02), (0.7, -1.0), (-0.05, .99), (1.0, -0.06),
                  (0.0, 1.0), (-1.0, 0.001)]
        frames += [(rnd.uniform(-1, 1), rnd.uniform(-1, 1)) for _ in range(384)]
        for rate in (8000, 44100, 192000):
            for target_dbfs in (-120, -15, -5):
                with self.subTest(rate=rate, ceiling=target_dbfs):
                    controls = dict(PEAK, ceilingDbfsTenths=target_dbfs)
                    outcome = render_fixture(controls, frames, sample_rate_hz=rate)
                    ceiling = 10 ** (target_dbfs / 200.0)
                    self.assertGreater(max(map(abs, frames[1])), ceiling)
                    self.assertLessEqual(max(abs(value) for frame in outcome.frames for value in frame), ceiling)
                    for source, result in zip(frames, outcome.frames):
                        self.assertTrue(all(abs(a) >= abs(b) for a, b in zip(source, result)))
                        if source[0] and source[1]:
                            self.assertAlmostEqual(result[0] / source[0], result[1] / source[1], places=12)
                    self.assertGreater(outcome.next_gain, 0.0)
                    self.assertLessEqual(outcome.next_gain, 1.0)

    def test_night_compression_preserves_quiet_samples_and_reduces_sustained_loudness(self):
        frames = [(0.025, -0.02)] * 10 + [(0.95, -0.35)] * 48000
        outcome = render_fixture(NIGHT, frames, sample_rate_hz=48000)
        self.assertEqual(outcome.frames[:10], tuple(frames[:10]))
        self.assertGreater(outcome.frames[10][0], 0.8) # attack is not a peak ceiling
        threshold = 10 ** (NIGHT["thresholdDbfsTenths"]/200)
        planned = 0.95 * (threshold / 0.95) ** (1 - 1000/NIGHT["ratioMilli"])
        self.assertAlmostEqual(outcome.frames[-1][0], planned, places=9)
        for source, result in zip(frames, outcome.frames):
            self.assertTrue(all(abs(a) >= abs(b) for a, b in zip(source, result)))
            self.assertAlmostEqual(result[0] / source[0], result[1] / source[1], places=12)

    def test_near_silence_is_finite_and_does_not_spike(self):
        for controls in (NIGHT, PEAK):
            state = render_fixture(controls, [(1.0, -1.0)]*1000, sample_rate_hz=8000).next_gain
            quiet = [(0.0, -0.0), (1e-308, -1e-309), (1e-300, -1e-307)] * 200
            result = render_fixture(controls, quiet, sample_rate_hz=8000, start_gain=state)
            self.assertTrue(state < result.next_gain <= 1)
            for source, processed in zip(quiet, result.frames):
                self.assertTrue(all(math.isfinite(b) and abs(b) <= abs(a) for a, b in zip(source, processed)))

    def test_continuous_state_equals_contiguous_synthetic_block(self):
        frames = [(1.0,), (0.001,), (-0.5,)] * 130
        for controls in (NIGHT, PEAK):
            whole = render_fixture(controls, frames, sample_rate_hz=44100)
            first = render_fixture(controls, frames[:41], sample_rate_hz=44100)
            continuation = render_fixture(controls, frames[41:], sample_rate_hz=44100, start_gain=first.next_gain)
            self.assertEqual(whole.frames, first.frames + continuation.frames)
            self.assertEqual(whole.next_gain, continuation.next_gain)

    def test_malformed_out_of_bounds_and_unbounded_fixtures_fail(self):
        for frames in ([(1.0001,)], [(float("nan"),)], [(float("inf"),)], [(True,)], [("0.1",)],
                       [(0.1, 0.1, 0.1)], [(0.1,), (0.1, 0.1)], [()], object(), ((0,),)*(MAX_FRAMES+1)):
            with self.subTest(value_type=type(frames).__name__), self.assertRaises(ValueError):
                render_fixture(PEAK, frames, sample_rate_hz=48000)
        for rate in (True, 7999, 192001, "48000", 48000.0):
            with self.assertRaises(ValueError):
                render_fixture(PEAK, [(0.1,)], sample_rate_hz=rate)
        for gain in (True, -.01, 1.001, float("nan"), "0.5"):
            with self.assertRaises(ValueError):
                render_fixture(PEAK, [(0.1,)], sample_rate_hz=48000, start_gain=gain)

    def test_cli_rejects_without_echoing_untrusted_text(self):
        cli = [sys.executable, "-B", str(HERE / "validate_audio_dynamics.py")]
        yes = subprocess.run(cli, input=PEAK_RAW, check=True, capture_output=True, timeout=10)
        self.assertIn(b"nothing installed", yes.stdout)
        no = subprocess.run(cli, input=b'{"unknown": "DO NOT ECHO"}', capture_output=True, timeout=10)
        self.assertEqual(no.returncode, 1)
        self.assertEqual(no.stdout, b"")
        self.assertNotIn(b"DO NOT ECHO", no.stderr)


if __name__ == "__main__":
    unittest.main()
