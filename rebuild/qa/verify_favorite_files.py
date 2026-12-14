"""Compare synthetic WAVs before and after a favorites or queue edit."""
import argparse
import hashlib
from pathlib import Path

from make_fixtures import QUEUE_TRACKS

SAMPLES = (("A", "雾 & Tide.wav", 4), ("B", "晴昼.wav", 9))


MIGRATION_SAMPLES = SAMPLES + (("B", "雾 & Tide.wav", 9),)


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


def compare(before, after, ios_copies=False, *, queue=False, migration_sources=False):
    if migration_sources and (ios_copies or queue):
        raise ValueError("migration source layout is separate from iOS copies and queue")
    errors = []
    samples = [(name, name, seconds) for name, _, seconds in QUEUE_TRACKS] if queue else (
        MIGRATION_SAMPLES if migration_sources else SAMPLES
    )
    for label, name, seconds in samples:
        original = before if queue else before / label
        observed = after if queue or ios_copies else after / label
        location = f"{label}/{name}" if migration_sources else label
        try:
            expected = digest(original, name, seconds)
            actual = digest(observed, name, seconds)
            if (original / name).samefile(observed / name):
                errors.append(f"{location}: use an independent copy for the second argument")
            elif expected != actual:
                errors.append(f"{location}: SHA-256 mismatch")
        except (ValueError, OSError) as err:
            reason = str(err) if isinstance(err, ValueError) else "unreadable file"
            errors.append(f"{location}: {reason}")
    return errors


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path, help="untouched output of make_fixtures.py")
    parser.add_argument("after", type=Path, help="test samples copied back after editing")
    layout = parser.add_mutually_exclusive_group()
    layout.add_argument("--ios-copies", action="store_true", help="two flat iOS favorites copies")
    layout.add_argument("--queue", action="store_true", help="four flat queue WAVs in both directories")
    layout.add_argument("--migration-sources", action="store_true", help="all three source WAVs in their original folders")
    args = parser.parse_args()
    problems = compare(args.before, args.after, args.ios_copies, queue=args.queue,
                       migration_sources=args.migration_sources)
    for problem in problems:
        print("FAIL:", problem)
    if problems:
        raise SystemExit(1)
    print("All sample files match. This does not test app behavior or permissions.")
