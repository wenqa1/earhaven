"""Synthetic offline contract tests; test trust decisions are not signatures."""

import copy
import hashlib
import importlib.util
import json
from pathlib import Path
import sys
import unittest

from offline_marketplace import (
    CATALOG_LIMIT, DOMAIN, ENVELOPE_LIMIT, Host, Marketplace, PACKAGE_LIMIT, Rejected,
    bundled_validators,
)

PLUGIN_ROOT = Path(__file__).resolve().parents[1]


def host_module(folder, module):
    # These are fixed host sources in this repository, never extension downloaded code.
    source = PLUGIN_ROOT / folder / (module + ".py")
    qualified = "_earhaven_host_" + module
    spec = importlib.util.spec_from_file_location(qualified, source)
    result = importlib.util.module_from_spec(spec)
    sys.modules[qualified] = result
    spec.loader.exec_module(result)
    return result


THEME = (PLUGIN_ROOT / "theme/moonlit-cove.json").read_bytes()
LAYOUT = (PLUGIN_ROOT / "player-layout/immersive.json").read_bytes()
CODECS = bundled_validators(
    host_module("theme", "validate_theme").validate,
    host_module("player-layout", "validate_player_layout").validate,
)
THEME_ID = json.loads(THEME)["id"]
LAYOUT_ID = json.loads(LAYOUT)["id"]
RELEASED = "2026-12-15T06:00:00Z"
LABELS = {
    "zh-Hans": "月光湾",
    "zh-Hant": "月光灣",
    "en-GB": "Colour palette",
    "en-US": "Color palette",
    "ja": "月明かり",
    "ko": "달빛",
}
ENVELOPE = b"TEST ONLY - not a detached signature"


def wire(obj):
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode()


def changed(raw, **fields):
    obj = json.loads(raw)
    obj.update(fields)
    return wire(obj)


def fixture_target(raw, *, version="1.0.0", resource=None, kind=None):
    src = json.loads(raw)
    kind = kind or ("theme" if src["kind"] == "theme" else "player_layout")
    hooks = {
        "theme": ("theme.v1", "theme.apply"),
        "player_layout": ("player-layout.v1", "layout.player"),
    }
    fmt, capability = hooks[kind]
    ident = src["id"]
    return {
        "id": ident,
        "publisher": ident.rsplit(".", 1)[0],
        "version": version,
        "kind": kind,
        "payloadFormat": fmt,
        "payloadRevision": src.get("revision"),
        "requires": [capability],
        "length": len(raw),
        "sha256": hashlib.sha256(raw).hexdigest(),
        "resourceId": resource or ("test-" + ("theme" if kind == "theme" else "layout")),
        "hostContract": {"min": 1, "maxExclusive": 2},
        "availability": {"android": {"minBuild": 2, "minApi": 29}, "ios": {"minBuild": 2, "minOS": "16.2"}},
        "localizations": {key: {"name": name, "summary": name} for key, name in LABELS.items()},
        "review": {"reviewId": "test-review", "reviewedAt": RELEASED, "licenseId": "GPL-3.0-only"},
    }


def catalog(seq, *targets, withdrawals=()):
    return wire({
        "schema": 1,
        "sequence": seq,
        "releasedAt": RELEASED,
        "targets": targets,
        "withdrawals": withdrawals,
    })


def tombstone(target, *, whole_publisher=False):
    return {
        "publisher": target["publisher"],
        "id": None if whole_publisher else target["id"],
        "version": None if whole_publisher else target["version"],
        "sha256": None if whole_publisher else target["sha256"],
    }


class FixtureTrust:
    def __init__(self):
        self._allowed = set()
        self.calls = []

    def allow_fixture(self, raw):
        self._allowed.add(DOMAIN + raw)
        return raw

    def __call__(self, message, envelope):
        self.calls.append((message, envelope))
        return envelope == ENVELOPE and message in self._allowed


class TestOfflineMarketplace(unittest.TestCase):
    def setUp(self):
        self.trust = FixtureTrust()
        self.host = Host("android", 1, 2, 35)
        self.store = Marketplace(self.host, verifier=self.trust, validators=CODECS)
        self.theme = fixture_target(THEME)
        self.layout = fixture_target(LAYOUT)

    def admit(self, raw):
        return self.store.set_catalog(self.trust.allow_fixture(raw), ENVELOPE)

    def admit_initial(self):
        return self.admit(catalog(1, self.theme, self.layout))

    def assert_unchanged(self, reason, operation, *args):
        before = self.store.snapshot
        with self.assertRaisesRegex(Rejected, "^" + reason + "$"):
            operation(*args)
        self.assertIs(self.store.snapshot, before)

    def test_default_untrusted_even_if_the_catalog_and_packages_are_well_formed(self):
        raw = self.trust.allow_fixture(catalog(1, self.theme))
        empty = Marketplace(self.host, validators=CODECS)
        with self.assertRaisesRegex(Rejected, "^trust_not_configured$"):
            empty.set_catalog(raw, ENVELOPE)
        self.assertEqual(empty.entries(), ())
        self.assert_unchanged("not_in_verified_catalog", self.store.install, THEME_ID, THEME)

    def test_external_verifier_must_authorize_the_exact_domain_prefixed_bytes(self):
        raw = self.trust.allow_fixture(catalog(1, self.theme))
        self.assert_unchanged("catalog_untrusted", self.store.set_catalog, raw + b"\n", ENVELOPE)
        self.assert_unchanged("catalog_untrusted", self.store.set_catalog, raw, b"wrong")
        self.store.set_catalog(raw, ENVELOPE)
        self.assertEqual(self.trust.calls[-1], (DOMAIN + raw, ENVELOPE))

    def test_verifier_errors_and_truthy_instead_of_true_fail_closed(self):
        raw = catalog(1, self.theme)
        for verifier, reason in ((lambda *_: "yes", "catalog_untrusted"), (lambda *_: 1 / 0, "trust_unavailable")):
            with self.subTest(reason=reason):
                store = Marketplace(self.host, verifier=verifier, validators=CODECS)
                with self.assertRaisesRegex(Rejected, "^" + reason + "$"):
                    store.set_catalog(raw, ENVELOPE)
                self.assertEqual(store.snapshot.sequence, 0)

    def test_verify_capped_before_call(self):
        self.assert_unchanged("size_or_type", self.store.set_catalog, b"x" * (CATALOG_LIMIT + 1), ENVELOPE)
        self.assert_unchanged("size_or_type", self.store.set_catalog, catalog(1), b"x" * (ENVELOPE_LIMIT + 1))
        self.assertEqual(self.trust.calls, [])

    def test_real_sibling_payloads_preview_install_apply_and_disable_independently(self):
        self.admit_initial()
        before = self.store.snapshot
        self.assertEqual(self.store.preview(LAYOUT_ID, LAYOUT).raw, LAYOUT)
        self.assertIs(self.store.snapshot, before)
        self.store.install(THEME_ID, THEME)
        self.store.install(LAYOUT_ID, LAYOUT)
        self.assertIsNone(self.store.active("theme"))
        self.assertIsNone(self.store.active("player_layout"))
        self.store.apply(THEME_ID)
        self.store.apply(LAYOUT_ID)
        self.assertEqual(self.store.active("theme").raw, THEME)
        self.assertEqual(self.store.active("player_layout").raw, LAYOUT)
        self.store.disable(LAYOUT_ID)
        self.assertIsNone(self.store.active("player_layout"))
        self.assertEqual(self.store.active("theme").raw, THEME)
        self.assertEqual({e.target.identifier: e.status for e in self.store.installed_entries()},
                         {THEME_ID: "active", LAYOUT_ID: "inactive"})
        self.store.uninstall(LAYOUT_ID)
        self.assertEqual(len(self.store.snapshot.installed), 1)

    def test_catalog_localization_is_independent_and_hant_required(self):
        self.admit_initial()
        target = self.store.entries()[0].target
        self.assertEqual(target.display("zh-Hant")[0], "月光灣")
        self.assertEqual(target.display("zh-Hans")[0], "月光湾")
        self.assertEqual(target.display("en-GB")[0], "Colour palette")
        self.assertEqual(target.display("en-US")[0], "Color palette")
        self.assertEqual(target.display("fr-FR"), target.display("en-US"))
        target_without_hant = copy.deepcopy(self.theme)
        del target_without_hant["localizations"]["zh-Hant"]
        self.assert_unchanged("unknown_or_missing_fields", self.admit, catalog(2, target_without_hant))

    def test_platform_app_build_and_host_contract_compatibility(self):
        raw = self.trust.allow_fixture(catalog(1, self.theme))
        cases = [
            (Host("android", 1, 1, 35), False),
            (Host("android", 2, 999, 35), False),
            (Host("ios", 1, 2, "16.1"), False),
            (Host("ios", 1, 2, "16.2"), True),
            (Host("ios", 1, 2, "16.2.1"), True),
        ]
        for host, supported in cases:
            with self.subTest(host=host):
                store = Marketplace(host, verifier=self.trust, validators=CODECS)
                store.set_catalog(raw, ENVELOPE)
                self.assertEqual(store.entries()[0].status, "available" if supported else "incompatible")
                if supported:
                    store.install(THEME_ID, THEME)
                else:
                    before = store.snapshot
                    with self.assertRaisesRegex(Rejected, "^package_incompatible$"):
                        store.install(THEME_ID, THEME)
                    self.assertIs(store.snapshot, before)

    def test_signed_unavailable_permission_or_read_capable_kind_still_rejected(self):
        self.admit_initial()
        for denied in ("files.readSelected", "network.resourceDownload", "transcode.selectedLocalAudio"):
            with self.subTest(denied=denied):
                too_much = dict(self.theme, requires=["theme.apply", denied])
                self.assert_unchanged("unsupported_capability_or_format", self.admit, catalog(2, too_much))
        self.assert_unchanged("unsupported_kind", self.admit, catalog(2, dict(self.theme, kind="script")))
        self.assert_unchanged("unsupported_capability_or_format", self.admit,
                              catalog(2, dict(self.theme, payloadFormat="executable")))

    def test_signed_closed_shape_caps_unsafe_labels_and_duplicate_keys(self):
        self.admit_initial()
        obj = copy.deepcopy(self.theme)
        obj["localizations"]["zh-Hant"]["name"] = "月光\u202e灣"
        self.assert_unchanged("unsafe_text", self.admit, catalog(2, obj))
        self.assert_unchanged("duplicate_catalog_target", self.admit, catalog(2, self.theme, self.theme))
        self.assert_unchanged("invalid_array", self.admit, catalog(2, *([self.theme] * 65)))
        self.assert_unchanged("invalid_identifier", self.admit, catalog(2, dict(self.theme, resourceId="file/name")))
        self.assert_unchanged("duplicate_key", self.admit, b'{"schema":1,"schema":1}')
        self.assert_unchanged("json_depth", self.admit, b"[" * 10 + b"0" + b"]" * 10)

    def test_bad_lengths_and_wrong_hash_leave_installed_package_and_selection(self):
        self.admit_initial()
        self.store.install(THEME_ID, THEME)
        self.store.apply(THEME_ID)
        self.assert_unchanged("package_digest_or_length", self.store.install, THEME_ID, THEME[:-1])
        self.assert_unchanged("package_digest_or_length", self.store.preview, THEME_ID, bytes([THEME[0] ^ 1]) + THEME[1:])
        self.assert_unchanged("size_or_type", self.store.update, THEME_ID, b"x" * (PACKAGE_LIMIT + 1))
        self.assertEqual(self.store.active("theme").raw, THEME)

    def test_no_codec_no_install_even_when_signed(self):
        store = Marketplace(self.host, verifier=self.trust)
        store.set_catalog(self.trust.allow_fixture(catalog(1, self.theme)), ENVELOPE)
        self.assertEqual(store.entries()[0].status, "validator_unavailable")
        with self.assertRaisesRegex(Rejected, "^payload_validator_unavailable$"):
            store.install(THEME_ID, THEME)
        self.assertEqual(store.snapshot.installed, ())

    def test_signed_unknown_package_data_is_rejected_by_shipped_codec(self):
        self.admit_initial()
        self.store.install(THEME_ID, THEME)
        self.store.apply(THEME_ID)
        raw = changed(THEME, style="unknown")
        self.admit(catalog(2, fixture_target(raw, version="1.1.0")))
        self.assert_unchanged("package_schema_rejected", self.store.update, THEME_ID, raw)
        self.assertEqual(self.store.active("theme").raw, THEME)

    def test_catalog_cannot_rebind_valid_payload_to_different_identity_or_revision(self):
        self.admit(catalog(1, dict(self.theme, id=THEME_ID + "-other")))
        self.assert_unchanged("package_identity_mismatch", self.store.install, THEME_ID + "-other", THEME)
        self.admit(catalog(2, dict(self.layout, payloadRevision=self.layout["payloadRevision"] + 1)))
        self.assert_unchanged("package_identity_mismatch", self.store.install, LAYOUT_ID, LAYOUT)

    def test_update_is_explicit_then_rollback_is_local_and_does_not_rewind_catalog(self):
        self.admit_initial()
        self.store.install(THEME_ID, THEME)
        self.store.apply(THEME_ID)
        second = changed(THEME, style="minimal")
        self.admit(catalog(2, fixture_target(second, version="1.2.0"), self.layout))
        self.assertEqual(self.store.entries()[0].status, "update_available")
        self.assertEqual(self.store.active("theme").raw, THEME)
        self.assert_unchanged("explicit_update_required", self.store.install, THEME_ID, second)
        self.store.update(THEME_ID, second)
        self.assertEqual(self.store.active("theme").raw, second)
        self.assertEqual(self.store.rollback(THEME_ID).current.raw, THEME)
        self.assertEqual(self.store.active("theme").raw, THEME)
        self.assertEqual(self.store.snapshot.sequence, 2)
        self.assert_unchanged("no_local_previous", self.store.rollback, THEME_ID)

    def test_failed_update_does_not_evict_healthy_rollback_slot(self):
        self.admit(catalog(1, self.theme))
        self.store.install(THEME_ID, THEME)
        second = changed(THEME, style="minimal")
        self.admit(catalog(2, fixture_target(second, version="1.1.0")))
        self.store.update(THEME_ID, second)
        third = changed(THEME, style="recordRoom")
        self.admit(catalog(3, fixture_target(third, version="1.2.0")))
        self.assert_unchanged("package_digest_or_length", self.store.update, THEME_ID, second)
        self.assertEqual(self.store.rollback(THEME_ID).current.raw, THEME)

    def test_catalog_and_target_rollbacks_and_rewrites_are_rejected(self):
        initial = catalog(1, self.theme)
        first = self.admit(initial)
        self.assertIs(self.admit(initial), first)
        new = changed(THEME, style="minimal")
        record = fixture_target(new, version="1.2.0")
        self.admit(catalog(2, record))
        self.assert_unchanged("catalog_rollback_or_rewrite", self.admit, initial)
        self.assert_unchanged("catalog_rollback_or_rewrite", self.admit, catalog(2, self.layout))
        self.assert_unchanged("target_version_replay", self.admit, catalog(3, self.theme))
        self.assert_unchanged("target_version_rewritten", self.admit,
                              catalog(3, fixture_target(THEME, version="1.2.0")))
        self.assert_unchanged("target_version_rewritten", self.admit,
                              catalog(3, dict(record, availability={"android": {"minBuild": 1, "minApi": 29}})))

    def test_keeping_layout_revision_when_bytes_change_is_rejected(self):
        self.admit(catalog(1, self.layout))
        reformatted_bytes = LAYOUT + b"\n"
        changed_target = fixture_target(reformatted_bytes, version="1.1.0")
        self.assert_unchanged("payload_revision_replay_or_rewrite", self.admit, catalog(2, changed_target))
        updated = changed(LAYOUT, revision=self.layout["payloadRevision"] + 1)
        self.admit(catalog(2, fixture_target(updated, version="1.1.0")))
        self.assertEqual(self.store.install(LAYOUT_ID, updated).current.raw, updated)

    def test_revocation_deactivates_only_matching_kind_without_auto_rollback(self):
        self.admit_initial()
        self.store.install(THEME_ID, THEME)
        self.store.install(LAYOUT_ID, LAYOUT)
        self.store.apply(THEME_ID)
        self.store.apply(LAYOUT_ID)
        self.admit(catalog(2, self.theme, self.layout, withdrawals=(tombstone(self.theme),)))
        self.assertIsNone(self.store.active("theme"))
        self.assertEqual(self.store.active("player_layout").raw, LAYOUT)
        self.assertEqual(self.store.entries()[0].status, "withdrawn")
        self.assert_unchanged("package_withdrawn", self.store.apply, THEME_ID)
        self.admit(catalog(3, self.theme, self.layout))
        self.assertEqual(self.store.installed_entries()[0].status, "withdrawn")
        self.assert_unchanged("package_withdrawn", self.store.install, THEME_ID, THEME)

    def test_revoked_old_slot_cannot_roll_back_even_after_later_snapshot_omits_tombstone(self):
        self.admit(catalog(1, self.theme))
        self.store.install(THEME_ID, THEME)
        second = changed(THEME, style="minimal")
        current = fixture_target(second, version="1.2.0")
        self.admit(catalog(2, current))
        self.store.update(THEME_ID, second)
        self.store.apply(THEME_ID)
        self.admit(catalog(3, current, withdrawals=(tombstone(self.theme),)))
        self.admit(catalog(4, current))
        self.assert_unchanged("package_withdrawn", self.store.rollback, THEME_ID)
        self.assertEqual(self.store.active("theme").raw, second)

    def test_revoked_current_allows_explicit_previous_but_requires_reapply(self):
        self.admit(catalog(1, self.theme))
        self.store.install(THEME_ID, THEME)
        self.store.apply(THEME_ID)
        second = changed(THEME, style="minimal")
        current = fixture_target(second, version="1.2.0")
        self.admit(catalog(2, current))
        self.store.update(THEME_ID, second)
        self.admit(catalog(3, current, withdrawals=(tombstone(current),)))
        self.assertIsNone(self.store.active("theme"))
        self.assertEqual(self.store.rollback(THEME_ID).current.raw, THEME)
        self.assertIsNone(self.store.active("theme"))
        self.store.apply(THEME_ID)
        self.assertEqual(self.store.active("theme").raw, THEME)

    def test_publisher_tombstone_blocks_new_versions_and_uses_default(self):
        self.admit(catalog(1, self.theme))
        self.store.install(THEME_ID, THEME)
        self.store.apply(THEME_ID)
        second = changed(THEME, style="minimal")
        newer = fixture_target(second, version="1.2.0")
        self.admit(catalog(2, newer, withdrawals=(tombstone(self.theme, whole_publisher=True),)))
        self.assertIsNone(self.store.active("theme"))
        self.assert_unchanged("package_withdrawn", self.store.update, THEME_ID, second)

    def test_bound_installed_objects_without_changing_state_on_rejection(self):
        payloads = []
        for index in range(17):
            raw = changed(THEME, id=f"theme.example.test-{index}")
            payloads.append((raw, fixture_target(raw, resource=f"fixture-{index}")))
        self.admit(catalog(1, *(record for _, record in payloads)))
        for raw, record in payloads[:16]:
            self.store.install(record["id"], raw)
        raw, record = payloads[-1]
        self.assert_unchanged("installed_limit", self.store.install, record["id"], raw)
        self.assertEqual(len(self.store.snapshot.installed), 16)


if __name__ == "__main__":
    unittest.main()
