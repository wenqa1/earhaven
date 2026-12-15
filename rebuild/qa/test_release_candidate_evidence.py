"""Synthetic fixtures only: do not imply an SDK build or signing result."""
import contextlib
import hashlib
import io
import json
from pathlib import Path
import plistlib
import sys
import tempfile
import unittest
from unittest import mock
import warnings
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
import release_candidate_evidence as evidence

SHA = "a1" * 20
PACKAGE = "com.earhaven.rebuild"
PRIVACY = plistlib.dumps({"NSPrivacyTracking": False})
INFO = {
    "CFBundleIdentifier": PACKAGE,
    "CFBundlePackageType": "APPL",
    "CFBundleSupportedPlatforms": ["iPhoneSimulator"],
    "CFBundleShortVersionString": "0.1.0",
    "CFBundleVersion": "1",
    "UIBackgroundModes": ["audio"],
}
MANIFEST = f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="{PACKAGE}" android:versionCode="1" android:versionName="0.1.0">
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"/>
    <application android:debuggable="true">
      <service android:name=".BackgroundPlaybackService" android:exported="false"
               android:foregroundServiceType="mediaPlayback"/>
    </application>
    </manifest>'''.encode()


def zipped(*members):
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w") as package:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", category=UserWarning)
            for name, contents in members:
                package.writestr(name, contents)
    return stream


class ReleaseEvidenceTest(unittest.TestCase):
    def test_checkout_requires_exact_full_sha_and_no_changes(self):
        with mock.patch.object(evidence, "git") as git:
            git.side_effect = [b"", (SHA + "\n").encode(), b""]
            evidence.check_checkout(Path("."), SHA)
            git.side_effect = [b"", (SHA + "\n").encode(), b"?? unknown"]
            with self.assertRaisesRegex(evidence.EvidenceError, "not clean"):
                evidence.check_checkout(Path("."), SHA)
            git.side_effect = [b"", ("b" * 40 + "\n").encode()]
            with self.assertRaisesRegex(evidence.EvidenceError, "not the recorded"):
                evidence.check_checkout(Path("."), SHA)
            with self.assertRaisesRegex(evidence.EvidenceError, "full lowercase"):
                evidence.check_checkout(Path("."), SHA[:7])

    def test_reads_only_fixed_source_roles(self):
        with mock.patch.object(evidence, "git", return_value=b"public fixture") as git:
            records, raw = evidence.source_inputs(Path("."), SHA)
            self.assertEqual(list(raw), [name for _, name in evidence.SOURCE_INPUTS])
            self.assertEqual([call.args[-1] for call in git.call_args_list],
                             [f"{SHA}:{name}" for name in raw])
            self.assertEqual({row["sha256"] for row in records},
                             {hashlib.sha256(b"public fixture").hexdigest()})

    def test_package_hash_binds_exact_bytes_not_normalized_archive(self):
        one = zipped(("name", b"audio"))
        two = zipped(("name", b"audio + one-byte change"))
        self.assertEqual(evidence.artifact_bytes(one)["sha256"], hashlib.sha256(one.getvalue()).hexdigest())
        self.assertNotEqual(evidence.artifact_bytes(one), evidence.artifact_bytes(two))

    def test_archive_rejects_duplicate_and_traversal_entries(self):
        for members in ((("a", b"1"), ("a", b"2")), (("../a", b"1"),), (("EarHaven.app\\a", b"1"),)):
            with self.subTest(members=members), zipfile.ZipFile(zipped(*members)) as package:
                with self.assertRaisesRegex(evidence.EvidenceError, "unsafe, ambiguous"):
                    evidence.checked_zip(package)

    def test_simulator_reads_binary_plists_and_refuses_device_app(self):
        for platform in ("iPhoneSimulator", "iPhoneOS"):
            info = {**INFO, "CFBundleSupportedPlatforms": [platform]}
            with self.subTest(platform=platform), zipfile.ZipFile(zipped(
                (evidence.IOS_INFO_MEMBER, plistlib.dumps(info, fmt=plistlib.FMT_BINARY)),
                (evidence.IOS_PRIVACY_MEMBER, PRIVACY),
                ("EarHaven.app/other-resource", b"not read"),
            )) as archive:
                entries = evidence.checked_zip(archive)
                if platform == "iPhoneOS":
                    with self.assertRaisesRegex(evidence.EvidenceError, "simulator platform"):
                        evidence.ios_simulator_metadata(archive, entries, PRIVACY)
                else:
                    with mock.patch.object(archive, "open", wraps=archive.open) as reads:
                        actual, meta = evidence.ios_simulator_metadata(archive, entries, PRIVACY)
                        self.assertEqual(actual, {"application_id": PACKAGE, "version": "0.1.0", "build": "1"})
                        self.assertEqual(set(meta), {evidence.IOS_INFO_MEMBER, evidence.IOS_PRIVACY_MEMBER})
                        self.assertEqual([c.args[0].filename for c in reads.call_args_list],
                                         [evidence.IOS_INFO_MEMBER, evidence.IOS_PRIVACY_MEMBER])
                    with self.assertRaisesRegex(evidence.EvidenceError, "matching bundled"):
                        evidence.ios_simulator_metadata(archive, entries, plistlib.dumps({"NSPrivacyTracking": True}))

    def test_apk_parser_uses_packaged_debug_manifest_and_offline_guard(self):
        self.assertEqual(evidence.inspect_apk_manifest(MANIFEST)["build"], "1")
        with self.assertRaisesRegex(evidence.EvidenceError, "debuggable APK"):
            evidence.inspect_apk_manifest(MANIFEST.replace(b'debuggable="true"', b'debuggable="false"'))
        with self.assertRaisesRegex(evidence.EvidenceError, "offline permission"):
            evidence.inspect_apk_manifest(MANIFEST.replace(
                b"<application", b'<uses-permission android:name="android.permission.INTERNET"/><application'))

    def test_reads_existing_simulator_zip_end_to_end_without_extraction(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / "sample.zip"
            members = (
                (evidence.IOS_INFO_MEMBER, plistlib.dumps(INFO)),
                (evidence.IOS_PRIVACY_MEMBER, PRIVACY),
                ("EarHaven.app/EarHaven", b"synthetic, not a Mach-O file"),
            )
            packed = zipped(*members).getvalue()
            path.write_bytes(packed)
            version, digest, _ = evidence.artifact_evidence("ios-simulator", path, {evidence.IOS_PRIVACY: PRIVACY})
            self.assertEqual(version["version"], "0.1.0")
            self.assertEqual(digest, {"size": len(packed), "sha256": hashlib.sha256(packed).hexdigest()})
            self.assertEqual([file.name for file in path.parent.iterdir()], ["sample.zip"])
            self.assertEqual(path.read_bytes(), packed)
            path.write_bytes(zipped(*members, ("separate-root-file", b"synthetic")).getvalue())
            with self.assertRaisesRegex(evidence.EvidenceError, "single|only"):
                evidence.artifact_evidence("ios-simulator", path, {evidence.IOS_PRIVACY: PRIVACY})

    def test_debug_apk_passes_path_to_local_decoder_without_recording_it(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / "synthetic.apk"
            path.write_bytes(zipped(("AndroidManifest.xml", b"placeholder"), ("classes.dex", b"placeholder")).getvalue())
            with mock.patch.object(evidence.shutil, "which", return_value="sdk-apkanalyzer"), \
                 mock.patch.object(evidence, "command", return_value=MANIFEST) as decode:
                actual, digest, meta = evidence.artifact_evidence("android-debug", path, {})
                decode.assert_called_once_with(["sdk-apkanalyzer", "manifest", "print", str(path.resolve())])
            self.assertEqual(actual["build"], "1")
            self.assertEqual(digest["sha256"], hashlib.sha256(path.read_bytes()).hexdigest())
            self.assertEqual(meta["decoded_APK_manifest_XML"], hashlib.sha256(MANIFEST).hexdigest())

    def test_cli_blocks_mismatched_versions_and_never_claims_release_readiness(self):
        expected = {"application_id": PACKAGE, "version": "0.1.0", "build": "1"}
        correct = (expected, {"sha256": "0" * 64, "size": 5}, {})
        mismatch = ({**expected, "build": "2"}, correct[1], correct[2])
        with mock.patch.object(sys, "argv", ["tool", "--built-from", SHA, "android-debug", "/private/input.apk"]), \
             mock.patch.object(evidence, "check_checkout"), \
             mock.patch.object(evidence, "source_inputs", return_value=([], {})), \
             mock.patch.object(evidence, "declared_version", return_value=expected), \
             mock.patch.object(evidence, "artifact_evidence", side_effect=[mismatch, correct]):
            output, errors = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(output), contextlib.redirect_stderr(errors):
                with self.assertRaises(SystemExit):
                    evidence.main()
                self.assertEqual(output.getvalue(), "")
                self.assertNotIn("/private/input.apk", errors.getvalue())
                evidence.main()
            report = json.loads(output.getvalue())
            self.assertEqual(report["decision"], "NO-GO")
            self.assertEqual(report["evidence_files_allowed"], ["release-evidence.json"])
            self.assertEqual(report["verification_limits"]["source_to_artifact_binding"], "unverified")
            self.assertEqual(report["verification_limits"]["resolved_release_dependencies"], "not_inspected")
            self.assertNotIn("/private/input.apk", output.getvalue())
