"""Stamp short synthetic AAC samples with distinct UTF-8 librarian test metadata."""
from pathlib import Path
import sys

from cover_track import embed


def main(directory):
    root = Path(directory)
    raw = root / "plain.m4a"
    if raw.stat().st_size not in range(1, 256 * 1024):
        raise SystemExit("Unexpected size of synthetic AAC")
    source = raw.read_bytes()
    for name, data in (
        ("01-encoded.m4a", ("Neon Tides", "Lín Studio", "深海来信")),
        ("02-encoded.m4a", ("Amber Avenue", "纸灯", "琥珀夜")),
    ):
        title, artist, album = data
        with (root / name).open("xb") as target:
            target.write(embed(source, title=title, artist=artist, album=album, artwork=False))


if __name__ == "__main__":
    main(sys.argv[1])
