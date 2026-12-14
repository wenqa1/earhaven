#!/usr/bin/env python3
"""Create or verify isolated C01 multi-file picker fixtures."""
import argparse
from pathlib import Path

from make_fixtures import tone
from verify_favorite_files import digest

TRACKS = (
    ("playing/00-continue.wav", 262, 60),
    ("playing/01-original-next.wav", 294, 4),
    ("pick/雾 & Tide.wav", 330, 3),
    ("pick/晴昼.wav", 392, 6),
    ("other/雾 & Tide.wav", 440, 9),
)
BAD = "pick/03-not-audio.wav"
BAD_DATA = b"EarHaven C01: deliberate invalid WAV payload.\n"


def tracks(capacity=False):
    extra = tuple((f"capacity/{n:03}-limit.wav", 220 + 3 * n, 1) for n in range(1, 99))
    return TRACKS + extra if capacity else TRACKS


def make(root, capacity=False):
    root.mkdir(parents=True, exist_ok=False)
    for name, hz, duration in tracks(capacity):
        path = root / name
        path.parent.mkdir(exist_ok=True)
        tone(path, hz, duration)
    (root / BAD).write_bytes(BAD_DATA)


def verify(before, after, capacity=False):
    """Read independent copies without editing either tree."""
    if before.is_symlink() or after.is_symlink():
        return ["Use fixture roots that are not symbolic links."]
    errors = []
    for name, _, duration in (*tracks(capacity), (BAD, 0, 0)):
        left, right = before / name, after / name
        try:
            if left.samefile(right):
                raise ValueError("verification needs an independent returned copy")
            if duration:
                if digest(left.parent, left.name, duration) != digest(right.parent, right.name, duration):
                    raise ValueError("SHA-256 mismatch")
            else:
                for path in (left, right):
                    if path.parent.is_symlink() or path.is_symlink() or not path.is_file():
                        raise ValueError("not a regular fixture")
                    with path.open("rb") as source:
                        if source.read(len(BAD_DATA) + 1) != BAD_DATA:
                            raise ValueError("invalid-media fixture changed")
        except (ValueError, OSError) as exc:
            problem = str(exc) if isinstance(exc, ValueError) else "missing or unreadable fixture"
            errors.append(f"{name}: {problem}")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("--verify", type=Path, metavar="RETURNED")
    parser.add_argument("--capacity", action="store_true", help="include 98 additional tiny files")
    args = parser.parse_args()
    if args.verify is not None:
        failures = verify(args.baseline, args.verify, args.capacity)
        for failure in failures:
            print("FAIL:", failure)
        if failures:
            raise SystemExit(1)
        print("All requested source samples match. No importer or playback behavior was tested.")
    else:
        try:
            make(args.baseline, args.capacity)
        except OSError as exc:
            parser.error(str(exc))
        print("Created C01 WAVs and invalid audio fixture in", args.baseline)


if __name__ == "__main__":
    main()
