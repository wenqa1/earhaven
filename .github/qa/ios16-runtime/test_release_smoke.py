"""Offline contracts only. No Xcode, Apple downloads, device access or real subprocesses."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import probe
import release_smoke as smoke


def runtime(**changes):
    return dict({"identifier": probe.RUNTIME, "version": "16.0", "buildversion": "20A360",
                 "isAvailable": True}, **changes)


def pixels(*lines):
    rows = [{"text": s, "edges": [20, 40 + 50 * n, 300, 80 + 50 * n], "confidence": 0.93}
            for n, s in enumerate(lines)]
    return json.dumps({"dimensions": smoke.SIZE, "lines": {"home": rows}}).encode()


class GateTests(unittest.TestCase):
    def test_exact_apple_runtime_only(self):
        self.assertEqual(probe.CATALOG_BYTES, 6_280_680_540)
        for rows in ([runtime(version="16.2")], [runtime(buildversion="20A361")],
                     [runtime(isAvailable=False)], [runtime(), runtime()]):
            with self.subTest(rows=rows), self.assertRaises(probe.Blocked):
                probe.runtime_state(json.dumps({"runtimes": rows}))

    def test_home_requires_both_phrases_in_order(self):
        title, action = "A quieter place to listen", "Import audio or MP4"
        self.assertTrue(smoke.home_visible(pixels("A quieter place", "to listen", "↓ " + action)))
        for rows in ((), (title,), (action,), (action, title), ("Library", "Import", "MP4")):
            with self.subTest(rows=rows):
                self.assertFalse(smoke.home_visible(pixels(*rows)))

    def simulate(self, fault=None, *, environment_only=False):
        release = None if environment_only else smoke.ReleaseSmoke()
        receipt = {"result": "BLOCKED", "commit": "a" * 40}
        device = "12345678-1234-5678-1234-567812345678"
        env = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
               "RUNNER_OS": "macOS", "RUNNER_ARCH": "ARM64", "GITHUB_EVENT_NAME": "push",
               "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_REF": "refs/heads/6.3achonggou",
               "GITHUB_RUN_ATTEMPT": "1", "DEVELOPER_DIR": release.xcode if release else probe.XCODE}
        state = {}
        events = []
        installed_runtime = fault not in ("download", "wrong-image", "wrong-build", "low-space")
        fake = b"stub test only"

        def host(args, timeout):
            nonlocal installed_runtime
            if args[0] == "sw_vers":
                return b"15.8.3"
            if args[:3] == ["xcrun", "xcodebuild", "-version"]:
                return b"\n".join(release.version) if release else b"Xcode 16.1\nBuild version 16B40"
            if args[0] == "git":
                if args[1] == "rev-parse":
                    if args[2] == "HEAD":
                        return b"a" * 40
                    return b"x" * 40 if fault == "tree" else smoke.TREE.encode()
                if args[1] == "rev-list":
                    return b"a" * 40 + b" " + b"b" * 40
                if args[1] == "log":
                    tag = release.marker if release else "[ios-16-runtime-only]"
                    return (tag + (" [ios-arm]" if fault == "mixed" else "")).encode()
                if args[1] == "diff-tree":
                    return "\n".join([probe.SCRIPT, probe.WORKFLOW] + (release.paths if release else [])).encode()
                if args[1] == "hash-object":
                    return smoke.CHECKS[args[2]].encode()
                if args[1] == "status":
                    return b" M source.swift" if fault == "dirty" else b""
            if args[1:3] == ["--sdk", "iphonesimulator"]:
                return b"18.5"
            if "-downloadPlatform" in args:
                self.assertEqual(args[2:5], ["-downloadPlatform", "iOS", "-exportPath"])
                self.assertEqual(args[6:], ["-buildVersion", "16.0"])
                self.assertGreaterEqual(timeout, 900)
                (Path(args[5]) / "test.dmg").write_bytes(b"bad" if fault == "wrong-image" else fake)
                events.append("download")
                return b""
            if "-importPlatform" in args:
                events.append("import")
                installed_runtime = True
                return b""
            if Path(args[0]).name == "vision":
                if fault == "blank":
                    return pixels()
                return pixels("A quieter place to listen", "Import audio or MP4")
            raise AssertionError(args)

        def sim(*args, timeout=35):
            action = args[0]
            if args[:2] == ("list", "runtimes"):
                if not events:
                    self.assertGreaterEqual(timeout, 180)
                item = runtime(buildversion="20A361") if fault == "wrong-build" else runtime()
                return json.dumps({"runtimes": [item] if installed_runtime else []}).encode()
            if args[:2] == ("list", "devices"):
                old = dict(udid="92345678-1234-5678-1234-567812345678", name="unrelated", state="Shutdown")
                return json.dumps({"devices": {probe.RUNTIME: [old] + ([state] if state else [])}}).encode()
            events.append(action)
            if action == "create":
                self.assertEqual(args[2:], (probe.MODEL, probe.RUNTIME))
                state.update(udid=device, deviceTypeIdentifier=probe.MODEL, name=args[1], state="Shutdown")
                return device.encode()
            self.assertEqual(args[1], device)
            if action == "bootstatus":
                state["state"] = "Booted"
            elif action == "spawn":
                return b'"PID" = 0;' if fault == "boot" else b'"PID" = 42;'
            elif action == "install":
                installed.mkdir(parents=True)
                (installed / "EarHaven").write_bytes(b"alien" if fault == "binary" else fake)
            elif action == "get_app_container":
                return str(installed).encode()
            elif action == "launch":
                pid = 1 if fault == "same-pid" else events.count("launch")
                return f"{smoke.BUNDLE}: {pid}".encode()
            elif action == "io":
                Path(args[3]).write_bytes(b"dummy PNG")
            elif action == "shutdown":
                state["state"] = "Shutdown"
            elif action == "delete":
                if fault == "cleanup":
                    raise probe.Blocked("no-delete")
                state.clear()
            elif action != "terminate":
                raise AssertionError(args)
            return b""

        def build(work, result):
            exe = work / "EarHaven.app/EarHaven"
            exe.parent.mkdir()
            exe.write_bytes(fake)
            result["executable_sha256"] = smoke.digest(exe, 4096)
            return exe.parent

        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            installed = (root / "Library/Developer/CoreSimulator/Devices" / device /
                         "data/Containers/Bundle/Application" / device / "EarHaven.app")
            with patch.dict(os.environ, env), patch.object(Path, "home", return_value=root), \
                    patch.object(probe.platform, "system", return_value="Darwin"), \
                    patch.object(probe.platform, "machine", return_value="arm64"), \
                    patch.object(probe, "command", side_effect=host), patch.object(probe, "sim", side_effect=sim), \
                    patch.object(probe, "CATALOG_BYTES", len(fake)), patch.object(probe.shutil, "disk_usage") as disk, \
                    patch.object(smoke, "build", side_effect=build), patch.object(smoke.time, "sleep"):
                disk.return_value.free = 0 if fault == "low-space" else 15 * 1024**3
                probe.run(root, receipt, release)
        return receipt, events

    def test_environment_marker_stays_environment_only(self):
        receipt, events = self.simulate(environment_only=True)
        self.assertEqual(receipt["result"], "PASS_ENVIRONMENT_ONLY")
        self.assertNotIn("install", events)
        self.assertNotIn("launch", events)

    def test_two_verified_launches_one_owned_simulator(self):
        for mode in (None, "download"):
            with self.subTest(mode=mode):
                receipt, events = self.simulate(mode)
                self.assertEqual(receipt["result"], "PASS_RELEASE_HOME_SIMULATOR_ONLY")
                self.assertEqual(events.count("download"), int(mode == "download"))
                self.assertEqual(events.count("import"), int(mode == "download"))
                self.assertEqual(events.count("install"), 1)
                self.assertEqual(events.count("launch"), 2)
                self.assertEqual(events.count("terminate"), 2)
                self.assertEqual(events[-1], "delete")

    def test_blocked_conditions_cannot_pass(self):
        for fault, reason in (("mixed", "mixed-or-missing-ci-marker"), ("tree", "unpinned-app-tree"),
                              ("dirty", "dirty-checkout"), ("wrong-image", "apple-image-shape-mismatch"),
                              ("wrong-build", "runtime-version-mismatch"), ("low-space", "insufficient-storage"),
                              ("boot", "springboard-not-confirmed"), ("binary", "installed-executable-mismatch"),
                              ("same-pid", "unconfirmed-new-process"), ("blank", "release-home-not-visible"),
                              ("cleanup", None)):
            with self.subTest(fault=fault):
                receipt, events = self.simulate(fault)
                self.assertEqual(receipt["result"], "BLOCKED")
                self.assertEqual(receipt.get("reason"), reason)
                if fault == "cleanup":
                    self.assertEqual(receipt["cleanup"], "unconfirmed")
                if fault not in ("same-pid", "blank", "cleanup"):
                    self.assertNotIn("launch", events)
                if fault in ("tree", "mixed", "dirty", "low-space", "wrong-image"):
                    self.assertNotIn("create", events)


if __name__ == "__main__":
    unittest.main()
