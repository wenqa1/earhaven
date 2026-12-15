import cmath
import hashlib
import json
import math
from pathlib import Path
import subprocess
import sys
import unittest

from validate_audio_eq import LIMIT, LOCALES, resolve_manual, resolve_package, validate, validate_eq

HERE = Path(__file__).resolve().parent
SAMPLE = (HERE / "asmr-near-ear-detail.json").read_bytes()
KEYS = {"flat", "asmr-near-ear-detail", "soft-sibilance", "late-night-warm-bass", "vocal-clarity"}


def encode(document):
    return json.dumps(document, ensure_ascii=False).encode("utf-8")


def band(frequency, gain, quality=1000):
    return dict(type="peak", frequencyHz=frequency, gainDbTenths=gain, qMilli=quality)


def eq(preamp, *filters):
    return dict(preampDbTenths=preamp, filters=list(filters))


def response(plan, hz, rate):
    z = cmath.exp(-1j * math.tau * hz / rate)
    z2 = z * z
    value = plan.preamp
    for b0, b1, b2, a1, a2 in plan.coefficients:
        value *= (b0 + b1 * z + b2 * z2) / (1.0 + a1 * z + a2 * z2)
    return abs(value)


class AudioEqPackageTests(unittest.TestCase):
    def reject(self, path, values):
        for value in values:
            with self.subTest(path=path, value=value):
                item = json.loads(SAMPLE)
                obj = item
                for key in path[:-1]:
                    obj = obj[key]
                obj[path[-1]] = value
                with self.assertRaises(ValueError):
                    validate(encode(item))

    def test_five_named_samples_have_all_six_languages(self):
        self.assertEqual({p.stem for p in HERE.glob("*.json")}, KEYS)
        for key in sorted(KEYS):
            with self.subTest(key=key):
                raw = (HERE / (key + ".json")).read_bytes()
                item = validate(raw)
                self.assertEqual(item.identifier, "audioeq.samples." + key)
                self.assertEqual(item.revision, 1)
                self.assertEqual({name for name, _ in item.names}, LOCALES)
                self.assertEqual(item.digest, hashlib.sha256(raw).hexdigest())
                prepared = resolve_package(raw, sample_rate_hz=48000)
                if key == "flat":
                    self.assertEqual((item.eq.preamp_db_tenths, item.eq.peaks), (0, ()))
                    self.assertTrue(prepared.bypass)
                else:
                    self.assertEqual(prepared.result, "ready")
                    self.assertFalse(prepared.bypass)

    def test_strict_bytes_and_number_types(self):
        valid_limit = SAMPLE.ljust(LIMIT)
        self.assertEqual(validate(valid_limit).digest, hashlib.sha256(valid_limit).hexdigest())
        for data in (b"", b"\xff", b"\xef\xbb\xbf" + SAMPLE, SAMPLE[:-3], SAMPLE.ljust(LIMIT + 1),
                     SAMPLE+b"{}", b"null", b"["*1700+b"]"*1700):
            with self.subTest(n=len(data), head=data[:8]), self.assertRaises(ValueError):
                validate(data)
        self.reject(["schemaVersion"], [True, 1.0, "1", 0, 2, None, float("inf")])
        self.reject(["revision"], [False, 0, -1, 2147483648, 12345678901, float("nan")])
        self.reject(["eq", "preampDbTenths"], ["-95", True, -9.5, 1, -241, None])

    def test_duplicates_after_decoding_are_rejected(self):
        for raw in (SAMPLE.replace(b'"revision":', br'"revisi\u006fn": 9, "revision":', 1),
                    SAMPLE.replace(b'"qMilli":', br'"\u0071Milli": 1000, "qMilli":', 1),
                    SAMPLE.replace(b'"en-US":', br'"en\u002dUS": "Other", "en-US":', 1)):
            with self.assertRaisesRegex(ValueError, "duplicate"):
                validate(raw)

    def test_names_are_plain_and_namespace_reserved(self):
        self.reject(["id"], ["audioeq.earhaven.flat", "audioeq.builtin.flat", "audioeq.bad./x",
                             "https://example.invalid", "audioeq.samples." + "x"*33])
        self.reject(["kind"], ["theme", "audio-eq", {}])
        self.reject(["name"], [{"en-US": "Only one"}, {}])
        self.reject(["name", "en-GB"], ["", " x", "x ", "x"*33, "x\u202eY", "<eq>", "https://example.invalid"])
        disallowed_surrogate = SAMPLE.replace(b"ASMR Near-ear Detail", br"\ud83d", 1)
        with self.assertRaises(ValueError):
            validate(disallowed_surrogate)

    def test_unknown_codes_permissions_and_resources_are_rejected(self):
        for field in ("url", "script", "permission", "program", "file", "credential", "media", "sampleRateHz"):
            self.reject([field], ["offsite"])
        for effect in ("limiter", "loudness", "binaural", "automation", "rawCoefficients"):
            self.reject(["eq", effect], [True])
        self.reject(["eq", "filters", 0, "type"], ["highShelf", "lowShelf", "convolution", "plugin"])
        self.reject(["eq", "filters", 0, "asset"], ["asset.wav"])
        self.reject(["eq", "filters"], ["none", [1], [band(40+i*20, -1) for i in range(7)]])

    def test_filter_type_bounds_and_frequency_order(self):
        self.reject(["eq", "filters", 0, "frequencyHz"], [19, 16001, 2800, True, 20.0])
        self.reject(["eq", "filters", 0, "gainDbTenths"], [-121, 91, True, "-12"])
        self.reject(["eq", "filters", 0, "qMilli"], [399, 5001, True, 1.0, "5000"])
        self.reject(["eq", "filters"], [[band(40, -10), band(40, 0)], [band(80, -10), band(40, -20)]])
        safe = validate_eq(eq(-30, band(20, -120, 400), band(16000, -120, 5000)))
        self.assertEqual([row.frequency_hz for row in safe.peaks], [20, 16000])

    def test_exact_headroom_and_aggregate_boost(self):
        validate_eq(eq(-150, band(100, 90), band(110, 30), band(220, -120)))
        for invalid in (eq(-149, band(100, 90), band(110, 30), band(220, -120)),
                        eq(-240, band(100, 90), band(110, 31)),
                        eq(-29, band(100, -120))):
            with self.assertRaises(ValueError):
                validate_eq(invalid)
            fallback = resolve_manual(invalid, sample_rate_hz=48000)
            self.assertEqual(fallback.result, "invalid_manual")
            self.assertTrue(fallback.bypass)

    def test_true_flat_default_zero_bands_and_invalid_package(self):
        for prepared in (resolve_package(None, sample_rate_hz=None),
                         resolve_manual(eq(0, band(1200, 0)), sample_rate_hz=None),
                         resolve_package((HERE/"flat.json").read_bytes(), sample_rate_hz=None)):
            self.assertEqual(prepared.result, "flat")
            self.assertTrue(prepared.bypass)
            self.assertEqual(prepared.coefficients, ())
        invalid = resolve_package(b'{"malformed": true}', sample_rate_hz=48000)
        self.assertEqual(invalid.result, "invalid_package")
        self.assertTrue(invalid.bypass)
        trim = resolve_manual(eq(-10), sample_rate_hz=48000)
        self.assertEqual(trim.result, "ready")
        self.assertFalse(trim.bypass)
        self.assertEqual(trim.coefficients, ())

    def test_samplerate_never_drops_unavailable_bands_or_retunes(self):
        low_rate = eq(-60, band(100, -20), band(3601, -20))
        for rate in (7999, 8000, -1, True, float("nan"), "48000", None, 192001):
            with self.subTest(rate=rate):
                result = resolve_manual(low_rate, sample_rate_hz=rate)
                self.assertEqual(result.result, "unsupported_rate")
                self.assertTrue(result.bypass)
        edge = resolve_manual(eq(-30, band(3600, -60)), sample_rate_hz=8000)
        self.assertEqual(edge.result, "ready")
        self.assertEqual(len(edge.coefficients), 1)
        self.assertEqual(resolve_manual(low_rate, sample_rate_hz=44100).result, "ready")

    def test_reference_peak_matches_declared_db(self):
        fs = 48000
        plan = resolve_manual(eq(-90, band(1000, 60)), sample_rate_hz=fs)
        self.assertEqual(plan.result, "ready")
        self.assertAlmostEqual(20 * math.log10(response(plan, 1000, fs)), -3.0, places=8)
        self.assertAlmostEqual(20 * math.log10(response(plan, 0, fs)), -9.0, places=8)
        self.assertAlmostEqual(20 * math.log10(response(plan, fs/2, fs)), -9.0, places=8)

    def test_each_nonflat_profile_retains_steady_state_headroom(self):
        for key in sorted(KEYS - {"flat"}):
            raw = (HERE/(key+".json")).read_bytes()
            for rate in (44100, 48000, 96000, 192000):
                with self.subTest(key=key, rate=rate):
                    result = resolve_package(raw, sample_rate_hz=rate)
                    self.assertEqual(result.result, "ready")
                    centers = [b.frequency_hz for b in validate(raw).eq.peaks]
                    for hz in [rate*j/512 for j in range(257)] + centers:
                        self.assertLessEqual(response(result, hz, rate), 10**(-3/20) + 1e-10)

    def test_hash_pins_exact_bytes_and_incorrect_pin_bypasses(self):
        digest = hashlib.sha256(SAMPLE).hexdigest()
        self.assertEqual(validate(SAMPLE, expected_sha256=digest).digest, digest)
        with self.assertRaisesRegex(ValueError, "mismatch"):
            validate(SAMPLE + b" ", expected_sha256=digest)
        for bad in ("abc", digest.upper(), digest + "\n", True):
            prepared = resolve_package(SAMPLE, sample_rate_hz=48000, expected_sha256=bad)
            self.assertEqual(prepared.result, "invalid_package")
            self.assertTrue(prepared.bypass)

    def test_cli_verifies_stdin_without_echoing_untrusted_text(self):
        cmd = [sys.executable, "-B", str(HERE / "validate_audio_eq.py")]
        yes = subprocess.run(cmd, input=SAMPLE, capture_output=True, timeout=10, check=True)
        self.assertIn(b"nothing installed", yes.stdout)
        no = subprocess.run(cmd, input=b'{"script": "UNTRUSTED TEXT"}', capture_output=True, timeout=10)
        self.assertEqual(no.returncode, 1)
        self.assertEqual(no.stdout, b"")
        self.assertNotIn(b"UNTRUSTED TEXT", no.stderr)


if __name__ == "__main__":
    unittest.main()
