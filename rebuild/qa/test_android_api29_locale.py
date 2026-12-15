"""Offline API 29 driver tests. No device, actual screenshot or release proof."""
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
import android_adaptive_smoke as adaptive
import android_api29_locale_smoke as proof

APP = proof.APP
EXPECTED = proof.EXPECTED
CONFIG = b"config: mcc310-mnc260-en-rUS-ldltr-sw540dp-w540dp-h1400dp-portrait-mdpi-1440x540-v29\nabi: x86_64,x86\n"


class TestAPI29(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.out = Path(temp.name)
        (self.out / "apk-sha256.txt").write_text("a" * 64 + "\n")
        self.tag = ""
        self.tab = False
        self.pid = 0
        self.scale = 1
        self.clicks = []
        self.commands = []

    def sh(self, *args):
        self.commands.append(args)
        if args == ("am", "get-config"):
            return CONFIG
        if args == ("getprop", "persist.sys.locale"):
            return b"en-US"
        if args == ("settings", "get", "system", "system_locales"):
            return b"null"
        if args[:3] == ("settings", "put", "system") and args[3] == "screen_off_timeout":
            return b""
        if args == ("wm", "size"):
            width, height = proof.LARGE if self.scale == 2 else proof.NORMAL
            return f"Physical size: 540x1440\nOverride size: {width}x{height}\n".encode()
        if args == ("wm", "density"):
            return b"Physical density: 440\nOverride density: 160\n"
        if args == ("settings", "get", "system", "font_scale"):
            return str(self.scale).encode()
        if args[:2] == ("am", "start"):
            self.pid += 1
            self.tab = False
            return b"Status: ok"
        if args == ("am", "force-stop", APP):
            return b""
        if args == ("pidof", APP):
            return str(self.pid).encode()
        self.fail("Unapproved shell action in locale proof: " + repr(args))

    def nodes(self):
        _, tab, system, palette, _ = EXPECTED[self.tag or "en-US"]
        top = 1300 if self.scale == 1 else 1050
        root = ET.Element("hierarchy")
        def label(parent, value, y):
            ET.SubElement(parent, "node", package=APP, text=value, bounds=f"[28,{y}][300,{y+40}]")
        label(root, tab, top)
        if self.tab:
            label(root, palette, 100)
            for i, tag in enumerate(("", *EXPECTED)):
                y = 200 + 60*i
                row = ET.SubElement(root, "node", package=APP, enabled="true", checkable="true",
                                    checked=str(self.tag == tag).lower(), clickable="true",
                                    bounds=f"[16,{y}][400,{y+58}]")
                label(row, EXPECTED[tag][0] if tag else system, y + 8)
        else:
            label(root, "Open audio", 200)
            label(root, "Open MP4 video", 300)
        return list(root.iter("node"))

    @staticmethod
    def box(node):
        return tuple(map(int, re.findall(r"\d+", node.get("bounds"))))

    def find(self, nodes, label, area=lambda _: True):
        return [self.box(node) for node in nodes if node.get("text") == label and area(self.box(node))]

    def choose(self, label, **kwargs):
        self.clicks.append(label)
        if label == EXPECTED[self.tag or "en-US"][1]:
            self.tab = True
            return
        self.assertTrue(self.tab)
        if label == EXPECTED[self.tag or "en-US"][2]:
            self.tag = ""
        else:
            self.tag = next(k for k, v in EXPECTED.items() if v[0] == label)

    def wait(self, fn, message):
        nodes = self.nodes()
        if not fn(nodes):
            raise RuntimeError(message)
        return None, nodes

    @staticmethod
    def stub_header(size, color=6):
        return b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR" + struct.pack(">IIBBBBB", *size, 8, color, 0, 0, 0) + b"CRC!"

    def capture(self, name, matches):
        self.wait(matches, "Wrong capture state")
        size = proof.LARGE if self.scale == 2 else proof.NORMAL
        (self.out / (name + ".png")).write_bytes(self.stub_header(size) + name.encode())  # test double, no pixels

    def run_proof(self, **updates):
        opts = dict(sh=self.sh, layout=lambda w, h, scale: setattr(self, "scale", scale),
                    wait=self.wait, click=self.choose, capture=self.capture, find=self.find, box=self.box,
                    snapshot=lambda: (None, self.nodes()), resumed_package=lambda: "earhaven",
                    appearance_frame=lambda raw, dimensions: lambda x, y: (x % 256, y % 256, 0))
        proof.prove_locales(self.out, **{**opts, **updates})

    def test_empty_seven_cold_reopens_and_large_text(self):
        self.run_proof()
        report = json.loads((self.out / "verified/api29-locales.json").read_text())
        self.assertEqual(report["cold_choices"], ["zh-Hans", "zh-Hant", "en-GB", "en-US", "ja", "ko", "system"])
        self.assertEqual(self.pid, 9)
        self.assertEqual(self.commands.count(("am", "force-stop", APP)), 8)
        self.assertEqual(self.tag, "")
        self.assertEqual(len(report["png_sha256"]), 9)
        for name, digest in report["png_sha256"].items():
            self.assertEqual(hashlib.sha256((self.out / "verified" / name).read_bytes()).hexdigest(), digest)
        self.assertTrue(all(row[0] in self.clicks for row in EXPECTED.values()))
        self.assertNotIn("Open audio", self.clicks)
        self.assertNotIn("Open MP4 video", self.clicks)
        self.assertEqual(report["release_decision"], "NO-GO")

    def test_wrong_target_or_combined_proofs(self):
        props = {"ro.build.version.sdk": b"29", "ro.product.cpu.abi": b"x86_64", "ro.kernel.qemu": b"1"}
        stub = lambda cmd, prop: props[prop]
        with patch.dict(os.environ, {}, clear=True):
            proof.check_target("emulator-5558", stub)
            for prop in props:
                with patch.dict(props, {prop: b"wrong"}), self.assertRaises(RuntimeError):
                    proof.check_target("emulator-5558", stub)
            with self.assertRaises(RuntimeError):
                proof.check_target("emulator-5556", stub)
            with patch.dict(os.environ, {"EARHAVEN_ANDROID_VIDEO_PROOF": "true"}), self.assertRaises(RuntimeError):
                proof.check_target("emulator-5558", stub)

    def test_refuse_wrong_avd_before_any_mutation(self):
        with patch.dict(os.environ, {"EARHAVEN_ANDROID_API29_LOCALE_PROOF": "true"}), \
                patch.object(adaptive.subprocess, "check_output", return_value=b"eh-adaptive\n") as adb:
            with self.assertRaises(SystemExit):
                adaptive.main("emulator-5558", self.out / "missing.apk", self.out)
            self.assertEqual(adb.call_count, 1)
            self.assertEqual(adb.call_args.args[0][-3:], ["emu", "avd", "name"])

    def test_wrong_device_locale_multiple_or_stale_config(self):
        for data in (b"", CONFIG * 2, CONFIG.replace(b"rUS", b"rGB"), CONFIG.replace(b"v29", b"v35"),
                     CONFIG.replace(b"en-rUS", b"fr-rFR,en-rUS")):
            with self.assertRaises(RuntimeError):
                proof.system_locale(lambda *args: data)

    def test_changed_os_locale_preference_even_if_ui_matches(self):
        def modified(*args):
            if self.tag and args[-1] == "system_locales":
                return b"en-US"
            return self.sh(*args)
        with self.assertRaisesRegex(RuntimeError, "preference changed"):
            self.run_proof(sh=modified)
        self.assertFalse((self.out / "verified").exists())

    def test_new_process_required(self):
        def stale(*args):
            return b"123" if args[0] == "pidof" else self.sh(*args)
        with self.assertRaisesRegex(RuntimeError, "new foreground process"):
            self.run_proof(sh=stale)

    def test_cold_reopen_must_not_reset_choice(self):
        def reset(*args):
            if args[:2] == ("am", "force-stop"):
                self.tag = ""
            return self.sh(*args)
        with self.assertRaises((RuntimeError, StopIteration, AssertionError)):
            self.run_proof(sh=reset)
        self.assertFalse((self.out / "verified").exists())

    def test_clipped_rows_wrong_selection_and_foreground(self):
        self.tab = True
        nodes = self.nodes()
        self.assertTrue(proof.radio_group(nodes, self.box, ""))
        self.assertFalse(proof.radio_group(nodes, self.box, "en-US"))
        next(n for n in nodes if n.get("checkable")).set("bounds", "[16,200][400,202]")
        self.assertFalse(proof.radio_group(nodes, self.box, ""))
        with self.assertRaisesRegex(RuntimeError, "State or process"):
            self.run_proof(resumed_package=lambda: "other")

    def test_blank_or_repeated_native_evidence_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "Blank"):
            self.run_proof(appearance_frame=lambda raw, dimensions: lambda x, y: (0, 0, 0))
        self.assertFalse((self.out / "verified").exists())

    def test_wrong_physical_or_logical_dimensions_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "physical panel"):
            proof.require_viewport(b"Physical size: 1080x1920\nOverride size: 420x1200\n", proof.LARGE)
        with self.assertRaisesRegex(RuntimeError, "physical panel"):
            proof.require_viewport(b"Physical size: 540x1440\nOverride size: 540x1200\n", proof.LARGE)
        self.assertEqual(proof.native_capture_size(self.stub_header(proof.NORMAL), proof.LARGE), proof.NORMAL)
        self.assertEqual(proof.native_capture_size(self.stub_header(proof.LARGE), proof.LARGE), proof.LARGE)
        for bad in (self.stub_header((540, 1200)), self.stub_header(proof.LARGE, 3), b"not PNG"):
            with self.assertRaises(RuntimeError):
                proof.native_capture_size(bad, proof.LARGE)

    def test_reused_native_evidence_rejected(self):
        def same(name, matches):
            self.capture(name, matches)
            (self.out / (name + ".png")).write_bytes(self.stub_header(proof.NORMAL))
        with self.assertRaisesRegex(RuntimeError, "Repeated"):
            self.run_proof(capture=same)
        self.assertFalse((self.out / "verified").exists())


if __name__ == "__main__":
    unittest.main()
