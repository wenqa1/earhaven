"""Offline failure controls only. Nothing here proves a Simulator run."""
from contextlib import contextmanager
import json
import os
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import ios_video_18 as eof
import test_ios_video_current as shared

lane, phone, intel = eof.lane, eof.phone, eof.intel
UUID = "040F3B01-1382-4C6C-A993-905384FB9733"


def receipt(ticket):
    return dict(ticket=ticket, duration=48, midpoint=23.53, tail=46.1, wallSeconds=46.51, endEvents=1)


class Guards(unittest.TestCase):
    def test_injection_keeps_manual_lane_and_original_anchors_independent(self):
        with tempfile.TemporaryDirectory() as temp:
            src = lane.CI.parent / "ios/EarHaven"
            first, second = Path(temp) / "original", Path(temp) / "eof"
            for path, instrument in [(first, lane.instrument), (second, eof.instrument)]:
                shutil.copytree(src, path)
                instrument(path)
            original = (first / "ListeningRoom.swift").read_text()
            natural = (second / "ListeningRoom.swift").read_text()
            self.assertIn("playback.step(1)", original)
            self.assertIn("--qa-audio-calibration-26", original)
            self.assertNotIn(eof.FLAG, original)
            self.assertNotIn("--qa-audio-calibration-26", natural)
            self.assertEqual(natural.count(eof.FLAG), 1)
            self.assertEqual(natural.count('UIDevice.current.systemVersion == "18.5"'), 1)
            self.assertEqual(natural.count('let runtime = "18.5"'), 1)
            self.assertEqual(natural.count("await LocalVideoProbe.run("), 1)
            self.assertEqual(natural.count("await EditorialVisualProbe.runCurrentLane("), 1)
            self.assertNotIn("acceptEOFScene", original)
            self.assertEqual(natural.count("acceptEOFScene(light: scheme == .light, large: textSize == .large)"), 1)
            self.assertLess(natural.index("acceptEOFScene(light:"), natural.index("await EditorialVisualProbe.runCurrentLane("))
            self.assertIn('try? write(light ? "fail-native-content-size" : "fail-native-appearance", ticket)', natural)
            self.assertIn("playback.hasPausedLyricPosition(4)", natural)
            self.assertIn("playback.hasPausedLyricPosition(6)", natural)
            for label, _ in lane.MOVIE:
                self.assertEqual(natural.count('capture("' + label + '")'), 1)
            after = natural.split('try await capture("restored")')[1]
            self.assertNotIn("playback.step(", after)
            self.assertIn("try await playToEnd(", after)
            self.assertIn("AVPlayerItem.didPlayToEndTimeNotification, object: item", after)
            self.assertIn("wav !== item", after)
            stages = (
                'try await playToEnd(playback, item: item)',
                'step = "wav-start-and-progress"',
                'playback.current == audio && playback.playing && player.currentTime().seconds > 0.2',
                'audioPage == audio && player.rate > 0',
                'playback.pause()',
                'step = "wav-item-identity"',
                'guard let wav = player.currentItem, wav !== item,',
                '(wav.asset as? AVURLAsset)?.url.standardizedFileURL == audio.standardizedFileURL',
                'step = "wav-paused-before-ack"',
                'try require(pausedAudio())',
                'step = "wav-render-or-ack"',
                'try stage("audio")',
                'try await EditorialVisualProbe.returnedWAV(playback, host: host, stillPaused: pausedAudio)',
                'step = "wav-paused-after-ack"',
                'try require(pausedAudio() && playback.hasPausedLyricPosition(6))',
                'try stage("pass")',
            )
            positions = [after.index(label) for label in stages]
            self.assertEqual(positions, sorted(set(positions)))
            self.assertNotIn("playback.seek(", after.split("static func playToEnd(")[1])
            with self.assertRaisesRegex(RuntimeError, "disposable"):
                eof.instrument(src)

    def test_receipt_rejects_early_finish_replay_skip_or_wrong_ticket(self):
        good = receipt("a" * 32)
        self.assertEqual(eof.end_receipt(good, "a" * 32), good)
        for change in ({"ticket": "b" * 32}, {"duration": 12}, {"endEvents": 0}, {"endEvents": 2},
                       {"endEvents": True}, {"wallSeconds": 2}, {"wallSeconds": float("nan")},
                       {"wallSeconds": 75}, {"midpoint": 2}, {"tail": 45}, {"tail": 48}):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                eof.end_receipt(good | change, "a" * 32)

    def test_unchanged_26_path_retains_its_original_timeouts(self):
        mock = shared.Protocol()
        self.addCleanup(mock.doCleanups)
        mock.setUp()
        with (
            patch.object(lane, "wait_for", wraps=lane.wait_for) as wait,
            patch.object(eof.video, "observe", wraps=eof.video.observe) as observe,
        ):
            mock.drive()
        self.assertEqual(observe.call_args.kwargs["audio_stage_timeout"], 75)
        self.assertEqual([(call.args[2], call.args[3]) for call in wait.call_args_list],
                         [("started", 25), ("qa-audio", 145), ("pass", 12),
                          ("started", 25), ("qa-audio", 38), ("pass", 12)])
        self.assertTrue(all("--qa-audio-calibration-26" in args for args in mock.starts))

    def test_idle_arm_boot_and_confirmed_shutdown_only(self):
        row = dict(udid=UUID, name="iPhone 16 Pro Max", state="Shutdown",
                   deviceTypeIdentifier=phone.MODEL, isAvailable=True)
        exact = {phone.RUNTIME: [row]}
        with tempfile.TemporaryDirectory() as tmp, patch.object(eof, "available_phones", return_value=exact) as read, \
                patch.object(phone, "sim") as sim, patch.object(eof, "shutdown", return_value=True) as shutdown:
            out = Path(tmp)
            with eof.idle_arm_phone(out) as device:
                self.assertEqual(device, UUID)
            read.assert_called_once_with(timeout=30)
            self.assertEqual([call.args for call in sim.call_args_list],
                             [("bootstatus", UUID, "-b")])
            shutdown.assert_called_once_with(UUID)
            shutdown.return_value = False
            with self.assertRaisesRegex(RuntimeError, "confirm shutdown"), eof.idle_arm_phone(out):
                pass
            with self.assertRaisesRegex(ValueError, "body"), eof.idle_arm_phone(out):
                raise ValueError("body")
        for groups in ({}, {"wrong-runtime": [row]}, {phone.RUNTIME: [row, row]},
                       {**exact, "wrong-runtime": [row]}, {phone.RUNTIME: [row | {"state": "Booted"}]},
                       {phone.RUNTIME: [row | {"isAvailable": False}]},
                       {phone.RUNTIME: [row | {"name": "other"}]},
                       {phone.RUNTIME: [row | {"deviceTypeIdentifier": "other"}]}):
            with self.subTest(groups=groups), self.assertRaises(RuntimeError):
                eof.pick_idle_arm(groups)

    def test_exact_runtime_sdk_and_build(self):
        with patch.dict(os.environ, DEVELOPER_DIR=phone.DEVELOPER), patch.object(phone, "output") as read:
            for version, sdk in (("16.4\nBuild version 16F6", "26.5"),
                                 ("16.4\nBuild version 16F7", "18.5"),
                                 ("26.6\nBuild version 17F113", "26.5")):
                read.side_effect = ["15.7", "Xcode " + version, sdk]
                with self.assertRaisesRegex(RuntimeError, "Xcode"):
                    eof.require_tools()
            read.side_effect = ["15.7", "Xcode 16.4\nBuild version 16F6", "18.5"]
            eof.require_tools()

    def test_different_source_tree_dirty_files_or_missing_push_rejected(self):
        with patch.dict(os.environ, shared.ENV), patch.object(eof, "git") as git:
            sha, tree = b"a" * 40, eof.APP_TREE.encode()
            for rows in ([sha, b"d" * 40, b""], [sha, tree, b"dirty"], [b"c" * 40, tree, b""]):
                git.side_effect = rows
                with self.assertRaisesRegex(RuntimeError, "checkout"):
                    eof.source_checks()
            git.side_effect = [sha, tree, b""]
            eof.source_checks()

    def test_only_the_exact_marker_and_matching_push(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "event.json"
            env = shared.ENV | dict(GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted",
                                    RUNNER_OS="Linux", RUNNER_ARCH="X64", RUNNER_TEMP=tmp,
                                    GITHUB_WORKSPACE=str(lane.ROOT), GITHUB_REPOSITORY="wenqa1/earhaven",
                                    GITHUB_EVENT_NAME="push", GITHUB_JOB="fixtures",
                                    GITHUB_REF="refs/heads/6.3achonggou", GITHUB_EVENT_PATH=str(path))
            with patch.dict(os.environ, env), patch.object(eof.sys, "platform", "linux"), \
                    patch.object(eof.platform, "machine", return_value="x86_64"):
                def push(marker, after="a" * 40):
                    path.write_text(json.dumps(dict(after=after, head_commit=dict(id="a" * 40, message=marker))))
                for text in ("", "[ios-video-intel-26]", eof.MARKER + " [ios-video-intel-26]", eof.MARKER * 2):
                    push(text)
                    with self.assertRaises(RuntimeError):
                        eof.hosted("prepare")
                push(eof.MARKER, "d" * 40)
                with self.assertRaises(RuntimeError):
                    eof.hosted("prepare")
                push("QA: test " + eof.MARKER)
                self.assertEqual(eof.hosted("prepare"), (Path(tmp).resolve(), "x86_64"))
                with self.assertRaises(RuntimeError):
                    eof.hosted("verify")

    def test_arm_marker_labels_native_lane_only_and_never_falls_back(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "event.json"
            env = shared.ENV | dict(GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted",
                                    RUNNER_TEMP=tmp, GITHUB_WORKSPACE=str(lane.ROOT),
                                    GITHUB_REPOSITORY="wenqa1/earhaven", GITHUB_EVENT_NAME="push",
                                    GITHUB_REF="refs/heads/6.3achonggou", GITHUB_EVENT_PATH=str(path))

            def check(marker, mode, runner, machine):
                job, host, system = {"prepare": ("fixtures", "Linux", "linux"),
                                     "capture": ("native", "macOS", "darwin"),
                                     "verify": ("pixels", "Linux", "linux")}[mode]
                path.write_text(json.dumps(dict(after="a" * 40, head_commit=dict(id="a" * 40, message=marker))))
                with (patch.dict(os.environ, env | dict(GITHUB_JOB=job, RUNNER_OS=host, RUNNER_ARCH=runner)),
                      patch.object(eof.sys, "platform", system),
                      patch.object(eof.platform, "machine", return_value=machine)):
                    return eof.hosted(mode)[1]

            for mode in ("prepare", "verify"):
                self.assertEqual(check(eof.ARM_MARKER, mode, "X64", "x86_64"), "arm64")
                with self.assertRaises(RuntimeError):
                    check(eof.ARM_MARKER, mode, "ARM64", "arm64")
            self.assertEqual(check(eof.ARM_MARKER, "capture", "ARM64", "arm64"), "arm64")
            self.assertEqual(check(eof.MARKER, "capture", "X64", "x86_64"), "x86_64")
            for marker, runner, machine in (
                (eof.ARM_MARKER, "X64", "x86_64"), (eof.ARM_MARKER, "X64", "arm64"),
                (eof.ARM_MARKER, "ARM64", "x86_64"), (eof.MARKER, "ARM64", "arm64"),
                (eof.ARM_MARKER + eof.MARKER, "ARM64", "arm64"), (eof.ARM_MARKER * 2, "ARM64", "arm64"),
                (eof.ARM_MARKER.upper(), "ARM64", "arm64"),
            ):
                with self.subTest(marker=marker, runner=runner, machine=machine), self.assertRaises(RuntimeError):
                    check(marker, "capture", runner, machine)

    def test_arm_build_requires_each_thin_slice(self):
        with patch.object(phone, "output") as read:
            for wrong in ("x86_64", "arm64 x86_64", "", "arm64e"):
                read.side_effect = ["arm64", wrong]
                with self.assertRaisesRegex(RuntimeError, "thin arm64"):
                    eof.require_arm_slices(Path("app"), {"EarHaven": "x", "EarHaven.debug.dylib": "y"})
        with self.assertRaisesRegex(RuntimeError, "architecture"):
            lane.build(None, None, arch="unknown")

    def test_only_delete_a_fresh_owned_device_and_never_ignore_unconfirmed_removal(self):
        inventory = dict(runtimes=[dict(identifier=phone.RUNTIME, isAvailable=True, version="18.5")],
                         devicetypes=[dict(identifier=phone.MODEL, name=eof.TOOLS["device"])], devices={})
        with tempfile.TemporaryDirectory() as folder, patch.object(phone, "sim") as sim, \
                patch.object(phone, "check_device"), patch.object(phone, "device_rows") as devices:
            sim.side_effect = lambda op, *args, **kw: json.dumps(inventory) if op == "list" else UUID
            devices.return_value = {UUID: {}}
            with self.assertRaisesRegex(RuntimeError, "deletion"), eof.fresh_phone(Path(folder)):
                pass
            devices.return_value = {}
            with self.assertRaisesRegex(RuntimeError, "interrupted"), eof.fresh_phone(Path(folder)):
                raise RuntimeError("interrupted")
            self.assertEqual(sim.call_args.args, ("delete", UUID))
            inventory["devices"] = {phone.RUNTIME: [{"udid": UUID}]}
            with self.assertRaisesRegex(RuntimeError, "not a new"), eof.fresh_phone(Path(folder)):
                self.fail()
            self.assertEqual(sim.call_args.args[0], "create")


class Flow(unittest.TestCase):
    def setUp(self):
        # The shared protocol double checks real control flow, not native rendering.
        mock = self.mock = shared.Protocol()
        self.addCleanup(mock.doCleanups)
        mock.setUp()
        self.tmp = mock.root
        self.inputs = mock.inputs
        self.out = self.tmp / eof.CANDIDATE
        self.app = self.tmp / UUID / "EarHaven.app"
        self.app.mkdir(parents=True)
        (self.app / "EarHaven").write_bytes(b"launcher")
        (self.app / "EarHaven.debug.dylib").write_bytes(b"application")
        self.fixture = intel.seal(self.inputs, "verified-synthetic-fixtures", intel.INPUTS)
        os.environ["EXPECTED_FIXTURE_MANIFEST"] = self.fixture
        self.calls = []
        self.fault = None

        self.arch = "x86_64"

        def compile_probe(work, out, *, instrument_app, arch):
            self.assertEqual(arch, self.arch)
            self.assertIs(instrument_app, eof.instrument)
            self.calls.append("build")
            return self.app, "rgb", "vision"

        @contextmanager
        def fresh(_):
            self.calls.append("boot")
            try:
                yield UUID
            finally:
                self.calls.append("delete")

        def installed(op, device, bundle, container, **kwargs):
            self.assertEqual((op, device, bundle, container), ("get_app_container", UUID, lane.BUNDLE, "app"))
            if len(mock.starts) == 2:
                proof = receipt(mock.ticket if self.fault != "ticket" else mock.acks[0])
                if self.fault != "no-end":
                    (mock.tmp / "qa-natural-end.json").write_text(json.dumps(proof))
                if self.fault == "dylib":
                    (self.app / "EarHaven.debug.dylib").write_bytes(b"other")
            elif self.fault == "leak":
                (mock.tmp / "qa-natural-end.json").write_text("{}")
            return str(self.app)
        mock.start(patch.object(eof, "source_checks"))
        mock.start(patch.object(eof, "require_tools"))
        mock.start(patch.object(lane, "build", side_effect=compile_probe))
        mock.start(patch.object(eof, "fresh_phone", fresh))
        mock.start(patch.object(eof, "idle_arm_phone", fresh))
        mock.start(patch.object(phone, "sim", side_effect=installed))
        self.oracle = mock.start(patch.object(eof.video, "screen_matches", return_value=True))
        self.wait = mock.start(patch.object(lane, "wait_for", wraps=lane.wait_for))
        self.observer = mock.start(patch.object(eof.video, "observe", wraps=eof.video.observe))

    def delay_transition(self, marker, wav):
        # Simulate time only, while running the real 18.5 capture, movie observer
        # and ticket waiter; PCM/pixel predicates are already tested separately.
        mock = self.mock
        now, alarms = [0.0], []
        def advance(seconds):
            now[0] += seconds
            for due, action in alarms[:]:
                if now[0] >= due:
                    action()
                    alarms.remove((due, action))
        def scene(*args, **kwargs):
            mock.scene(*args, **kwargs)
            if args[4] == "restored":
                movie = mock.tmp / "qa-stage"
                movie.write_text("restored")
                mock.stage("started")
                alarms.extend([(now[0] + marker, lambda: movie.write_text("audio")),
                               (now[0] + marker + wav, mock.display_wav)])
        self.calls_clock = now
        mock.start(patch.object(eof.video.time, "monotonic", side_effect=lambda: now[0]))
        mock.start(patch.object(eof.video.time, "sleep", side_effect=advance))
        intel.capture_with_deadline.side_effect = scene

    def captured(self):
        eof.capture(self.tmp, self.arch)
        self.assertEqual(self.calls, ["build", "boot", "delete"])
        self.assertEqual(self.mock.movie, lane.MOVIE)
        self.assertTrue(all(eof.FLAG in args for args in self.mock.starts))
        self.assertEqual(len(set(self.mock.acks)), 2)
        self.assertEqual(len(set(self.mock.removed)), 2)
        self.assertEqual(self.observer.call_args.kwargs["audio_stage_timeout"], 110)
        self.assertEqual([(call.args[2], call.args[3]) for call in self.wait.call_args_list],
                         [("started", 25), ("qa-audio", 145), ("pass", 12),
                          ("started", 25), ("qa-audio", 95), ("pass", 12)])
        digest = (self.tmp / "github-output").read_text().strip().split("=")[1]
        intel.verify(self.out, eof.native_kind(self.arch), lane.LIMITS, digest, self.fixture)
        os.environ["EXPECTED_CAPTURE_MANIFEST"] = digest

    def test_full_protocol_requires_all_original_ffmpeg_checks_and_two_waves(self):
        self.captured()
        eof.verify(self.tmp)
        self.assertEqual([(call.args[2], call.args[1]) for call in self.oracle.call_args_list], lane.MOVIE)
        self.assertEqual([call.args[-1] for call in self.mock.masks.call_args_list], [4, 6, 4, 6])
        self.assertTrue((self.tmp / eof.FINAL / "manifest.json").exists())
        self.assertFalse((self.tmp / "eh-ios-video-current-verified").exists())

    def test_arm_matches_complete_eof_protocol_but_not_intel(self):
        self.arch = "arm64"
        with patch.object(phone, "output", return_value="arm64") as read:
            self.captured()
        self.assertEqual([call.args for call in read.call_args_list],
                         [("xcrun", "lipo", "-archs", str(self.app / name))
                          for name in ("EarHaven", "EarHaven.debug.dylib")])
        with self.assertRaisesRegex(RuntimeError, "provenance"):
            eof.verify(self.tmp)
        self.oracle.assert_not_called()
        eof.verify(self.tmp, self.arch)
        self.assertEqual([(call.args[2], call.args[1]) for call in self.oracle.call_args_list], lane.MOVIE)
        self.assertEqual([call.args[-1] for call in self.mock.masks.call_args_list], [4, 6, 4, 6])
        self.assertEqual(json.loads((self.tmp / eof.FINAL / "manifest.json").read_bytes())["kind"],
                         "independent-ffmpeg-arm64-ios18.5-editorial-eof")

    def test_fixed_same_ticket_scene_rejections_survive_uninstall(self):
        for failure, fresh in (("fail-native-appearance", True), ("fail-native-content-size", True),
                               ("fail-native-appearance", False), ("fail-native-unexpected", True)):
            with self.subTest(failure=failure, fresh=fresh):
                def reject(device, data, ticket, **kw):
                    value = ticket if fresh else "b" * 32
                    (data / "tmp/qa-editorial-stage").write_text(value + ":" + failure)
                    raise RuntimeError("test launch failure")
                @contextmanager
                def clean(*_):
                    data = out / "slot"
                    (data / "tmp").mkdir(parents=True)
                    try:
                        yield data
                    finally:
                        shutil.rmtree(data)
                with (tempfile.TemporaryDirectory() as temp, patch.object(lane, "launch", side_effect=reject),
                      patch.object(lane, "clean_install", clean)):
                    out = Path(temp)
                    with self.assertRaisesRegex(RuntimeError, "test launch failure"):
                        lane.two_launches(UUID, (self.app, "rgb", "vision"), self.inputs,
                                          self.mock.hashes, out, out, calibration_flag=eof.FLAG)
                    expected = failure if fresh and failure != "fail-native-unexpected" else "launch-calibration"
                    self.assertEqual((out / "stage.txt").read_text().strip(), expected)

    def test_native_arch_disagreement_rejected_even_if_resealed(self):
        self.captured()
        self.rewrite_native(lambda p: p.update(native_arch="arm64"))
        with self.assertRaisesRegex(RuntimeError, "toolchain"):
            eof.verify(self.tmp)
        self.oracle.assert_not_called()

    def test_wrong_attempt_or_unmatched_media_never_verified(self):
        self.captured()
        os.environ["GITHUB_RUN_ATTEMPT"] = "3"
        with self.assertRaisesRegex(RuntimeError, "provenance"):
            eof.verify(self.tmp)
        self.oracle.assert_not_called()

    def rewrite_native(self, mutate):
        native = self.out / "native.json"
        proof = json.loads(native.read_bytes())
        mutate(proof)
        native.write_text(json.dumps(proof))
        (self.out / "manifest.json").rename(self.tmp / "prior-manifest.json")
        os.environ["EXPECTED_CAPTURE_MANIFEST"] = intel.seal(self.out, eof.KIND, lane.LIMITS, self.fixture)

    def test_bad_eof_rejected_even_if_transported_manifest_matches(self):
        self.captured()
        self.rewrite_native(lambda p: p["natural_end"].update(wallSeconds=0))
        with self.assertRaisesRegex(RuntimeError, "natural end"):
            eof.verify(self.tmp)
        self.assertFalse((self.tmp / eof.FINAL).exists())

    def test_independent_verifier_enforces_preconfigured_budgets(self):
        self.captured()
        self.rewrite_native(lambda p: p["wait_budgets"].update(audio_marker=9999))
        with self.assertRaises(RuntimeError):
            eof.verify(self.tmp)
        self.oracle.assert_not_called()
        self.assertFalse((self.tmp / eof.FINAL).exists())

    def test_natural_end_and_receipt_after_legacy_deadlines_are_observed(self):
        self.delay_transition(marker=96, wav=45)
        self.captured()
        self.assertGreaterEqual(self.calls_clock[0], 141)

    def test_stalled_movie_marker_stops_at_scoped_deadline(self):
        self.delay_transition(marker=111, wav=0)
        with self.assertRaisesRegex(RuntimeError, "native stage timeout"):
            eof.capture(self.tmp)
        self.assertTrue(110 <= self.calls_clock[0] < 111)
        self.assertEqual((self.out / "stage.txt").read_text().strip(), "fail-timeout-audio")
        self.assertFalse((self.out / "manifest.json").exists())

    def test_stalled_wav_receipt_cannot_borrow_another_budget(self):
        self.delay_transition(marker=96, wav=96)
        with self.assertRaisesRegex(TimeoutError, "waiting for native WAV"):
            eof.capture(self.tmp)
        self.assertTrue(191 <= self.calls_clock[0] < 192)
        self.assertEqual((self.out / "stage.txt").read_text().strip(), "waiting-for-audio")
        self.assertFalse((self.out / "manifest.json").exists())

    def test_linux_checks_fifth_frame(self):
        self.captured()
        self.oracle.side_effect = [True] * 4 + [False]
        with self.assertRaisesRegex(RuntimeError, "restored"):
            eof.verify(self.tmp)
        self.assertFalse((self.tmp / eof.FINAL).exists())

    def test_old_lane_cannot_consume_new_evidence(self):
        self.captured()
        with self.assertRaisesRegex(RuntimeError, "provenance"):
            intel.verify(self.out, lane.KIND, lane.LIMITS, os.environ["EXPECTED_CAPTURE_MANIFEST"], self.fixture)

    def broken(self, fault):
        self.fault = fault
        with self.assertRaises((RuntimeError, OSError)):
            eof.capture(self.tmp)
        self.assertFalse((self.out / "manifest.json").exists())
        self.assertEqual(self.calls, ["build", "boot", "delete"])

    def test_replaced_app_binary(self):
        self.broken("dylib")

    def test_cross_launch_ticket(self):
        self.broken("ticket")

    def test_absent_notification(self):
        self.broken("no-end")

    def test_wav_run_cannot_have_eof(self):
        self.broken("leak")

    def test_rejected_return_wave_never_passes(self):
        self.mock.fault = "audio"
        with self.assertRaises(lane.visual.OCRProofError):
            eof.capture(self.tmp)
        self.assertFalse((self.out / "manifest.json").exists())
        self.assertEqual(len(self.mock.acks), 1)
        self.assertEqual(self.calls[-1], "delete")
