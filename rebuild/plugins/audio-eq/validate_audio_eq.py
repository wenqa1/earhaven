"""Validate declarative EarHaven EQ data and calculate a reference plan; no playback."""
import argparse
from dataclasses import dataclass
import hashlib
import hmac
import json
import math
import re
import sys

LIMIT = 4096
MAX_BANDS = 6
MAX_POSITIVE_GAIN = 120
HEADROOM = 30
LOCALES = frozenset(("zh-Hans", "zh-Hant", "en-GB", "en-US", "ja", "ko"))
PACKAGE_ID = re.compile(r"audioeq\.([a-z][a-z0-9]{0,23})\.[a-z][a-z0-9-]{0,31}")
LETTERS = r"A-Za-z0-9\u3041-\u3096\u30a1-\u30fa\u30fc\u4e00-\u9fff\uac00-\ud7a3"
LABEL = re.compile(rf"[{LETTERS}][{LETTERS} -]{{0,31}}")


@dataclass(frozen=True)
class Peak:
    frequency_hz: int
    gain_db_tenths: int
    q_milli: int


@dataclass(frozen=True)
class Eq:
    preamp_db_tenths: int
    peaks: tuple[Peak, ...]


@dataclass(frozen=True)
class Package:
    identifier: str
    revision: int
    digest: str
    names: tuple[tuple[str, str], ...]
    eq: Eq


@dataclass(frozen=True)
class Prepared:
    result: str
    preamp: float
    # a0 is normalized to 1; tuple order: b0, b1, b2, a1, a2.
    coefficients: tuple[tuple[float, float, float, float, float], ...]

    @property
    def bypass(self) -> bool:
        return self.preamp == 1.0 and not self.coefficients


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


def _fields(obj, *keys):
    if not isinstance(obj, dict) or obj.keys() != set(keys):
        raise ValueError("missing or unknown fields")


def _bounded(value, lower, upper, name):
    if type(value) is not int or not lower <= value <= upper:
        raise ValueError(f"out-of-range or invalid {name}")
    return value


def validate_eq(data) -> Eq:
    """The package and manual editor must pass through the same tuning checks."""
    _fields(data, "preampDbTenths", "filters")
    preamp = _bounded(data["preampDbTenths"], -240, 0, "preamp")
    filters = data["filters"]
    if not isinstance(filters, list) or len(filters) > MAX_BANDS:
        raise ValueError("expected at most six filters")
    peaks = []
    previous = 0
    boost = 0
    for entry in filters:
        _fields(entry, "type", "frequencyHz", "gainDbTenths", "qMilli")
        if entry["type"] != "peak":
            raise ValueError("only peak filters are allowed")
        freq = _bounded(entry["frequencyHz"], 20, 16000, "frequency")
        gain = _bounded(entry["gainDbTenths"], -120, 90, "gain")
        quality = _bounded(entry["qMilli"], 400, 5000, "Q")
        if freq <= previous:
            raise ValueError("filters need strictly increasing frequencies")
        previous = freq
        if gain != 0:
            peaks.append(Peak(freq, gain, quality))
            boost += max(0, gain)
    if boost > MAX_POSITIVE_GAIN:
        raise ValueError("total boost exceeds 12 dB")
    if peaks and preamp > -(boost + HEADROOM):
        raise ValueError("preamp is missing the boost sum plus 3 dB headroom")
    return Eq(preamp, tuple(peaks))


def validate(raw: bytes, *, expected_sha256=None) -> Package:
    """Check one exact, untrusted JSON byte sequence, not its publisher identity."""
    if not isinstance(raw, bytes) or not 0 < len(raw) <= LIMIT:
        raise ValueError("expected 1 to 4096 bytes")
    digest = hashlib.sha256(raw).hexdigest()
    if expected_sha256 is not None:
        if not isinstance(expected_sha256, str) or not re.fullmatch(r"[0-9a-f]{64}", expected_sha256):
            raise ValueError("invalid expected SHA-256")
        if not hmac.compare_digest(digest, expected_sha256):
            raise ValueError("SHA-256 mismatch")
    try:
        package = json.loads(
            raw.decode("utf-8"), object_pairs_hook=_unique,
            parse_int=_integer, parse_float=_not_integer, parse_constant=_not_integer,
        )
    except (UnicodeDecodeError, json.JSONDecodeError, RecursionError):
        raise ValueError("invalid UTF-8 JSON") from None
    _fields(package, "schemaVersion", "kind", "id", "revision", "name", "eq")
    if type(package["schemaVersion"]) is not int or package["schemaVersion"] != 1 or package["kind"] != "audioEq":
        raise ValueError("unsupported schema or kind")
    ident = package["id"]
    match = PACKAGE_ID.fullmatch(ident) if isinstance(ident, str) else None
    if not match or match[1] in ("builtin", "earhaven"):
        raise ValueError("invalid or reserved EQ identifier")
    revision = _bounded(package["revision"], 1, 2147483647, "revision")
    names = package["name"]
    if not isinstance(names, dict) or names.keys() != LOCALES:
        raise ValueError("all six localised names are required")
    if any(not isinstance(s, str) or not LABEL.fullmatch(s) or s != s.rstrip() for s in names.values()):
        raise ValueError("invalid EQ display name")
    return Package(ident, revision, digest, tuple(sorted(names.items())), validate_eq(package["eq"]))


def _peak_coefficients(peak, sample_rate_hz):
    # RBJ peaking EQ, normalized to a0 = 1. Only validated integer inputs reach here.
    w0 = math.tau * peak.frequency_hz / sample_rate_hz
    a = 10 ** (peak.gain_db_tenths / 400.0)
    alpha = math.sin(w0) / (2.0 * (peak.q_milli / 1000.0))
    middle = -2.0 * math.cos(w0)
    a0 = 1.0 + alpha / a
    return ((1.0 + alpha * a) / a0, middle / a0, (1.0 - alpha * a) / a0,
            middle / a0, (1.0 - alpha / a) / a0)


def _flat(result):
    return Prepared(result, 1.0, ())


def _prepare(checked, sample_rate_hz):
    if checked.preamp_db_tenths == 0 and not checked.peaks:
        return _flat("flat")
    # Use measured PCM rate from the host, not metadata or a value from a package.
    if (type(sample_rate_hz) is not int or not 8000 <= sample_rate_hz <= 192000
            or any(100 * p.frequency_hz > 45 * sample_rate_hz for p in checked.peaks)):
        return _flat("unsupported_rate")
    coefficients = tuple(_peak_coefficients(peak, sample_rate_hz) for peak in checked.peaks)
    for coeff in coefficients:
        _, _, _, a1, a2 = coeff
        if (not all(map(math.isfinite, coeff)) or not -1.0 < a2 < 1.0
                or not 1.0 + a1 + a2 > 0.0 or not 1.0 - a1 + a2 > 0.0):
            return _flat("unstable_coefficients")
    return Prepared("ready", 10 ** (checked.preamp_db_tenths / 200.0), coefficients)


def resolve_package(raw, *, sample_rate_hz, expected_sha256=None) -> Prepared:
    """Reference only: errors are explicit and the playback decision is true bypass."""
    if raw is None and expected_sha256 is None:
        return _flat("flat")
    try:
        checked = validate(raw, expected_sha256=expected_sha256)
    except ValueError:
        return _flat("invalid_package")
    return _prepare(checked.eq, sample_rate_hz)


def resolve_manual(data, *, sample_rate_hz) -> Prepared:
    try:
        checked = validate_eq(data)
    except ValueError:
        return _flat("invalid_manual")
    return _prepare(checked, sample_rate_hz)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--expect-sha256", metavar="HEX", help="pin to an independently trusted digest")
    options = parser.parse_args()
    try:
        valid = validate(sys.stdin.buffer.read(LIMIT + 1), expected_sha256=options.expect_sha256)
    except (OSError, ValueError) as error:
        print(f"Rejected: {error}", file=sys.stderr)
        return 1
    print(f"Valid v1 EQ data: {valid.identifier} revision {valid.revision}, SHA-256 {valid.digest}; nothing installed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
