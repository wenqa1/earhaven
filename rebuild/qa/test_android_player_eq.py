"""Offline checks for the EQ evidence reader. Not a device playback test."""
from pathlib import Path
import sys
import unittest
from xml.etree import ElementTree as ET

from check import ANDROID, ROOT, android_strings, parity

sys.path.insert(0, str(ROOT / "ci"))
import android_player_eq_smoke as eq


class PlayerEqualizerTests(unittest.TestCase):
    def test_equalizer_resources(self):
        def catalog(folder):
            path = ROOT / ANDROID / "res" / folder / "player_equalizer_strings.xml"
            return android_strings(path.read_text(encoding="utf-8"))[0]

        english = catalog("values")
        for text in (*eq.MESSAGES.values(), *eq.CHOICES, eq.APPLY, "Selected for playback: %1$s"):
            self.assertIn(text, english.values())
        for folder in ("values-en-rGB", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko"):
            with self.subTest(folder=folder):
                self.assertEqual(parity(english, catalog(folder)), [])

    def test_wrong_device_or_install_rejected_before_changes(self):
        for bad in ("api", "physical", "installed"):
            def sh(*args):
                return {
                    ("getprop", "ro.build.version.sdk"): b"29" if bad == "api" else b"35",
                    ("getprop", "ro.boot.qemu"): b"0" if bad == "physical" else b"1",
                    ("getprop", "ro.kernel.qemu"): b"0",
                    ("pm", "list", "packages", eq.APP): b"package:test" if bad == "installed" else b"",
                }[args]

            with self.subTest(bad=bad), self.assertRaises(RuntimeError):
                eq.prepare("emulator-5556", Path("app-debug.apk"), sh)
        with self.assertRaises(RuntimeError):
            eq.prepare("usb-phone", Path("app-debug.apk"), lambda *_: self.fail("unexpected device call"))

    def test_system_music_is_read_only_and_ambiguous_read_fails(self):
        def sh(*args):
            self.assertIn(args, (("cmd", "media_session", "volume", "--stream", "3", "--get"),
                                 ("media", "volume", "--stream", "3", "--get")))
            return b"volume is 7 in range [0..15]"

        self.assertEqual(eq.music(sh), (7, 0, 15))
        with self.assertRaises(RuntimeError):
            eq.music(lambda *args: sh(*args) * 2)

    def test_draft_commit_and_supported_state_are_distinct(self):
        current, draft = eq.ORIGINAL, eq.PRESETS["asmr"]
        panel = {"Equalizer", eq.APPLY, "Cancel", *eq.CHOICES, "Selected for playback: " + current}
        find = lambda items, label: label in items
        checked = lambda _, label: label == draft
        for state, label in eq.MESSAGES.items():
            window = panel | {label}
            self.assertEqual(eq.reading(window, current, draft, find, checked), state)
            self.assertIsNone(eq.reading(window, draft, draft, find, checked))
            self.assertIsNone(eq.reading(window, current, current, find, checked))
            self.assertIsNone(eq.reading(window, current, draft, find, lambda *_: True))
        self.assertIsNone(eq.reading(panel, current, draft, find, checked))
        self.assertIsNone(eq.reading(panel | set(eq.MESSAGES.values()), current, draft, find, checked))
        self.assertNotIn("waiting", eq.LIVE)
        self.assertNotIn("bypassed", eq.LIVE)

    def test_wrong_queue_wrong_duration_and_ambiguous_clock_do_not_prove_playback(self):
        def position(labels):
            nodes = [ET.Element("node", package=eq.APP, text=t) for t in labels]
            return eq.position(nodes, "A", "B", True, lambda _, label: label in labels)

        base = ["A", "Up next: B.wav", "App volume", "Equalizer", "Now playing", "Pause",
                "Minimize to library", "Playback position", "0:17", "−4:42"]
        self.assertEqual(position(base), 17)
        for invalid in (base + ["Play"], base + ["0:17"], base[:-1] + ["−1:42"], base[2:] + ["B", "Up next: A.wav"]):
            self.assertEqual(position(invalid), -1)

    def test_stall_restart_and_forward_jump_rejected(self):
        eq.check_advance(17, 28, 10.5)
        for after in (17, 3, 45, 18):
            with self.subTest(after=after), self.assertRaises(RuntimeError):
                eq.check_advance(17, after, 10.5)
