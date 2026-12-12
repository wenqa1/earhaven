import unittest

from review_paths import controls_review, platform_requested, private_path, risk_level, valid_path


class PathPolicyTests(unittest.TestCase):
    def test_docs_and_translations_are_low_but_platform_translation_builds(self):
        self.assertEqual(risk_level(["README.md"]), "low")
        self.assertFalse(platform_requested("android", ["README.md"], True, full=False))
        translation = "native/android/app/src/main/res/values-zh/strings.xml"
        self.assertEqual(risk_level([translation]), "low")
        self.assertTrue(platform_requested("android", [translation], True, full=False))

    def test_unrelated_platform_can_skip_and_missing_changed_project_fails(self):
        swift = "native/ios/EarHaven/ContentView.swift"
        self.assertFalse(platform_requested("android", [swift], False, full=False))
        self.assertTrue(platform_requested("ios", [swift], True, full=False))
        with self.assertRaises(ValueError):
            platform_requested("ios", [swift], False, full=False)

    def test_workflow_requests_existing_native_builds(self):
        workflow = ".github/workflows/ci.yml"
        self.assertTrue(controls_review(workflow))
        self.assertTrue(platform_requested("ios", [workflow], True, full=False))
        self.assertFalse(platform_requested("android", [workflow], False, full=False))

    def test_lint_baseline_only_change_skips_ios_but_runs_android(self):
        baseline = ".github/scripts/review/lint_baseline.txt"
        self.assertTrue(platform_requested("android", [baseline], True, full=False))
        self.assertFalse(platform_requested("ios", [baseline], True, full=False))

    def test_lint_baseline_with_ios_source_still_runs_ios(self):
        baseline = ".github/scripts/review/lint_baseline.txt"
        swift = "native/ios/EarHaven/ContentView.swift"
        self.assertTrue(platform_requested("ios", [baseline, swift], True, full=False))
        self.assertTrue(platform_requested("android", [baseline, swift], True, full=False))

    def test_lint_baseline_with_docs_still_skips_ios(self):
        baseline = ".github/scripts/review/lint_baseline.txt"
        self.assertTrue(platform_requested("android", [baseline, "docs/lint.md"], True, full=False))
        self.assertFalse(platform_requested("ios", [baseline, "docs/lint.md"], True, full=False))

    def test_dependency_and_core_changes_are_high(self):
        for path in ("native/android/gradle/libs.versions.toml", "native/android/app/playback/MusicPlayer.kt"):
            self.assertEqual(risk_level([path]), "high")

    def test_rule_change_has_precedence_over_app_change(self):
        self.assertEqual(risk_level(["native/ios/EarHaven/ContentView.swift", ".github/workflows/ci.yml"]), "critical")
        self.assertEqual(risk_level(["native/ios/EarHaven/Info.plist"]), "critical")

    def test_traversal_or_missing_path_information_is_unknown(self):
        self.assertFalse(valid_path("../README.md"))
        self.assertEqual(risk_level([]), "unknown")

    def test_every_android_audio_extension_is_private(self):
        extensions = (
            "mp3", "mp2", "flac", "wav", "wave", "aif", "aiff", "aifc", "dsf", "dff",
            "ogg", "oga", "opus", "m4a", "m4b", "mp4", "alac", "aac", "mka", "webm", "amr",
            "ac3", "ec3", "eac3", "ac4", "ape", "wma", "wv", "mpc", "tta", "mid", "midi",
        )
        for extension in extensions:
            with self.subTest(extension=extension):
                self.assertTrue(private_path(f"music/private-track.{extension.upper()}"))

    def test_file_checks_preserve_examples_and_reject_private_files(self):
        for path in (
            "native/android/local.properties", "private/tracks/recording.wav", "native/ios/keys/signing.p12",
            ".local/cache/data", "native/android/.env.personal", "exports/device.HAR", "native/ios/AuthKey.p8",
            "exports/backup.zip", "exports/earhaven.db-wal", "tests/nas-credentials.json",
            "temp/webdav-credentials.yaml", "native/android/recordings/screen.png", "native/ios/xcuserdata/state",
            "exports/import.mkv", "logs/output.txt", "sandbox/secrets.json",
            "exports/windows.dpapi", "local/tunnel.ovpn",
        ):
            with self.subTest(path=path):
                self.assertTrue(private_path(path))
        for path in (
            ".env.example", "native/android/gradle/wrapper/gradle-wrapper.jar", "docs/assets/readme/android-player.webp",
            "native/android/app/src/main/java/com/lastwave/app/diagnostics/LogConfig.kt",
            "native/ios/Logs/Log.swift", "docs/backups/restore.md",
        ):
            with self.subTest(path=path):
                self.assertFalse(private_path(path))
