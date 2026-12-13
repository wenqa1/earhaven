#!/usr/bin/env python3
"""Make disposable local-import samples in a NEW directory, without media dependencies."""
import argparse
import math
from pathlib import Path
import struct
import wave


def make(folder):
    folder.mkdir(parents=True, exist_ok=False)
    rate = 22050
    # Deliberately identical display names but different URIs, duration and sound.
    for letter, hz, seconds in (("A", 330, 4), ("B", 440, 9)):
        subfolder = folder / letter
        subfolder.mkdir()
        length = seconds * rate
        pcm = bytearray()
        for i in range(length):
            envelope = min(1.0, i / 440, (length - i) / 440)
            sample = 900 * envelope * math.sin(2 * math.pi * hz * i / rate)
            pcm += struct.pack("<h", round(sample))
        with wave.open(str(subfolder / "雾 & Tide.wav"), "wb") as wav:
            wav.setparams((1, 2, rate, 0, "NONE", "not compressed"))
            wav.writeframes(pcm)
    (folder / "B/晴昼.wav").write_bytes((folder / "B/雾 & Tide.wav").read_bytes())
    (folder / "not-audio.wav").write_bytes(b"EarHaven QA: not an audio file.\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    args = parser.parse_args()
    try:
        make(args.folder)
    except OSError as exc:
        parser.error(str(exc))
    print("Created two low-level PCM WAV tones, a duplicate-name sample, and one invalid file in", args.folder)
