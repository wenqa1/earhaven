"""Validate declarative audio dynamics data and test bounded synthetic samples offline."""
import argparse
from dataclasses import dataclass
import hashlib
import hmac
import json
import math
import re
import sys

LIMIT = 4096
MAX_FRAMES = 65536
LOCALES = frozenset(("zh-Hans", "zh-Hant", "en-US", "en-GB", "ja", "ko"))
PACKAGE_ID = re.compile(r"audiodynamics\.([a-z][a-z0-9]{0,23})\.[a-z][a-z0-9-]{0,31}")
LETTERS = r"A-Za-z0-9\u3041-\u3096\u30a1-\u30fa\u30fc\u4e00-\u9fff\uac00-\ud7a3"
LABEL = re.compile(rf"[{LETTERS}][{LETTERS} -]{{0,31}}")


@dataclass(frozen=True)
class Dynamics:
    mode: str
    level_dbfs_tenths: int = 0
    ratio_milli: int = 1000
    attack_ms: int = 0
    release_ms: int = 0


BYPASS = Dynamics("bypass")


@dataclass(frozen=True)
class Package:
    identifier: str
    revision: int
    digest: str
    names: tuple[tuple[str, str], ...]
    dynamics: Dynamics


@dataclass(frozen=True)
class Selection:
    result: str
    dynamics: Dynamics


@dataclass(frozen=True)
class Rendered:
    frames: tuple[tuple[float, ...], ...]
    next_gain: float


def _unique(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError("duplicate key")
    return obj


def _integer(raw):
    if not re.fullmatch(r"-?(?:0|[1-9][0-9]{0,9})", raw):
        raise ValueError("expected a bounded integer")
    return int(raw)


def _not_integer(_):
    raise ValueError("expected a bounded integer")


def _keys(obj, *keys):
    if not isinstance(obj, dict) or obj.keys() != set(keys):
        raise ValueError("missing or unknown fields")


def _bounded(value, lo, hi, label):
    if type(value) is not int or not lo <= value <= hi:
        raise ValueError(f"out-of-range or invalid {label}")
    return value


def validate_controls(data) -> Dynamics:
    """The same scalar validation can serve a host editor or an offline package."""
    mode = data.get("mode") if isinstance(data, dict) else None
    if mode == "bypass":
        _keys(data, "mode")
        return BYPASS
    if mode == "nightCompression":
        _keys(data, "mode", "thresholdDbfsTenths", "ratioMilli", "attackMs", "releaseMs")
        return Dynamics(
            mode,
            _bounded(data["thresholdDbfsTenths"], -360, -60, "threshold"),
            _bounded(data["ratioMilli"], 1250, 4000, "ratio"),
            _bounded(data["attackMs"], 2, 60, "attack"),
            _bounded(data["releaseMs"], 50, 1000, "release"),
        )
    if mode == "samplePeakProtection":
        _keys(data, "mode", "ceilingDbfsTenths", "releaseMs")
        return Dynamics(
            mode,
            _bounded(data["ceilingDbfsTenths"], -120, -5, "ceiling"),
            release_ms=_bounded(data["releaseMs"], 30, 1000, "release"),
        )
    raise ValueError("unsupported dynamics mode")


def validate(raw: bytes, *, expected_sha256=None) -> Package:
    if not isinstance(raw, bytes) or not 0 < len(raw) <= LIMIT:
        raise ValueError("expected 1 to 4096 bytes")
    digest = hashlib.sha256(raw).hexdigest()
    if expected_sha256 is not None:
        if not isinstance(expected_sha256, str) or not re.fullmatch(r"[0-9a-f]{64}", expected_sha256):
            raise ValueError("invalid expected SHA-256")
        if not hmac.compare_digest(digest, expected_sha256):
            raise ValueError("SHA-256 mismatch")
    try:
        item = json.loads(
            raw.decode("utf-8"), object_pairs_hook=_unique,
            parse_int=_integer, parse_float=_not_integer, parse_constant=_not_integer,
        )
    except (UnicodeDecodeError, json.JSONDecodeError, RecursionError):
        raise ValueError("invalid UTF-8 JSON") from None
    _keys(item, "schemaVersion", "kind", "id", "revision", "name", "dynamics")
    _bounded(item["schemaVersion"], 1, 1, "schema")
    if item["kind"] != "audioDynamics":
        raise ValueError("unsupported package kind")
    revision = _bounded(item["revision"], 1, 2147483647, "revision")
    ident = item["id"]
    match = PACKAGE_ID.fullmatch(ident) if isinstance(ident, str) else None
    if not match or match[1] in ("builtin", "earhaven"):
        raise ValueError("invalid or reserved dynamics identifier")
    names = item["name"]
    if not isinstance(names, dict) or names.keys() != LOCALES:
        raise ValueError("all six localised names are required")
    if any(not isinstance(label, str) or not LABEL.fullmatch(label) or label != label.rstrip()
           for label in names.values()):
        raise ValueError("invalid dynamics display name")
    return Package(ident, revision, digest, tuple(sorted(names.items())), validate_controls(item["dynamics"]))


def resolve_package(raw, *, expected_sha256=None) -> Selection:
    """No selection or a rejected package produces a bypass decision, never playback."""
    if raw is None and expected_sha256 is None:
        return Selection("bypass", BYPASS)
    try:
        item = validate(raw, expected_sha256=expected_sha256)
    except ValueError:
        return Selection("invalid_package", BYPASS)
    return Selection("bypass" if item.dynamics == BYPASS else "ready", item.dynamics)


def _fixtures(frames):
    if type(frames) not in (list, tuple) or len(frames) > MAX_FRAMES:
        raise ValueError("expected a bounded synthetic fixture block")
    size = None
    samples = []
    for frame in frames:
        if type(frame) not in (list, tuple) or not 1 <= len(frame) <= 2:
            raise ValueError("fixtures must be mono or stereo")
        if size is None:
            size = len(frame)
        if len(frame) != size:
            raise ValueError("channel count changed within fixture")
        if any(type(sample) not in (float, int) or not -1 <= sample <= 1 for sample in frame):
            raise ValueError("fixtures must use finite, normalized samples")
        samples.append(tuple(frame))
    return tuple(samples)


def render_fixture(data, frames, *, sample_rate_hz, start_gain=1.0) -> Rendered:
    """Reference for nonpersonal synthetic samples; not a realtime/OS audio processor.

    Channel maximum detects each transient. Both channels get the same linear gain.
    Carry next_gain only across blocks of the same selected profile/stream and rate.
    """
    controls = validate_controls(data)
    samples = _fixtures(frames)
    rate = _bounded(sample_rate_hz, 8000, 192000, "sample rate")
    if type(start_gain) not in (int, float) or not 0 <= start_gain <= 1:
        raise ValueError("invalid prior gain")
    if controls == BYPASS:
        return Rendered(samples, 1.0)

    scale = 10 ** (controls.level_dbfs_tenths / 200.0)
    release = -math.expm1(-1000.0 / (rate * controls.release_ms))
    compressing = controls.mode == "nightCompression"
    attack = -math.expm1(-1000.0 / (rate * controls.attack_ms)) if compressing else 1.0
    exponent = 1.0 - 1000.0 / controls.ratio_milli
    gain = start_gain
    result = []
    for frame in samples:
        peak = max(map(abs, frame))
        target = 1.0
        if peak > scale:
            ratio = scale / peak  # positive and bounded; avoid division near silence
            target = ratio ** exponent if compressing else math.nextafter(ratio, 0.0)
        if not compressing and target < gain:
            gain = target  # no attack overshoot: exact sample ceiling, not true peak
        else:
            pace = attack if target < gain else release
            gain = min(1.0, max(0.0, gain + (target - gain) * pace))
            if not compressing:
                gain = min(gain, target)
        result.append(tuple(sample * gain for sample in frame))
    return Rendered(tuple(result), gain)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--expect-sha256", metavar="HEX", help="pin to an independently trusted digest")
    args = parser.parse_args()
    try:
        item = validate(sys.stdin.buffer.read(LIMIT + 1), expected_sha256=args.expect_sha256)
    except (OSError, ValueError) as error:
        print(f"Rejected: {error}", file=sys.stderr)
        return 1
    print(f"Valid v1 dynamics data: {item.identifier} revision {item.revision}, SHA-256 {item.digest}; nothing installed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
