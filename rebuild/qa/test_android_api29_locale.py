"""Offline API 29 driver tests. No device, actual screenshot or release proof."""
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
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
        self.running = False
        self.crash_log = b""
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
            return b"en-US"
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
            self.running = True
            self.tab = False
            return b"Status: ok\r\nActivity: com.earhaven.rebuild/.MainActivity\r\n"
        if args == ("am", "force-stop", APP):
            self.running = False
            return b""
        if args == ("pidof", APP):
            if self.running:
                return str(self.pid).encode()
            raise subprocess.CalledProcessError(1, args, output=b"")
        if args == ("logcat", "-b", "crash", "-c"):
            return b""
        if args == ("logcat", "-b", "crash", "-d", "-t", "96", "-v", "brief"):
            return self.crash_log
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
        opts = dict(calibration=((b"null", b"en-US"), (b"en-US", b"en-US")), sh=self.sh,
                    probe=updates.get("sh", self.sh), layout=lambda w, h, scale: setattr(self, "scale", scale),
                    wait=self.wait, click=self.choose, capture=self.capture, find=self.find, box=self.box,
                    snapshot=lambda: (None, self.nodes()), resumed_package=lambda: "earhaven",
                    appearance_frame=lambda raw, dimensions: lambda x, y: (x % 256, y % 256, 0))
        proof.prove_locales(self.out, **{**opts, **updates})

    def test_empty_seven_cold_reopens_and_large_text(self):
        self.run_proof()
        report = json.loads((self.out / "verified/api29-locales.json").read_text())
        self.assertEqual(report["cold_choices"], ["zh-Hans", "zh-Hant", "en-GB", "en-US", "ja", "ko", "system"])
        self.assertEqual(self.pid, 9)
        self.assertEqual(report["cold_launch_pid_delayed"], [])
        self.assertEqual(report["preinstall_font_cycle"], [2, 1])
        self.assertTrue(report["preinstall_setting_materialized"])
        self.assertFalse(report["preinstall_property_materialized"])
        self.assertEqual(self.commands.count(("logcat", "-b", "crash", "-c")), 1)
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
                return b"null"
            return self.sh(*args)
        with self.assertRaisesRegex(RuntimeError, "locale-system-setting-changed"):
            self.run_proof(sh=modified)
        self.assertFalse((self.out / "verified").exists())

    def test_new_process_required(self):
        def stale(*args):
            if args[0] == "pidof" and self.pid == 2 and self.running:
                return b"1"
            return self.sh(*args)
        with self.assertRaisesRegex(RuntimeError, "stale-process-after-launch"):
            self.run_proof(probe=stale)
        self.assertFalse((self.out / "verified").exists())

    @staticmethod
    def missing():
        return subprocess.CalledProcessError(1, ["pidof", APP], output=b"")

    @staticmethod
    def java_crash(package=APP, exception="java.lang.IllegalStateException", pid=8):
        return (
            "--------- beginning of crash\n"
            f"E/AndroidRuntime( {pid:4}): FATAL EXCEPTION: inject\n"
            f"E/AndroidRuntime( {pid:4}): Process: {package}, PID: {pid}\n"
            f"E/AndroidRuntime( {pid:4}): {exception}: /pretend/user-media?secret=not-allowed\n"
        ).encode()

    def test_cold_system_slow_pid_without_relaunch(self):
        firstrun = True

        def slow_pid(*args):
            nonlocal firstrun
            if args == ("pidof", APP) and self.pid == 8 and self.running and firstrun:
                firstrun = False
                raise self.missing()
            return self.sh(*args)

        with patch.object(proof.time, "sleep") as sleep:
            self.run_proof(probe=slow_pid)
            sleep.assert_called_once()
        receipt = json.loads((self.out / "verified/api29-locales.json").read_text())
        self.assertEqual(receipt["cold_launch_pid_delayed"], ["cold-system"])
        launches = [args for args in self.commands if args[:2] == ("am", "start")]
        self.assertEqual(len(launches), 9)

    def test_cold_system_no_pid_bounded_without_relaunch(self):
        def absent(*args):
            if args == ("pidof", APP) and self.pid == 8 and self.running:
                raise self.missing()
            return self.sh(*args)

        with patch.object(proof, "PID_WINDOW", 0):
            with self.assertRaisesRegex(RuntimeError, "process-missing"):
                self.run_proof(probe=absent)
        self.assertEqual((self.out / "api29-status.txt").read_text(),
                         "cold-system\nfailure=process-missing\ncrash=no-app-crash-observed\n")
        self.assertEqual(len([args for args in self.commands if args[:2] == ("am", "start")]), 8)
        self.assertFalse((self.out / "verified").exists())

    def test_java_crash_blocks_otherwise_recovered_cold_system(self):
        def crash_on_eighth_launch(*args):
            response = self.sh(*args)
            if args[:2] == ("am", "start") and self.pid == 8:
                self.crash_log = self.java_crash()
            return response

        with self.assertRaisesRegex(RuntimeError, "crash=app-java-crash"):
            self.run_proof(sh=crash_on_eighth_launch)
        self.assertEqual((self.out / "api29-status.txt").read_text(),
                         "cold-system\nfailure=crash-check\ncrash=app-java-crash\nexception=IllegalStateException\n")
        self.assertFalse((self.out / "verified").exists())

    def test_unavailable_crash_diagnostics_cannot_pass(self):
        def no_log(*args):
            if args[:3] == ("logcat", "-b", "crash") and "-d" in args:
                raise subprocess.CalledProcessError(1, args, output=b"sensitive logcat warning")
            return self.sh(*args)

        with self.assertRaisesRegex(RuntimeError, "crash=diagnostic-unavailable") as caught:
            self.run_proof(probe=no_log)
        self.assertNotIn("sensitive", str(caught.exception))
        self.assertFalse((self.out / "verified").exists())

    def test_initial_running_or_failed_force_stop_does_not_launch_again(self):
        self.running, self.pid = True, 30
        with self.assertRaisesRegex(RuntimeError, "unexpected-process-before-launch"):
            self.run_proof()
        self.assertFalse(any(args[:2] == ("am", "start") for args in self.commands))

        self.running, self.pid = False, 0

        def terminal_stays_up(*args):
            return b"" if args == ("am", "force-stop", APP) else self.sh(*args)

        with patch.object(proof, "PID_WINDOW", 0):
            with self.assertRaisesRegex(RuntimeError, "force-stop-timeout"):
                self.run_proof(sh=terminal_stays_up)
        self.assertEqual(len([args for args in self.commands if args[:2] == ("am", "start")]), 1)
        self.assertFalse((self.out / "verified").exists())

    def test_nonempty_adb_exit_and_malformed_pid_are_not_waitable(self):
        for raw in (b"11 12", b"", b"0", b"1" * 11, b"adb: device offline"):
            with self.subTest(raw=raw), self.assertRaisesRegex(RuntimeError, "invalid-process-response"):
                proof.process_pid(lambda *args: raw)
        for err in (subprocess.CalledProcessError(1, ["x"], output=b"adb: out"),
                    subprocess.CalledProcessError(2, ["x"], output=b""),
                    subprocess.TimeoutExpired(["x"], 3), OSError("private")):
            with self.subTest(error=type(err)), patch("builtins.print") as printer:
                def transport(*args):
                    raise err
                with self.assertRaisesRegex(RuntimeError, "^process-probe-error$"):
                    proof.process_pid(transport)
                printer.assert_not_called()

    def test_launch_status_must_be_unambiguous_and_never_retried(self):
        attempts = []

        def ambiguous(*args):
            if args[:2] == ("am", "start"):
                attempts.append(args)
                return b"Status: timeout\nStatus: ok\n"
            return self.sh(*args)

        with self.assertRaisesRegex(RuntimeError, "launcher-not-confirmed"):
            self.run_proof(sh=ambiguous)
        self.assertEqual(len(attempts), 1)
        self.assertFalse((self.out / "verified").exists())

    def test_crash_header_scope_allowlisted_class_and_bounded_tail(self):
        crash = lambda raw: proof.crash_summary(lambda *args: raw)
        native = b"F/DEBUG   (   70): pid: 8, tid: 8, name: synthetic  >>> " + APP.encode() + b" <<<\n"
        wrong_native = native.replace(b">>> com.earhaven.rebuild <<<", b">>> com.earhaven.rebuild.other <<<")
        native_cmdline = b"F/DEBUG   (   70): Cmdline: " + APP.encode() + b"\n"
        self.assertEqual(crash(native), ("app-native-crash", None))
        self.assertEqual(crash(native_cmdline), ("app-native-crash", None))
        self.assertEqual(crash(wrong_native), (proof.NO_CRASH, None))
        self.assertEqual(crash(self.java_crash(APP + ".other")), (proof.NO_CRASH, None))
        self.assertEqual(crash(self.java_crash(exception="private.credentials.Exception")), ("app-java-crash", None))
        self.assertEqual(crash(self.java_crash().replace(b"PID: 8", b"PID: 9")), (proof.UNAVAILABLE, None))
        self.assertEqual(crash(self.java_crash() + b"E/AndroidRuntime(    9): java.lang.VerifyError: other PID\n"),
                         ("app-java-crash", "IllegalStateException"))
        self.assertEqual(crash(b"E/Other(   77): unrelated\n" * 96), (proof.UNAVAILABLE, None))
        self.assertEqual(crash(b"x" * (128 * 1024 + 1)), (proof.UNAVAILABLE, None))

    def test_status_does_not_echo_unknown_phase_or_class(self):
        state = proof.failure_status("cold-system\npass: forged", "system://path",
                                     ("app-java-crash", "TemporarySecretError"))
        self.assertEqual(state, "unknown-phase\nfailure=ui-or-evidence-failed\ncrash=app-java-crash\n")
        self.assertEqual(proof.failure_status("cold-system", "process-missing", ("other\npass: forged", "VerifyError")),
                         "cold-system\nfailure=process-missing\ncrash=diagnostic-unavailable\n")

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


    def calibration_probe(self, *, materialize=True, occupied=False, property_rebases=False):
        state = {"font": b"1.0", "setting": b"null", "property": b"", "changes": [], "reads": 0}

        def probe(*args):
            self.commands.append(args)
            if args == ("pm", "list", "packages", APP):
                return b"package:com.earhaven.rebuild\n" if occupied else b""
            if args == ("pidof", APP):
                raise self.missing()
            if args == ("am", "get-config"):
                return CONFIG
            if args == ("getprop", "persist.sys.locale"):
                return state["property"]
            if args == ("dumpsys", "activity", "processes"):
                return b"  mGlobalConfiguration: {" + state["font"] + b" 310mcc260mnc [en_US] ldltr}\n"
            if args == ("settings", "get", "system", "font_scale"):
                return state["font"]
            if args == ("settings", "get", "system", "system_locales"):
                state["reads"] += 1
                if materialize and state["changes"] and state["reads"] >= 2:
                    state["setting"] = b"en-US"
                return state["setting"]
            if args[:4] == ("settings", "put", "system", "font_scale"):
                self.assertIn(args[4], ("2.0", "1.0"))
                state["font"] = args[4].encode()
                state["changes"].append(args[4])
                state["reads"] = 0
                if property_rebases and args[4] == "1.0":
                    state["property"] = b"en-US"
                return b""
            self.fail("Unexpected calibration command: " + repr(args))

        return state, probe

    def test_preinstall_font_cycle_waits_for_android_locale_persistence(self):
        state, probe = self.calibration_probe()
        with patch.object(proof.time, "sleep") as wait:
            self.assertEqual(proof.calibrate_locale_before_install(self.out, probe),
                             ((b"null", b""), (b"en-US", b"")))
        self.assertEqual(wait.call_count, 3)  # two 2x samples after the null read, then two 1x samples
        self.assertEqual(state["changes"], ["2.0", "1.0"])
        self.assertEqual((self.out / "api29-status.txt").read_text(), "preinstall-locale-ready\n")
        mutations = [args for args in self.commands if args[:2] == ("settings", "put")]
        self.assertEqual(mutations, [("settings", "put", "system", "font_scale", val) for val in ("2.0", "1.0")])

    def test_preinstall_font_cycle_refuses_an_installed_app(self):
        state, probe = self.calibration_probe(occupied=True)
        with self.assertRaisesRegex(RuntimeError, "preinstall-app-present"):
            proof.calibrate_locale_before_install(self.out, probe)
        self.assertEqual(state["changes"], [])
        self.assertEqual(self.commands, [("pm", "list", "packages", APP)])

    def test_preinstall_unmaterialized_system_locale_is_not_a_baseline(self):
        state, probe = self.calibration_probe(materialize=False)
        with patch.object(proof, "FONT_CALIBRATION_WINDOW", 0):
            with self.assertRaisesRegex(RuntimeError, "preinstall-locale-setting-not-materialized"):
                proof.calibrate_locale_before_install(self.out, probe)
        self.assertEqual(state["changes"], ["2.0"])
        self.assertEqual((self.out / "api29-status.txt").read_text(),
                         "preinstall-font-2x\nfailure=preinstall-locale-setting-not-materialized\n")

    def test_preinstall_does_not_rebase_property_after_restoring_font(self):
        state, probe = self.calibration_probe(property_rebases=True)
        with patch.object(proof.time, "sleep"):
            with self.assertRaisesRegex(RuntimeError, "preinstall-font-1x.*locale-property-changed"):
                proof.calibrate_locale_before_install(self.out, probe)
        self.assertEqual(state["changes"], ["2.0", "1.0"])

    def test_ready_setting_without_effective_global_font_cannot_calibrate(self):
        state, probe = self.calibration_probe()

        def unset_font(*args):
            if args == ("dumpsys", "activity", "processes"):
                return b"  mGlobalConfiguration: {1.0 [en_US] ldltr}\n"
            if args == ("settings", "get", "system", "system_locales"):
                return b"en-US"
            return probe(*args)

        with patch.object(proof, "FONT_CALIBRATION_WINDOW", 0):
            with self.assertRaisesRegex(RuntimeError, "preinstall-font-not-settled"):
                proof.calibrate_locale_before_install(self.out, unset_font)
        self.assertEqual(state["changes"], ["2.0"])

    def test_cannot_rebase_after_install_or_entering_large_system(self):
        def after_install(*args):
            return b"null" if args[-1] == "system_locales" else self.sh(*args)

        with self.assertRaisesRegex(RuntimeError, "initial-empty-state.*locale-system-setting-changed"):
            self.run_proof(sh=after_install)
        self.assertFalse(any(args[:2] == ("am", "start") for args in self.commands))

        def at_large_viewport(*args):
            if self.scale == 2 and args == ("getprop", "persist.sys.locale"):
                return b""
            return self.sh(*args)

        with self.assertRaisesRegex(RuntimeError, "large-system.*locale-property-changed"):
            self.run_proof(sh=at_large_viewport)
        self.assertFalse((self.out / "verified").exists())


    def test_shared_driver_passes_frozen_calibration_with_no_postinstall_rebase(self):
        apk = self.out / "disposable.apk"
        apk.write_bytes(b"synthetic")
        props = {"ro.build.version.sdk": b"29", "ro.product.cpu.abi": b"x86_64",
                 "ro.kernel.qemu": b"1", "ro.build.id": b"Q-test"}
        original = ((b"null", b""), (b"en-US", b""))
        operations = []

        def adb(args, **kwargs):
            command = tuple(args[3:])
            if command == ("emu", "avd", "name"):
                return b"eh-locales-api29"
            if command[:2] == ("shell", "getprop"):
                return props[command[2]]
            if command[0] == "install":
                operations.append("install")
            return b""

        def calibrate(out, probe):
            operations.append("calibrate")
            self.assertEqual(probe("pm", "list", "packages", APP), b"")
            return original

        def prove(out, **options):
            operations.append("prove")
            self.assertIs(options["calibration"], original)

        with patch.dict(os.environ, {"EARHAVEN_ANDROID_API29_LOCALE_PROOF": "true"}, clear=True), \
                patch.object(adaptive.subprocess, "check_output", side_effect=adb), \
                patch.object(proof, "calibrate_locale_before_install", side_effect=calibrate), \
                patch.object(proof, "prove_locales", side_effect=prove):
            adaptive.main("emulator-5558", apk, self.out)
        self.assertEqual(operations, ["calibrate", "install", "prove"])

    def test_preinstall_failure_stops_shared_driver_before_install(self):
        apk = self.out / "disposable.apk"
        apk.write_bytes(b"synthetic")
        props = {"ro.build.version.sdk": b"29", "ro.product.cpu.abi": b"x86_64",
                 "ro.kernel.qemu": b"1", "ro.build.id": b"Q-test"}

        def adb(args, **kwargs):
            command = tuple(args[3:])
            self.commands.append(command)
            if command == ("emu", "avd", "name"):
                return b"eh-locales-api29"
            if command[:2] == ("shell", "getprop"):
                return props[command[2]]
            return b""

        with patch.dict(os.environ, {"EARHAVEN_ANDROID_API29_LOCALE_PROOF": "true"}, clear=True), \
                patch.object(adaptive.subprocess, "check_output", side_effect=adb), \
                patch.object(proof, "calibrate_locale_before_install", side_effect=RuntimeError("blocked")), \
                patch.object(proof, "prove_locales") as verified:
            with self.assertRaisesRegex(RuntimeError, "blocked"):
                adaptive.main("emulator-5558", apk, self.out)
        self.assertFalse(any(args[0] == "install" for args in self.commands))
        verified.assert_not_called()


if __name__ == "__main__":
    unittest.main()
