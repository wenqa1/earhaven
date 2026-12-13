"""Compare only the two synthetic WAVs used by the favorites acceptance test."""
import argparse
import hashlib
from pathlib import Path

SAMPLES = (("A", "雾 & Tide.wav", 4), ("B", "晴昼.wav", 9))


def digest(folder, name, seconds):
    path = folder / name
    if folder.is_symlink() or path.is_symlink() or not path.is_file():
        raise ValueError("missing, linked or not a regular file")
    # Bound reads to the known size of make_fixtures.py's mono 16-bit PCM files.
    size = 44 + seconds * 22050 * 2
    with path.open("rb") as source:
        data = source.read(size + 1)
    if len(data) != size:
        raise ValueError("unexpected WAV size")
    return hashlib.sha256(data).digest()


def compare(before, after, ios_copies=False):
    errors = []
    for label, name, seconds in SAMPLES:
        original = before / label
        observed = after if ios_copies else after / label
        try:
            expected = digest(original, name, seconds)
            actual = digest(observed, name, seconds)
            if (original / name).samefile(observed / name):
                errors.append(f"{label}: use an independent copy for the second argument")
            elif expected != actual:
                errors.append(f"{label}: SHA-256 mismatch")
        except (ValueError, OSError) as err:
            reason = str(err) if isinstance(err, ValueError) else "unreadable file"
            errors.append(f"{label}: {reason}")
    return errors


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path, help="untouched output of make_fixtures.py")
    parser.add_argument("after", type=Path, help="test samples copied back after unfavoriting")
    parser.add_argument("--ios-copies", action="store_true", help="after holds the two flat iOS copies")
    args = parser.parse_args()
    problems = compare(args.before, args.after, args.ios_copies)
    for problem in problems:
        print("FAIL:", problem)
    if problems:
        raise SystemExit(1)
    print("Both sample files match. This does not test app behavior or permissions.")
