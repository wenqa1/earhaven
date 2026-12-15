"""Offline EarHaven marketplace reference. No signing, I/O, package execution or UI."""

from __future__ import annotations

from dataclasses import dataclass, replace
from datetime import datetime
import hashlib
import hmac
import json
import re
from typing import Callable, Optional
import unicodedata


DOMAIN = b"EARHAVEN-CATALOG-V1\n"
CATALOG_LIMIT = 512 * 1024
ENVELOPE_LIMIT = 16 * 1024
PACKAGE_LIMIT = 4096  # Both currently supported sibling formats are tighter than the RFC.
MAX_TARGETS = 64
MAX_HISTORY = 256
MAX_INSTALLED = 16
LOCALES = frozenset(("zh-Hans", "zh-Hant", "en-GB", "en-US", "ja", "ko"))
FORMATS = {
    "theme": ("theme.v1", "theme.apply"),
    "player_layout": ("player-layout.v1", "layout.player"),
}
NAMESPACE = r"[a-z][a-z0-9-]{0,30}(?:\.[a-z][a-z0-9-]{0,30})+"
SHA = r"[0-9a-f]{64}"
VERSION = r"(?:0|[1-9][0-9]{0,3})(?:\.(?:0|[1-9][0-9]{0,3})){2}"
OS_VERSION = r"(?:0|[1-9][0-9]{0,3})(?:\.(?:0|[1-9][0-9]{0,3})){1,2}"
MAX_INT = (1 << 31) - 1


class Rejected(ValueError):
    """A stable reason from host code, not text supplied by a package."""


def _reject(reason):
    raise Rejected(reason)


def _bounded(raw, limit):
    if type(raw) is not bytes or not 0 < len(raw) <= limit:
        _reject("size_or_type")


def _fixed(value, expression, limit=96):
    if type(value) is not str or len(value) > limit or not re.fullmatch(expression, value):
        _reject("invalid_identifier")
    return value


def _namespace(value):
    return _fixed(value, NAMESPACE)


def _owned(value, publisher):
    ident = _namespace(value)
    if ident.rsplit(".", 1)[0] != publisher:
        _reject("publisher_namespace")
    return ident


def _integer(value, low, high):
    if type(value) is not int or not low <= value <= high:
        _reject("invalid_integer")
    return value


def _version(raw):
    return tuple(map(int, _fixed(raw, VERSION, 14).split(".")))


def _ios_version(raw):
    values = tuple(map(int, _fixed(raw, OS_VERSION, 14).split(".")))
    return values if len(values) == 3 else (*values, 0)


def _timestamp(raw):
    _fixed(raw, r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z", 20)
    try:
        datetime.strptime(raw, "%Y-%m-%dT%H:%M:%SZ")
    except ValueError:
        _reject("invalid_timestamp")
    return raw


def _text(value, max_chars):
    if (
        type(value) is not str or not 0 < len(value) <= max_chars or value.strip() != value
        or any(unicodedata.category(char).startswith("C") or char in "<>" for char in value)
    ):
        _reject("unsafe_text")
    return value


def _fields(obj, *names):
    if type(obj) is not dict or obj.keys() != set(names):
        _reject("unknown_or_missing_fields")


def _array(obj, limit):
    if type(obj) is not list or len(obj) > limit:
        _reject("invalid_array")
    return obj


def _unique(pairs):
    result = dict(pairs)
    if len(pairs) != len(result):
        _reject("duplicate_key")
    return result


def _json_integer(value):
    return int(_fixed(value, r"0|[1-9][0-9]{0,9}", 10))


def _unsupported_number(_):
    _reject("unsupported_number")


def _decode(raw, limit):
    _bounded(raw, limit)
    try:
        obj = json.loads(
            raw.decode("utf-8"), object_pairs_hook=_unique, parse_int=_json_integer,
            parse_float=_unsupported_number, parse_constant=_unsupported_number,
        )
    except (UnicodeError, json.JSONDecodeError, RecursionError):
        raise Rejected("invalid_json") from None
    pending = [(obj, 0)]
    while pending:
        item, depth = pending.pop()
        if type(item) in (dict, list):
            if depth >= 8:
                _reject("json_depth")
            children = item.values() if type(item) is dict else item
            pending.extend((child, depth + 1) for child in children)
    return obj


@dataclass(frozen=True)
class Host:
    platform: str
    contract: int
    build: int
    system: object

    def __post_init__(self):
        if self.platform not in ("android", "ios"):
            _reject("unsupported_platform")
        _integer(self.contract, 1, MAX_INT)
        _integer(self.build, 1, MAX_INT)
        if self.platform == "android":
            _integer(self.system, 29, 999)
        else:
            _ios_version(self.system)


@dataclass(frozen=True)
class Target:
    identifier: str
    publisher: str
    version: tuple[int, int, int]
    kind: str
    payload_format: str
    payload_revision: Optional[int]
    capability: str
    size: int
    sha256: str
    resource_id: str
    contract: tuple[int, int]
    android: Optional[tuple[int, int]]
    ios: Optional[tuple[int, tuple[int, int, int]]]
    localizations: tuple[tuple[str, str, str], ...]
    review: tuple[str, str, str]

    def compatible(self, host: Host) -> bool:
        if not self.contract[0] <= host.contract < self.contract[1]:
            return False
        if host.platform == "android":
            return self.android is not None and host.build >= self.android[0] and host.system >= self.android[1]
        return self.ios is not None and host.build >= self.ios[0] and _ios_version(host.system) >= self.ios[1]

    def display(self, locale: str) -> tuple[str, str]:
        choices = {key: (name, summary) for key, name, summary in self.localizations}
        return choices.get(locale, choices["en-US"])


@dataclass(frozen=True)
class Withdrawal:
    publisher: str
    identifier: Optional[str]
    version: Optional[tuple[int, int, int]]
    sha256: Optional[str]

    def matches(self, target: Target) -> bool:
        return (
            target.publisher == self.publisher
            and (self.identifier is None or self.identifier == target.identifier)
            and (self.version is None or self.version == target.version)
            and (self.sha256 is None or self.sha256 == target.sha256)
        )


def _target(record, released_at):
    _fields(
        record, "id", "publisher", "version", "kind", "payloadFormat", "payloadRevision",
        "requires", "length", "sha256", "resourceId", "hostContract", "availability",
        "localizations", "review",
    )
    publisher = _namespace(record["publisher"])
    ident = _owned(record["id"], publisher)
    kind = record["kind"]
    if type(kind) is not str or kind not in FORMATS:
        _reject("unsupported_kind")
    fmt, capability = FORMATS[kind]
    if record["payloadFormat"] != fmt or record["requires"] != [capability]:
        _reject("unsupported_capability_or_format")
    prefix = "theme" if kind == "theme" else "playerlayout"
    address = re.fullmatch(prefix + r"\.([a-z][a-z0-9]{0,23})\.[a-z][a-z0-9-]{0,31}", ident)
    if not address or address[1] in ("builtin", "earhaven", "system"):
        _reject("kind_namespace")
    revision = record["payloadRevision"]
    if kind == "player_layout":
        _integer(revision, 1, MAX_INT)
    elif revision is not None:
        _reject("unexpected_payload_revision")

    contract = record["hostContract"]
    _fields(contract, "min", "maxExclusive")
    lower = _integer(contract["min"], 1, MAX_INT)
    upper = _integer(contract["maxExclusive"], lower + 1, MAX_INT)
    availability = record["availability"]
    if type(availability) is not dict or not availability or availability.keys() - {"android", "ios"}:
        _reject("unsupported_platform")
    android = ios = None
    if "android" in availability:
        spec = availability["android"]
        _fields(spec, "minBuild", "minApi")
        android = (_integer(spec["minBuild"], 1, MAX_INT), _integer(spec["minApi"], 29, 999))
    if "ios" in availability:
        spec = availability["ios"]
        _fields(spec, "minBuild", "minOS")
        ios = (_integer(spec["minBuild"], 1, MAX_INT), _ios_version(spec["minOS"]))
        if ios[1] < (16, 2, 0):
            _reject("unsupported_platform_floor")
    localizations = record["localizations"]
    _fields(localizations, *LOCALES)
    names = []
    for locale, info in sorted(localizations.items()):
        _fields(info, "name", "summary")
        names.append((locale, _text(info["name"], 48), _text(info["summary"], 180)))
    review = record["review"]
    _fields(review, "reviewId", "reviewedAt", "licenseId")
    reviewed_at = _timestamp(review["reviewedAt"])
    if reviewed_at > released_at:
        _reject("review_after_release")
    review_id = _fixed(review["reviewId"], r"[A-Za-z0-9][A-Za-z0-9-]{0,63}", 64)
    license_id = _fixed(review["licenseId"], r"[A-Za-z0-9][A-Za-z0-9.+-]{0,63}", 64)
    return Target(
        ident, publisher, _version(record["version"]), kind, fmt, revision, capability,
        _integer(record["length"], 1, PACKAGE_LIMIT), _fixed(record["sha256"], SHA, 64),
        _fixed(record["resourceId"], r"[a-z][a-z0-9-]{0,63}", 64), (lower, upper),
        android, ios, tuple(names), (review_id, reviewed_at, license_id),
    )


def _withdrawal(obj):
    _fields(obj, "publisher", "id", "version", "sha256")
    publisher = _namespace(obj["publisher"])
    ident = None if obj["id"] is None else _owned(obj["id"], publisher)
    version = None if obj["version"] is None else _version(obj["version"])
    sha = None if obj["sha256"] is None else _fixed(obj["sha256"], SHA, 64)
    if ident is None and (version is not None or sha is not None):
        _reject("ambiguous_withdrawal")
    return Withdrawal(publisher, ident, version, sha)


def _load_catalog(raw):
    root = _decode(raw, CATALOG_LIMIT)
    _fields(root, "schema", "sequence", "releasedAt", "targets", "withdrawals")
    _integer(root["schema"], 1, 1)
    seq = _integer(root["sequence"], 1, MAX_INT)
    released_at = _timestamp(root["releasedAt"])
    targets = tuple(_target(t, released_at) for t in _array(root["targets"], MAX_TARGETS))
    withdrawals = tuple(_withdrawal(w) for w in _array(root["withdrawals"], MAX_TARGETS))
    if len({t.identifier for t in targets}) != len(targets) or len({t.resource_id for t in targets}) != len(targets):
        _reject("duplicate_catalog_target")
    if len(set(withdrawals)) != len(withdrawals):
        _reject("duplicate_withdrawal")
    return seq, targets, withdrawals


@dataclass(frozen=True)
class PayloadIdentity:
    identifier: str
    kind: str
    revision: Optional[int]


def bundled_validators(theme_validator, layout_validator):
    """Explicit adapter for sibling, host-shipped validators. Never imports package data."""
    def theme(raw: bytes, _sha: str) -> PayloadIdentity:
        item = theme_validator(raw)
        return PayloadIdentity(item["id"], item["kind"], None)

    def layout(raw: bytes, sha: str) -> PayloadIdentity:
        item = layout_validator(raw, expected_sha256=sha)
        return PayloadIdentity(item.identifier, "player_layout", item.revision)

    return {"theme.v1": theme, "player-layout.v1": layout}


@dataclass(frozen=True)
class Package:
    target: Target
    raw: bytes


@dataclass(frozen=True)
class Installed:
    current: Package
    previous: Optional[Package] = None


@dataclass(frozen=True)
class Snapshot:
    sequence: int = 0
    catalog_sha256: str = ""
    targets: tuple[Target, ...] = ()
    withdrawals: tuple[Withdrawal, ...] = ()
    observed: tuple[Target, ...] = ()
    installed: tuple[Installed, ...] = ()
    active: tuple[tuple[str, str], ...] = ()


@dataclass(frozen=True)
class Entry:
    target: Target
    status: str


def _withdrawn(target, snapshot):
    return any(w.matches(target) for w in snapshot.withdrawals)


def _closed_version_fields(item):
    return (
        item.sha256, item.size, item.payload_format, item.payload_revision,
        item.capability, item.contract, item.android, item.ios,
    )


class Marketplace:
    """Single caller, in-memory reference; trusted host supplies detached verification and codecs.

    The trust callback verifies the exact domain-prefixed bytes against a host-pinned
    production policy. This interface does not implement a policy or accept a
    signature, digest or boolean constant from catalog data as a trust decision.
    """

    def __init__(
        self,
        host: Host,
        *,
        verifier: Optional[Callable[[bytes, bytes], bool]] = None,
        validators=None,
    ):
        if type(host) is not Host:
            _reject("invalid_host")
        self._host = host
        self._verifier = verifier
        self._validators = dict(validators or {})
        self._state = Snapshot()

    @property
    def snapshot(self) -> Snapshot:
        return self._state

    def set_catalog(self, raw: bytes, envelope: bytes) -> Snapshot:
        _bounded(raw, CATALOG_LIMIT)
        _bounded(envelope, ENVELOPE_LIMIT)
        if self._verifier is None:
            _reject("trust_not_configured")
        base = self._state
        try:
            trusted = self._verifier(DOMAIN + raw, envelope)
        except Exception:
            raise Rejected("trust_unavailable") from None
        if trusted is not True:
            _reject("catalog_untrusted")
        seq, targets, withdrawals = _load_catalog(raw)
        digest = hashlib.sha256(raw).hexdigest()
        if seq < base.sequence or (seq == base.sequence and digest != base.catalog_sha256):
            _reject("catalog_rollback_or_rewrite")
        if seq == base.sequence:
            return base

        observed = {t.identifier: t for t in base.observed}
        for t in targets:
            old = observed.get(t.identifier)
            if old is not None:
                if old.publisher != t.publisher or old.kind != t.kind:
                    _reject("catalog_identity_changed")
                if t.version < old.version:
                    _reject("target_version_replay")
                if t.version == old.version and _closed_version_fields(t) != _closed_version_fields(old):
                    _reject("target_version_rewritten")
                if t.payload_revision is not None and (
                    t.payload_revision < old.payload_revision
                    or (t.sha256 != old.sha256 and t.payload_revision == old.payload_revision)
                ):
                    _reject("payload_revision_replay_or_rewrite")
            observed[t.identifier] = t
        tombstones = tuple(dict.fromkeys((*base.withdrawals, *withdrawals)))
        if len(tombstones) > MAX_HISTORY or len(observed) > MAX_HISTORY:
            _reject("catalog_history_limit")
        proposed = replace(
            base, sequence=seq, catalog_sha256=digest, targets=targets,
            withdrawals=tombstones, observed=tuple(observed.values()),
        )
        packages = self._installed(proposed)
        active = tuple(
            (kind, ident) for kind, ident in base.active
            if self._usable(packages[ident].current.target, proposed)
        )
        return self._publish(base, replace(proposed, active=active))

    def entries(self) -> tuple[Entry, ...]:
        snapshot = self._state
        installed = self._installed(snapshot)
        rows = []
        for target in snapshot.targets:
            existing = installed.get(target.identifier)
            if _withdrawn(target, snapshot):
                status = "withdrawn"
            elif not target.compatible(self._host):
                status = "incompatible"
            elif target.payload_format not in self._validators:
                status = "validator_unavailable"
            elif existing is None:
                status = "available"
            elif target.version > existing.current.target.version:
                status = "update_available"
            else:
                status = "installed"
            rows.append(Entry(target, status))
        return tuple(rows)

    def installed_entries(self) -> tuple[Entry, ...]:
        snapshot = self._state
        active = dict(snapshot.active)
        rows = []
        for item in snapshot.installed:
            target = item.current.target
            if _withdrawn(target, snapshot):
                status = "withdrawn"
            elif not target.compatible(self._host):
                status = "incompatible"
            else:
                status = "active" if active.get(target.kind) == target.identifier else "inactive"
            rows.append(Entry(target, status))
        return tuple(rows)

    def preview(self, identifier: str, data: bytes) -> Package:
        """Verified read-only data for a host preview; no rendering or playback."""
        base = self._state
        candidate = Package(self._select(base, identifier), data)
        self._check_package(candidate, base)
        self._verify_payload(candidate)
        if self._state is not base:
            _reject("state_changed_during_operation")
        return candidate

    def install(self, identifier: str, data: bytes) -> Installed:
        return self._receive(identifier, data, updating=False)

    def update(self, identifier: str, data: bytes) -> Installed:
        return self._receive(identifier, data, updating=True)

    def apply(self, identifier: str) -> Package:
        base = self._state
        package = self._require_installed(base, identifier).current
        self._check_package(package, base)
        active = dict(base.active)
        active[package.target.kind] = identifier
        self._publish(base, replace(base, active=tuple(sorted(active.items()))))
        return package

    def disable(self, identifier: str) -> None:
        base = self._state
        self._require_installed(base, identifier)
        self._publish(base, replace(base, active=self._without_active(base, identifier)))

    def active(self, kind: str) -> Optional[Package]:
        """None means the built-in default; no resolve step can start playback."""
        if type(kind) is not str or kind not in FORMATS:
            _reject("unsupported_kind")
        snapshot = self._state
        ident = dict(snapshot.active).get(kind)
        if ident is None:
            return None
        package = self._require_installed(snapshot, ident).current
        try:
            self._check_package(package, snapshot)
        except Rejected:
            return None
        return package

    def rollback(self, identifier: str) -> Installed:
        base = self._state
        slot = self._require_installed(base, identifier)
        if slot.previous is None:
            _reject("no_local_previous")
        self._check_package(slot.previous, base)
        installed = Installed(slot.previous)
        self._store_package(base, identifier, installed)
        return installed

    def uninstall(self, identifier: str) -> None:
        base = self._state
        self._require_installed(base, identifier)
        entries = self._installed(base)
        del entries[identifier]
        self._publish(base, replace(
            base, installed=tuple(entries.values()), active=self._without_active(base, identifier),
        ))

    @staticmethod
    def _installed(snapshot):
        return {item.current.target.identifier: item for item in snapshot.installed}

    @staticmethod
    def _without_active(snapshot, identifier):
        return tuple((kind, item) for kind, item in snapshot.active if item != identifier)

    def _require_installed(self, snapshot, identifier):
        result = self._installed(snapshot).get(_namespace(identifier))
        if result is None:
            _reject("not_installed")
        return result

    def _usable(self, target, snapshot):
        return target.compatible(self._host) and not _withdrawn(target, snapshot)

    def _check_package(self, package, snapshot):
        target, data = package.target, package.raw
        if _withdrawn(target, snapshot):
            _reject("package_withdrawn")
        if not target.compatible(self._host):
            _reject("package_incompatible")
        _bounded(data, PACKAGE_LIMIT)
        if len(data) != target.size or not hmac.compare_digest(hashlib.sha256(data).hexdigest(), target.sha256):
            _reject("package_digest_or_length")

    def _receive(self, identifier, data, *, updating):
        base = self._state
        target = self._select(base, identifier)
        existing = self._installed(base).get(identifier)
        if updating and existing is None:
            _reject("not_installed")
        candidate = Package(target, data)
        self._check_package(candidate, base)
        if existing is not None:
            old = existing.current.target
            if target.version == old.version and target.sha256 == old.sha256:
                return existing
            if not updating:
                _reject("explicit_update_required")
            if target.version <= old.version:
                _reject("target_version_replay")
        elif len(base.installed) >= MAX_INSTALLED:
            _reject("installed_limit")

        self._verify_payload(candidate)
        previous = existing.current if existing and self._usable(existing.current.target, base) else None
        result = Installed(candidate, previous)
        self._store_package(base, identifier, result)
        return result

    @staticmethod
    def _select(snapshot, identifier):
        _namespace(identifier)
        target = next((t for t in snapshot.targets if t.identifier == identifier), None)
        if target is None:
            _reject("not_in_verified_catalog")
        return target

    def _verify_payload(self, package):
        target, data = package.target, package.raw
        # Make lexical resource limits independent of the sibling codec implementation.
        _decode(data, PACKAGE_LIMIT)
        validator = self._validators.get(target.payload_format)
        if validator is None:
            _reject("payload_validator_unavailable")
        try:
            identity = validator(data, target.sha256)
        except Exception:
            raise Rejected("package_schema_rejected") from None
        expected = PayloadIdentity(target.identifier, target.kind, target.payload_revision)
        if type(identity) is not PayloadIdentity or identity != expected:
            _reject("package_identity_mismatch")

    def _store_package(self, base, identifier, slot):
        installed = self._installed(base)
        installed[identifier] = slot
        self._publish(base, replace(base, installed=tuple(installed.values())))

    def _publish(self, base, proposed):
        if self._state is not base:
            _reject("state_changed_during_operation")
        self._state = proposed
        return proposed
