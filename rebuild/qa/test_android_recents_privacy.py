"""Offline checks only: no AVD input or screenshot evidence."""
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from xml.etree import ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
import android_recents_privacy_smoke as gate

APP = b"com.earhaven.rebuild/.MainActivity"
RECORD = b"ActivityRecord{cab1 u0 " + APP + b" t99}"
LAUNCHER = "com.google.android.apps.nexuslauncher"
ENTRY = (b"   Entry token=99\n"
         b"    topApp=" + RECORD + b"\n"
         b"    snapshot=TaskSnapshot{ mId=999 mCaptureTime=1234567890 mTopActivityComponent=" + APP +
         b" mSnapshot=android.hardware.HardwareBuffer@bb (270x600) mColorSpace=sRGB IEC61966-2.1 (id=0, model=RGB)"
         b" mOrientation=1 mRotation=0 mTaskSize=Point(540, 1200) mContentInsets=[0,0][0,0]"
         b" mLetterboxInsets=[0,0][0,0] mIsLowResolution=false mIsRealSnapshot=false"
         b" mWindowingMode=1 mAppearance=0 mIsTranslucent=false mHasImeSurface=false mInternalReferences=2\n")


def cache(entry=ENTRY):
    return b"Unrelated sys fields\n SnapshotCache Task\n" + entry + b" SnapshotCache Activity\n" + ENTRY


def snapshot(raw):
    record = gate.resumed(b"  topResumedActivity=" + RECORD + b"\n")
    return gate.task_snapshot(raw, record, 1_230_000_000, 1_240_000_000)


def b(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds", "")))) or None


def tree(label="EarHaven", launcher=LAUNCHER, tile="[90,174][450,976]", thumb="snapshot", repeat=False):
    card = f"""<node package="{launcher}" resource-id="{launcher}:id/task" bounds="[90,115][450,985]">
      <node package="{launcher}" resource-id="{launcher}:id/icon" text="{label}" bounds="[250,140][290,188]"/>
      <node package="{launcher}" resource-id="{launcher}:id/{thumb}" bounds="{tile}"/>
    </node>"""
    return list(ET.fromstring("<hierarchy>" + card * (2 if repeat else 1) + "</hierarchy>").iter("node"))


class TestRecents(unittest.TestCase):
    def test_device_rejected_before_any_adb(self):
        with patch.dict(os.environ, {}, clear=True):
            fail = lambda *args: self.fail("Must not launch adb on a non-hosted target")
            with self.assertRaisesRegex(gate.Blocked, "not-isolated-hosted-runner"):
                gate.preflight("fake", fail, fail)

    def test_record_must_be_unambiguous_within_user_zero(self):
        raw = b"  topResumedActivity=" + RECORD + b"\n"
        self.assertEqual(gate.resumed(raw)[2], APP)
        self.assertIsNone(gate.resumed(raw + raw))
        self.assertIsNone(gate.resumed(raw.replace(b" u0 ", b" u10 ")))

    def test_fresh_theme_cache_has_positional_provenance(self):
        self.assertEqual(snapshot(cache()), (1_234_567_890, (270, 600), False))
        self.assertTrue(snapshot(cache(ENTRY.replace(b"mIsRealSnapshot=false", b"mIsRealSnapshot=true")))[2])

    def test_documented_aosp15_tail_variants_are_both_unterminated(self):
        record = gate.resumed(b"topResumedActivity=" + RECORD + b"\n")
        facts = {}
        early = cache()
        qpr = cache(ENTRY.rstrip() + b" mUiMode=11\n")
        for raw, fmt in ((early, "aosp15"), (qpr, "aosp15-qpr")):
            self.assertEqual(gate.task_snapshot(raw, record, 1_230_000_000, 1_240_000_000,
                                                observed=facts), (1_234_567_890, (270, 600), False))
            self.assertEqual(facts["snapshot_line_format"], fmt)
            self.assertTrue(snapshot(raw.replace(b" mIsRealSnapshot=false", b" mIsRealSnapshot=true"))[2])

    def test_unknown_or_ambiguous_task_snapshot_grammar_cannot_pass(self):
        record = gate.resumed(b"topResumedActivity=" + RECORD + b"\n")
        facts = {}
        for variant in (ENTRY.rstrip() + b"}\n", ENTRY.rstrip() + b" mUiMode=wrong\n",
                        ENTRY.rstrip() + b" mUiMode=11 other=private-raw-data\n",
                        ENTRY.replace(b" mInternalReferences=2", b" mInternalReferences=unknown")):
            self.assertIsNone(gate.task_snapshot(cache(variant), record, 0, 2_000_000_000, observed=facts))
            self.assertEqual(facts["observation"], "snapshot-line-unrecognized")
            self.assertNotIn("private-raw-data", str(facts))
        duplicate = ENTRY.replace(b" mIsRealSnapshot=false", b" mIsRealSnapshot=false mIsRealSnapshot=true")
        self.assertIsNone(gate.task_snapshot(cache(duplicate), record, 0, 2_000_000_000, observed=facts))

    def test_cache_cannot_borrow_from_wrong_task_or_controller(self):
        for raw in (cache(ENTRY.replace(b"token=99", b"token=9")), cache(ENTRY.replace(b"topApp=", b"inactiveApp=")),
                    cache(ENTRY.replace(b"cab1", b"bad55")), cache().replace(b"Cache Task", b"Cache Activity"),
                    cache(ENTRY + ENTRY), cache(ENTRY.replace(b"600", b"0"))):
            with self.subTest(raw=raw):
                self.assertIsNone(snapshot(raw))

    def test_require_fresh_coherent_capture_and_component(self):
        for entry in (ENTRY.replace(b"1234567890", b"1134567890"), ENTRY.replace(b"1234567890", b"1334567890"),
                      ENTRY.replace(b"mTopActivityComponent=" + APP, b"mTopActivityComponent=org.example/.Other"),
                      ENTRY.replace(b" mIsRealSnapshot=false", b"")):
            self.assertIsNone(snapshot(cache(entry)))
        self.assertEqual(gate.boot_ns(b"12.34 76.43\n"), 12_340_000_000)

    def test_thumbnail_requires_owned_unique_visible_system_tile(self):
        self.assertEqual(gate.thumb(tree(), LAUNCHER, b), (90, 174, 450, 976))
        for nodes in (tree("Other app"), tree(repeat=True), tree(thumb="unknown"),
                      tree(tile="[90,174][125,360]"), tree(launcher="not.launcher")):
            self.assertIsNone(gate.thumb(nodes, LAUNCHER, b))

    def test_foreground_artwork_needs_both_distinct_bands_and_visible_text(self):
        title = (40, 700, 402, 735)
        color = lambda x, y: (
            (255, 32, 224) if x < 270 else (32, 226, 255)) if y < 650 else (23, 23, 24)
        with self.assertRaisesRegex(gate.Blocked, "foreground-marked-cover-or-title-not-visible"):
            gate.foreground_measure(color, title)
        count = gate.foreground_measure(
            lambda x, y: (248, 246, 239) if 710 <= y <= 718 and 60 <= x <= 300 and x % 8 == 0 else color(x, y), title)
        self.assertGreater(min(count), 15)
        with self.assertRaises(gate.Blocked):
            gate.foreground_measure(lambda *_: (0, 0, 0), title)

    def test_pixels_exclude_absent_placeholder_and_regression(self):
        tile = (90, 174, 450, 976)
        def visible(x, y):
            return (224, 221, 227) if 90 <= x < 450 and 174 <= y < 976 else (28, 35, 43)
        self.assertEqual(gate.thumbnail_measure(visible, tile), (0, 357, 10))
        for image in (lambda *_: (0, 0, 0), lambda *_: (224, 221, 227)):
            with self.assertRaisesRegex(gate.Blocked, "placeholder-not-visibly-resolved"):
                gate.thumbnail_measure(image, tile)
        with self.assertRaisesRegex(gate.Regression, "cover-marker-visible-in-owned-card"):
            gate.thumbnail_measure(lambda x, y: (250, 35, 224) if x < 270 else (32, 226, 255), tile)

    def test_diagnostics_split_missing_permission_section_and_owned_entry(self):
        record = gate.resumed(b"topResumedActivity=" + RECORD + b"\n")
        observed = {}
        wm = b"WINDOW MANAGER WINDOWS (dumpsys window windows)\n"
        def observe(raw):
            value = gate.task_snapshot(raw, record, 1_230_000_000, 1_240_000_000,
                                       observed=observed)
            self.assertIsNone(value)
            return observed["observation"]
        self.assertEqual(observe(b"Permission Denial: private diagnostic text"), "dump-permission-denied")
        self.assertNotIn("private", str(observed))
        self.assertEqual(observe(wm), "task-cache-section-missing")
        self.assertTrue(observed["window_dump_header"])
        self.assertEqual(observe(wm + b" mSnapshotEnabled=false\n SnapshotCache Task\n SnapshotCache Activity\n"),
                         "owned-entry-missing")
        self.assertFalse(observed["task_snapshot_controller_enabled"])
        self.assertEqual(observed["task_entries_seen"], 0)
        self.assertEqual(observe(cache(ENTRY.replace(b"cab1", b"bad1"))), "cache-owner-not-matching")
        self.assertEqual(observe(cache(ENTRY.replace(b" mCaptureTime=1234567890", b""))),
                         "snapshot-fields-or-layout-unrecognized")
        self.assertFalse(observed["has_capture_time"])
        self.assertTrue(observed["has_real_flag"])
        self.assertIsNone(gate.task_snapshot(cache(ENTRY.replace(b"270x600", b"0x0")), record, 0, 2_000_000_000,
                                             observed=observed))
        self.assertFalse(observed["has_nonzero_buffer_size"])

    def test_diagnostics_distinguish_a_stale_theme_from_future_clock(self):
        record = gate.resumed(b"topResumedActivity=" + RECORD + b"\n")
        observed = {}
        baseline = snapshot(cache())
        self.assertEqual(baseline[2], False)
        self.assertIsNone(gate.task_snapshot(cache(), record, 1_240_000_000, 1_250_000_000, observed=observed,
                                             before_home=baseline))
        self.assertEqual(observed["observation"], "capture-before-home-watermark")
        self.assertTrue(observed["matches_before_home"])
        self.assertEqual(observed["snapshot_kind"], "theme")
        self.assertIsNone(gate.task_snapshot(cache(), record, 0, 1_100_000_000, observed=observed))
        self.assertEqual(observed["observation"], "capture-after-uptime-sample")
        self.assertNotIn("1234567890", str(observed))
        self.assertNotIn("matches_before_home", observed)

    def test_optional_sample_cannot_substitute_for_any_normal_evidence(self):
        record = gate.resumed(b"topResumedActivity=" + RECORD + b"\n")
        def stub(*args, timeout):
            if args == ("shell", "dumpsys", "window", "all"):
                self.assertEqual(timeout, 6)
                return cache()
            if args == ("shell", "cat", "/proc/uptime"):
                self.assertEqual(timeout, 3)
                return b"1.24 8.50\n"
            self.fail("Unexpected command")
        value, facts = gate.optional_snapshot_sample(stub, "all", record, 1_230_000_000)
        self.assertEqual(value, snapshot(cache()))
        self.assertEqual(facts["observation"], "fresh-theme")
        self.assertNotIn("cab1", str(facts))
        self.assertIsNone(gate.diagnostic_overlay_disable(
            lambda *args, **kw: b"runtime config unknown (raw text never reported)"))
        self.assertTrue(gate.diagnostic_overlay_disable(lambda *args, **kw: b"true\n"))

    @unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "synthetic fixture encoders unavailable")
    def test_local_fixture_roundtrip(self):
        with tempfile.TemporaryDirectory() as root:
            file = Path(root) / gate.FILE
            digest = gate.generate(file)
            self.assertRegex(digest, r"^[a-f0-9]{64}$")
            result = subprocess.check_output(["ffmpeg", "-nostdin", "-v", "error", "-i", str(file), "-map", "0:v:0",
                                             "-frames:v","1","-pix_fmt","rgb24","-f","rawvideo","-"], timeout=20)
            self.assertEqual(len(result), 600 * 600 * 3)
            def at(x, y):
                n = (y * 600 + x) * 3
                return result[n:n+3]
            self.assertEqual(gate.marker(at(150, 300)), 1)
            self.assertEqual(gate.marker(at(450, 300)), 2)


if __name__ == "__main__":
    unittest.main()
