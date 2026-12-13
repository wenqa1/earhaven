#!/usr/bin/env python3
"""Make disposable local-import samples in a NEW directory, without media dependencies."""
import argparse
import math
from pathlib import Path
import struct
import wave


def tone(path, hz, seconds):
    rate = 22050
    length = seconds * rate
    pcm = bytearray()
    for i in range(length):
        envelope = min(1.0, i / 440, (length - i) / 440)
        sample = 900 * envelope * math.sin(2 * math.pi * hz * i / rate)
        pcm += struct.pack("<h", round(sample))
    with wave.open(str(path), "wb") as wav:
        wav.setparams((1, 2, rate, 0, "NONE", "not compressed"))
        wav.writeframes(pcm)


def make(folder):
    folder.mkdir(parents=True, exist_ok=False)
    # Deliberately identical display names but different URIs, duration and sound.
    for letter, hz, seconds in (("A", 330, 4), ("B", 440, 9)):
        subfolder = folder / letter
        subfolder.mkdir()
        tone(subfolder / "雾 & Tide.wav", hz, seconds)
    (folder / "B/晴昼.wav").write_bytes((folder / "B/雾 & Tide.wav").read_bytes())
    (folder / "not-audio.wav").write_bytes(b"EarHaven QA: not an audio file.\n")


QUEUE_TRACKS = (
    ("01-Tide-A.wav", 330, 3),
    ("02-Dawn-B.wav", 440, 5),
    ("03-Tide-C.wav", 550, 7),
    ("04-Tide-D.wav", 660, 9),
)


def make_queue(folder):
    """Distinct pitches and names make filtered, skipped and repeated tracks observable."""
    folder.mkdir(parents=True, exist_ok=False)
    for filename, hz, seconds in QUEUE_TRACKS:
        tone(folder / filename, hz, seconds)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--queue", action="store_true", help="four short WAVs for queue testing instead")
    args = parser.parse_args()
    try:
        if args.queue:
            make_queue(args.folder)
        else:
            make(args.folder)
    except OSError as exc:
        parser.error(str(exc))
    if args.queue:
        print("Created four low-level PCM WAVs for manual queue checks in", args.folder)
    else:
        print("Created two low-level PCM WAV tones, a duplicate-name sample, and one invalid file in", args.folder)
