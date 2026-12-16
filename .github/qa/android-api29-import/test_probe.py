"""Host controls for the API 29 gate. No emulator, network, or private app state."""
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree as ET
import zlib

import probe as p

PKG = "com.android.documentsui"
ENV = dict(RUNNER_ENVIRONMENT="github-hosted", GITHUB_EVENT_NAME="push", GITHUB_REPOSITORY="wenqa1/earhaven",
           GITHUB_REF="refs/heads/6.3achonggou", GITHUB_SHA="a" * 40, GITHUB_RUN_ID="1234", GITHUB_RUN_ATTEMPT="2")


def tree(*items, pkg=p.APP):
    return [ET.Element("node", package=pkg, text=s, enabled="true",
                       bounds="[50,1100][150,1150]" if s == "Library" else "[50,100][150,150]") for s in items]


def screen(elapsed, playing):
    def duration(s):
        return "%d:%02d" % divmod(s, 60)
    return tree("Moonrise", "Playback position", "Player options", "Minimize to library",
                "Pause" if playing else "Play", "Playing" if playing else "Paused", duration(elapsed),
                "−" + duration(90 - elapsed))


def png(reverse):
    # Deterministic host-only gradients exercise the real PNG decoder, not visual acceptance.
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))
    line = b"\0" + b"".join(bytes((i % 256, 255 if reverse else 0, i // 3)) for i in range(540))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 540, 1200, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(line * 1200)) + chunk(b"IEND", b""))


class Proof(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, ENV, clear=True))
        self.git = self.enterContext(patch.object(p.subprocess, "check_output", return_value=b"a" * 40))
        self.apk = self.enterContext(patch.object(p, "APK"))
        self.apk.read_bytes.return_value = b"synthetic debug bytes"
        self.shell = self.enterContext(patch.object(p, "sh", side_effect=self.sh))
        self.device = self.enterContext(patch.object(p, "adb", side_effect=self.adb))
        self.enterContext(patch.object(p.time, "sleep"))
        self.props = {"ro.build.version.sdk": b"29", "ro.product.cpu.abi": b"x86_64",
                      "ro.kernel.qemu": b"1", "sys.boot_completed": b"1"}
        self.avd = b"eh-import29-1234-2\nOK"
        self.install = b""
        self.picker = b"OPEN_DOCUMENT"
        self.pkg = PKG

    def sh(self, *args):
        if args[0] == "getprop":
            return self.props.get(args[1], b"")
        if args[:2] == ("pm", "list"):
            return self.install
        if args[:2] == ("am", "get-config"):
            return b"config: en-rUS-ldltr-port-v29"
        if args[:2] == ("settings", "get"):
            return b"en-US"
        if args[:2] == ("wm", "size"):
            return b"Physical size: 540x1200"
        if args[0] == "dumpsys":
            return (b"mResumedActivity: ActivityRecord{a u0 " + self.pkg.encode() + b"/.MainActivity}\n"
                    b"Intent { act=android.intent.action." + self.picker + b" cmp=" + PKG.encode() + b"/.Files }")
        return b""

    def adb(self, *args, **_):
        if args[:2] == ("emu", "avd"):
            return self.avd
        if args[0] == "install":
            return b"Success"
        if args[0] == "exec-out":
            return next(self.frames)
        raise AssertionError(args)

    def test_exact_owner_and_target_before_mutation(self):
        self.assertEqual(p.preflight()["attempt"], "2")
        for key in ENV:
            with self.subTest(key=key), patch.dict(os.environ, {key: "invalid"}), self.assertRaises(RuntimeError):
                p.preflight()
        for key in self.props:
            with self.subTest(key=key), patch.dict(self.props, {key: b"35"}), self.assertRaises(RuntimeError):
                p.preflight()
        self.install = b"package:com.earhaven.rebuild"
        with self.assertRaises(RuntimeError):
            p.preflight()
        self.install = b""
        self.avd = b"eh-import29-1234-1"
        with self.assertRaises(RuntimeError):
            p.preflight()
        self.assertTrue(all(c.args[0] in ("getprop", "pm", "am", "settings") for c in self.shell.call_args_list))
        self.assertTrue(all(c.args[0] == "emu" for c in self.device.call_args_list))

    def test_open_document_only(self):
        p.foreground(PKG, picker=True)
        self.picker = b"GET_CONTENT"
        with self.assertRaises(RuntimeError):
            p.foreground(PKG, picker=True)
        self.picker = b"OPEN_DOCUMENT"
        self.pkg = "fake." + PKG
        with self.assertRaises(RuntimeError):
            p.foreground(PKG, picker=True)

    def test_session_only_autoplay_wrong_track_clock_and_ambiguous_tap_fail(self):
        for bad in (*p.NOT_IDLE, "Of those added, available for this session only: 1"):
            with self.subTest(bad=bad), patch.object(p, "snapshot", return_value=tree(*p.REPORT, bad)):
                with self.assertRaises(RuntimeError):
                    p.wait(lambda n: p.REPORT <= p.labels(n))
        self.assertFalse(p.player(screen(2, True), "Moonrise", False))
        self.assertFalse(p.player(screen(2, False), "Undertow", False))
        self.assertFalse(p.player(screen(2, False)[:-1], "Moonrise", False))
        with self.assertRaises(RuntimeError):
            p.tap(tree("Pause", "Pause"), "Pause")
        self.shell.assert_not_called()

    def test_unverified_stale_pid_and_changed_sources_fail(self):
        missing = subprocess.CalledProcessError(1, "pidof", output=b"")
        with patch.object(p, "probe", side_effect=[b"44", missing, missing, b"44"]), \
                patch.object(p, "sh", side_effect=[b"", b"Status: ok"]):
            with self.assertRaises(RuntimeError):
                p.launch(b"44")
        with patch.object(p, "sh", side_effect=[b"abc file", b"bad file"]):
            with self.assertRaises(RuntimeError):
                p.check_sources(dict(zip(p.FILES, ("abc", "xyz"))))

    def test_truncated_and_repeated_frames_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d)
            self.pkg = p.APP
            self.frames = iter((png(False), png(False), png(True)[:-5]))
            _, left = p.picture(out, "library.png")
            _, same = p.picture(out, "paused.png")
            self.assertFalse(p.distinct_home_and_player(left, same))
            with self.assertRaises(RuntimeError):
                p.picture(out, "paused.png")

    def test_wrong_attempt_stale_checkout_and_unadvanced_clock_fail(self):
        self.git.return_value = b"d" * 40
        with self.assertRaises(RuntimeError):
            p.preflight()
        self.device.assert_not_called()
        with patch.object(p, "snapshot", return_value=screen(1, True)), \
                patch.object(p.time, "monotonic", side_effect=range(60)):
            with self.assertRaises(TimeoutError):
                p.play_and_pause(tree(*p.LIBRARY))
        self.assertEqual(len([c for c in self.shell.call_args_list if c.args[:2] == ("input", "tap")]), 1)

    def test_complete_control_flow_and_receipt(self):
        self.frames = iter((png(False), png(True)))
        docs = tree(*p.FILES, pkg=PKG)
        views = iter([tree("Open audio", "Open MP4 video", "Library"), tree("No audio added yet", "Add audio"),
                      tree("Choose files"), docs, docs, tree(*p.FILES, "1 selected", pkg=PKG),
                      tree(*p.FILES, "2 selected", "Open", pkg=PKG), tree(*p.REPORT), tree(*p.LIBRARY),
                      tree("Library", "Play", "EarHaven", "Moonrise"), tree(*p.LIBRARY), tree(*p.LIBRARY),
                      screen(1, True), screen(3, True), screen(4, False), screen(4, False)])

        def read():
            nodes = next(views)
            self.pkg = nodes[0].get("package")
            return nodes

        with tempfile.TemporaryDirectory() as d, patch.object(p, "snapshot", side_effect=read), \
                patch.object(p, "stage_samples", return_value=dict(zip(p.FILES, ("c" * 64, "d" * 64)))), \
                patch.object(p, "check_sources") as check, patch.object(p, "crash_summary", return_value=(p.NO_CRASH, None)), \
                patch.object(p, "launch", side_effect=[b"44", b"88"]) as launch, \
                patch.object(p, "process_pid", return_value=b"88"):
            marks = []
            p.run(Path(d), marks.append)
            self.assertEqual(marks[-1], "passed")
            self.assertEqual([call.args for call in launch.call_args_list], [(), (b"44",)])
            self.assertEqual(set(os.listdir(d)), {"receipt.json", "library.png", "paused.png"})
            raw = (Path(d) / "receipt.json").read_text()
            self.assertLessEqual(len(raw), 2048)
            self.assertNotRegex(raw, r"Moonrise|Undertow|\.wav|/sdcard|://|\.xml|pid")
            receipt = json.loads(raw)
            self.assertEqual(receipt["playing_s"], [1, 3])
            self.assertEqual(receipt["paused_s"], receipt["paused_reread_s"])
            self.assertNotEqual(receipt["library_png_sha256"], receipt["paused_png_sha256"])
            check.assert_called_once()
            self.assertIsNone(next(views, None))


if __name__ == "__main__":
    unittest.main()
