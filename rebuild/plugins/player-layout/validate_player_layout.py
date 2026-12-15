"""Validate one declarative EarHaven player layout; never load or install it."""
import argparse
from dataclasses import dataclass
import hashlib
import hmac
import json
import re
import sys

LIMIT = 4096
REQUIRED = frozenset(("media", "identity", "transport"))
OPTIONAL = frozenset(("lyrics", "queue"))
NAME_LOCALES = frozenset(("zh-Hans", "en-GB", "en-US", "ja", "ko"))
STYLE = {
    "artwork": ("hero", "card", "thumb"),
    "controls": ("round", "rail"),
    "panels": ("inherit", "solid"),
    "motion": ("inherit", "none"),
}
PACKAGE_ID = re.compile(r"playerlayout\.([a-z][a-z0-9]{0,23})\.[a-z][a-z0-9-]{0,31}")
LETTER = r"A-Za-z0-9\u3041-\u3096\u30a1-\u30fa\u30fc\u4e00-\u9fff\uac00-\ud7a3"
LABEL = re.compile(rf"[{LETTER}][{LETTER} -]{{0,31}}")


@dataclass(frozen=True)
class Layout:
    identifier: str
    revision: int
    sha256: str
    names: tuple[tuple[str, str], ...]
    compact: tuple[str, ...]
    wide_main: tuple[str, ...]
    wide_side: tuple[str, ...]
    artwork: str
    controls: str
    panels: str
    motion: str


@dataclass(frozen=True)
class Preview:
    main: tuple[str, ...]
    side: tuple[str, ...]
    artwork: str
    controls: str
    use_glass: bool
    animate_chrome: bool
    fallback: bool


def _keys(obj, *fields):
    if not isinstance(obj, dict) or obj.keys() != set(fields):
        raise ValueError("missing or unknown fields")


def _unique(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError("duplicate key")
    return obj


def _number(raw):
    if not re.fullmatch(r"[0-9]{1,10}", raw):
        raise ValueError("expected a bounded integer")
    return int(raw)


def _reject_number(_):
    raise ValueError("expected a bounded integer")


def _slots(value, *, side=False):
    allowed = OPTIONAL if side else REQUIRED | OPTIONAL
    if not isinstance(value, list) or len(value) > len(allowed):
        raise ValueError("invalid slot list")
    if any(not isinstance(slot, str) or slot not in allowed for slot in value):
        raise ValueError("unknown or misplaced slot")
    if len(set(value)) != len(value) or (not side and not REQUIRED.issubset(value)):
        raise ValueError("repeated or missing required slot")
    return tuple(value)


def validate(raw: bytes, *, expected_sha256=None) -> Layout:
    """Return an immutable typed layout bound to the exact supplied bytes."""
    if not isinstance(raw, bytes) or not 0 < len(raw) <= LIMIT:
        raise ValueError("expected 1 to 4096 bytes")
    digest = hashlib.sha256(raw).hexdigest()
    if expected_sha256 is not None:
        if not isinstance(expected_sha256, str) or not re.fullmatch(r"[0-9a-f]{64}", expected_sha256):
            raise ValueError("invalid expected SHA-256")
        if not hmac.compare_digest(digest, expected_sha256):
            raise ValueError("SHA-256 mismatch")
    try:
        spec = json.loads(
            raw.decode("utf-8"), object_pairs_hook=_unique,
            parse_int=_number, parse_float=_reject_number, parse_constant=_reject_number,
        )
    except (UnicodeDecodeError, json.JSONDecodeError, RecursionError):
        raise ValueError("invalid UTF-8 JSON") from None
    _keys(spec, "schemaVersion", "kind", "id", "revision", "name", "style", "layouts")
    if type(spec["schemaVersion"]) is not int or spec["schemaVersion"] != 1 or spec["kind"] != "playerLayout":
        raise ValueError("unsupported layout schema or kind")
    revision = spec["revision"]
    if type(revision) is not int or not 1 <= revision <= 2147483647:
        raise ValueError("invalid layout revision")
    ident = spec["id"]
    match = PACKAGE_ID.fullmatch(ident) if isinstance(ident, str) else None
    if not match or match[1] in ("builtin", "earhaven"):
        raise ValueError("invalid or reserved layout identifier")

    names = spec["name"]
    if not isinstance(names, dict) or "en-US" not in names or not names.keys() <= NAME_LOCALES:
        raise ValueError("expected en-US and optional supported display names")
    for name in names.values():
        if not isinstance(name, str) or not LABEL.fullmatch(name) or name != name.rstrip():
            raise ValueError("invalid layout display name")

    style = spec["style"]
    _keys(style, *STYLE)
    if any(style[key] not in values for key, values in STYLE.items()):
        raise ValueError("unknown host style value")

    layouts = spec["layouts"]
    _keys(layouts, "compact", "wide")
    wide = layouts["wide"]
    _keys(wide, "main", "side")
    compact, main, side = _slots(layouts["compact"]), _slots(wide["main"]), _slots(wide["side"], side=True)
    if set(main).intersection(side):
        raise ValueError("wide main and side may not repeat slots")
    return Layout(
        ident, revision, digest, tuple(sorted(names.items())), compact, main, side,
        style["artwork"], style["controls"], style["panels"], style["motion"],
    )


def display_name(layout: Layout, locale: str) -> str:
    """The host supplies an already-normalized supported language key."""
    names = dict(layout.names)
    return names.get(locale, names["en-US"])


def preview(
    layout: Layout, *, space, direction, large_text, reduced_motion, reduced_transparency, glass_enabled,
) -> Preview:
    """Resolve a render plan from a validated layout and host-only settings.

    No native UI, actions, access rights, playback IDs, or focus state are represented.
    """
    if space not in ("compact", "wide") or direction != "ltr" or large_text is not False:
        return Preview(("identity", "transport", "media"), (), "card", "rail", False, False, True)
    main, side = (layout.wide_main, layout.wide_side) if space == "wide" else (layout.compact, ())
    return Preview(
        main, side, layout.artwork, layout.controls,
        layout.panels == "inherit" and glass_enabled is True and reduced_transparency is False,
        layout.motion == "inherit" and reduced_motion is False,
        False,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--expect-sha256", metavar="HEX", help="pin to an independently trusted digest")
    args = parser.parse_args()
    try:
        item = validate(sys.stdin.buffer.read(LIMIT + 1), expected_sha256=args.expect_sha256)
    except (ValueError, OSError) as error:
        print(f"Rejected: {error}", file=sys.stderr)
        return 1
    print(f"Valid v1 player layout: {item.identifier} revision {item.revision}, SHA-256 {item.sha256}; nothing installed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
