"""Check one declarative EarHaven theme on stdin. No installation or rendering."""
import json
import re
import sys

LIMIT = 4096


def _unique(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError("duplicate key")
    return obj


def _fields(obj, *keys):
    if not isinstance(obj, dict) or obj.keys() != set(keys):
        raise ValueError("missing or unknown fields")


def _matches(value, pattern):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def _luminance(color):
    if not _matches(color, r"#[0-9A-Fa-f]{6}"):
        raise ValueError("expected opaque sRGB #RRGGBB")
    channels = [int(color[i:i+2], 16) / 255 for i in (1, 3, 5)]
    linear = [v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4
              for v in channels]
    return sum(a * b for a, b in zip(linear, (.2126, .7152, .0722)))


def validate(raw):
    if not isinstance(raw, bytes) or not 0 < len(raw) <= LIMIT:
        raise ValueError("expected 1 to 4096 bytes")
    try:
        theme = json.loads(raw.decode("utf-8"), object_pairs_hook=_unique)
    except (UnicodeDecodeError, json.JSONDecodeError, RecursionError):
        raise ValueError("invalid UTF-8 JSON") from None

    _fields(theme, "schemaVersion", "kind", "id", "name", "style", "light", "dark")
    version = theme["schemaVersion"]
    if type(version) is not int or version != 1 or theme["kind"] != "theme":
        raise ValueError("unsupported theme version or kind")
    if not _matches(theme["id"], r"theme\.[a-z][a-z0-9]{0,23}\.[a-z][a-z0-9-]{0,31}"):
        raise ValueError("invalid theme identifier")
    if theme["style"] not in ("mist", "recordRoom", "minimal"):
        raise ValueError("unknown host style")
    _fields(theme["name"], "zh-Hans", "en")
    for name in theme["name"].values():
        if not _matches(name, r"[a-zA-Z0-9\u4e00-\u9fff][a-zA-Z0-9\u4e00-\u9fff -]{0,31}") or name != name.strip():
            raise ValueError("invalid theme label")

    for mode in ("light", "dark"):
        palette = theme[mode]
        _fields(palette, "background", "foreground", "accent", "onAccent")
        y = {key: _luminance(color) for key, color in palette.items()}
        if (y["background"] > y["foreground"]) != (mode == "light"):
            raise ValueError("incorrect palette polarity")
        for a, b in (("foreground", "background"), ("accent", "background"),
                     ("onAccent", "accent")):
            if (max(y[a], y[b]) + .05) / (min(y[a], y[b]) + .05) < 4.5:
                raise ValueError(f"{mode}: low contrast for {a}/{b}")
    return theme


if __name__ == "__main__":
    try:
        validate(sys.stdin.buffer.read(LIMIT + 1))
    except (ValueError, OSError) as error:
        sys.exit(f"Rejected: {error}")
    print("Valid v1 theme data; nothing installed.")
