"""Synthetic source changes; no runner, release, signing or Git writes."""
import contextlib
import io
import json
from pathlib import Path
import sys
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
import review_candidate_delta as delta


SHA = "a1" * 20
META = {"application_id": "com.earhaven.rebuild", "version": "0.1.0", "build": "1"}
VERSIONED = {k: META for k in ("android_default", "ios_debug", "ios_release")}


def encoded(*pairs):
    return b"".join(state.encode() + b"\0" + path.encode() + b"\0" for state, path in pairs)


def versions(debug="1", release="1"):
    android = b'''
        applicationId = "com.earhaven.rebuild"
        versionName = "0.1.0"
        versionCode = 1
    '''
    ios = ""
    for config, build in (("Debug", debug), ("Release", release)):
        ios += f'''
            buildSettings = {{
                PRODUCT_BUNDLE_IDENTIFIER = com.earhaven.rebuild;
                CURRENT_PROJECT_VERSION = {build};
                MARKETING_VERSION = 0.1.0;
            }};
            name = {config};
        '''
    with mock.patch.object(delta, "git", side_effect=[android, ios.encode()]):
        return delta.source_versions(Path("."), SHA)


class CandidateDeltaTest(unittest.TestCase):
    def test_ordinary_source_work_does_not_release(self):
        changes = delta.changes_from_git(encoded(("M", "rebuild/ios/EarHaven/ListeningRoom.swift")))
        report = delta.ledger(SHA, versions(), changes)
        self.assertEqual(report["source_gate"], "source_preflight_pass")
        self.assertEqual(report["release_decision"], "NO-GO")
        self.assertEqual(report["baseline_git_sha"], delta.REVIEWED_BASE)
        self.assertIn("signing", report["not_authorized"])

    def test_new_workflows_and_local_action_or_helper_changes_hold(self):
        changes = delta.changes_from_git(encoded(
            ("A", ".github/workflows/new.yml"),
            ("D", ".github/actions/prepare/action.yaml"),
            ("M", ".github/scripts/review/anything.py"),
            ("M", "rebuild/ci/check_background.py"),
        ))
        report = delta.ledger(SHA, versions(), changes)
        self.assertEqual(report["source_gate"], "hold")
        self.assertEqual(report["changes_by_area"], {"workflow_review": 3, "workflow_input_review": 1})

    def test_non_main_manifest_entitlement_and_privacy_changes_hold(self):
        changes = delta.changes_from_git(encoded(
            ("A", "rebuild/android/app/src/release/AndroidManifest.xml"),
            ("M", "rebuild/android/app/src/main/res/xml/network_security_config.xml"),
            ("M", "rebuild/ios/EarHaven/Permission-Info.plist"),
            ("D", "rebuild/ios/EarHaven/EarHaven.entitlements"),
            ("T", "rebuild/ios/EarHaven/PrivacyInfo.xcprivacy"),
        ))
        report = delta.ledger(SHA, versions(), changes)
        self.assertEqual(report["source_gate"], "hold")
        self.assertEqual(report["changes_by_area"], {"permission_review": 5})
        self.assertIn("merged_package_permissions", report["not_checked"])

    def test_iOS_release_and_debug_each_compared_to_android_default(self):
        self.assertEqual(versions(), VERSIONED)
        report = delta.ledger(SHA, versions(release="2"), [])
        self.assertFalse(report["source_version_parity"])
        self.assertEqual(report["source_gate"], "hold")
        mocked_android = b""
        single_config = b'''
            buildSettings = {
                PRODUCT_BUNDLE_IDENTIFIER = com.earhaven.rebuild;
                CURRENT_PROJECT_VERSION = 1;
                MARKETING_VERSION = 0.1.0;
            };
            name = Release;
        '''
        with mock.patch.object(delta, "git", side_effect=[mocked_android, single_config]):
            with self.assertRaisesRegex(delta.EvidenceError, "Debug and Release"):
                delta.source_versions(Path("."), SHA)

    def test_lock_and_signing_require_owner_without_exposing_key_name(self):
        changes = delta.changes_from_git(encoded(
            ("A", "rebuild/android/gradle.lockfile"), ("A", "rebuild/ios/private-signing.p12")
        ))
        report = delta.ledger(SHA, versions(), changes)
        self.assertEqual(report["source_gate"], "hold")
        self.assertNotIn("private-signing", json.dumps(report))
        self.assertEqual({item["area"] for item in report["review_required"]},
                         {"dependency_lock_requires_owner", "signing_requires_owner"})

    def test_not_a_git_rename_guess_or_malformed_delta(self):
        for raw in (b"R100\0before\0after\0", b"A\0lost-terminator", b"X\0unknown\0", b"A\0\0"):
            with self.subTest(raw=raw), self.assertRaises(delta.EvidenceError):
                delta.changes_from_git(raw)

    def test_local_main_ref_does_not_qualify(self):
        with mock.patch.object(delta, "check_checkout"), mock.patch.object(delta, "git", return_value=b"refs/heads/main"):
            with self.assertRaisesRegex(delta.EvidenceError, "exact local redesign branch"):
                delta.check_branch(Path("."), SHA)

    def test_cli_hold_is_nonzero_and_outputs_a_no_go_ledger(self):
        argv = ["tool", "--head", SHA]
        raw = encoded(("A", ".github/workflows/new.yaml"))
        with mock.patch.object(sys, "argv", argv), mock.patch.object(delta, "check_branch") as verify, \
             mock.patch.object(delta, "git", side_effect=[b"", raw]) as git, \
             mock.patch.object(delta, "source_versions", return_value=VERSIONED), \
             contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(delta.main(), 3)
            self.assertEqual(verify.call_count, 2)
            self.assertEqual(git.call_args_list[0].args[1:], ("merge-base", "--is-ancestor", delta.REVIEWED_BASE, SHA))
        self.assertEqual(json.loads(output.getvalue())["release_decision"], "NO-GO")
