#!/usr/bin/env python3
"""Validate only synthetic video_fixtures.py outputs, never user media.

Run standalone from any working directory with FFmpeg (libx264) and ffprobe installed.
The platform smoke tests must NOT equate this file check with app or audible playback.
"""
import array
import json
import math
from pathlib import Path
import subprocess
import sys
import tempfile

from video_fixtures import make_video_fixtures


CYAN = (19, 181, 199)
ORANGE = (239, 116, 56)


def require(condition, label):
    if not condition:
        raise RuntimeError(label)


def decode(path, *args):
    return subprocess.check_output(["ffmpeg", "-nostdin", "-v", "error", "-xerror", "-i", str(path),
                                    *args, "pipe:1"], timeout=40)


def check_inputs(folder):
    film, mute = folder / "QA-Film.mp4", folder / "QA-Mute.mp4"
    for file, sound in ((film, True), (mute, False)):
        streams = json.loads(subprocess.check_output([
            "ffprobe", "-v", "error", "-show_streams", "-of", "json", str(file)
        ], timeout=10))["streams"]
        require(sorted(s["codec_name"] for s in streams) == (["aac", "h264"] if sound else ["h264"]),
                "wrong codec set")
        picture = next(t for t in streams if t["codec_name"] == "h264")
        require(picture["width"] == 320 and picture["height"] == 180 and
                picture["pix_fmt"] == "yuv420p" and "Baseline" in picture["profile"] and
                picture["avg_frame_rate"] == "10/1" and abs(float(picture["duration"]) - 48) < 0.12,
                "wrong video fixture")
        if sound:
            audio = next(t for t in streams if t["codec_name"] == "aac")
            require(audio["channels"] == 2 and audio["sample_rate"] == "44100" and audio["profile"] == "LC",
                    "wrong stereo fixture")
    packet_hash = lambda path: decode(path, "-map", "0:v:0", "-c:v", "copy", "-f", "hash", "-hash", "sha256")
    require(packet_hash(film) == packet_hash(mute), "negative control must use identical picture bytes")

    # Inspect every frame, not metadata: detect swapped/late/flat cuts and frozen motion.
    rgb = decode(film, "-map", "0:v:0", "-vf", "scale=32:18", "-pix_fmt", "rgb24", "-f", "rawvideo")
    stride = 32 * 18 * 3
    require(len(rgb) == 480 * stride, "unexpected decoded length")
    last = b""
    for number in range(480):
        frame = rgb[number*stride:(number+1)*stride]
        pixel = (4 * 32 + 16) * 3
        color = CYAN if number // 30 % 2 == 0 else ORANGE
        require(max(abs(a-b) for a, b in zip(frame[pixel:pixel+3], color)) < 18, "wrong cut")
        motion = frame[11*32*3:]
        require(motion != last, "frozen lower pattern")
        last = motion

    pcm = array.array("f")
    pcm.frombytes(decode(film, "-map", "0:a:0", "-f", "f32le"))
    if sys.byteorder != "little":
        pcm.byteswap()
    rate = 44100
    require(abs(len(pcm) - 2 * 48 * rate) <= 2 * 1024, "unexpected decoded PCM duration")
    for cycle in range(24):
        for offset, expected in ((0.20, (440, 0)), (0.85, (0, 0)), (1.2, (0, 880)), (1.85, (0, 0))):
            start = round((2 * cycle + offset) * rate)
            for channel, hz in enumerate(expected):
                samples = pcm[2*start+channel:2*(start+rate//10)+channel:2]
                rms = math.sqrt(sum(x*x for x in samples) / len(samples))
                if hz == 0:
                    require(rms < 0.005, "cross-talk or missing silence")
                else:
                    # Dominant tone power over exactly 100 ms: both markers have whole periods.
                    phase = 2 * math.pi * hz / rate
                    sig = sum(x * math.sin(phase*i) for i, x in enumerate(samples))
                    cos = sum(x * math.cos(phase*i) for i, x in enumerate(samples))
                    amplitude = 2 * math.hypot(sig, cos) / len(samples)
                    require(0.045 < rms < 0.105 and amplitude > rms * 1.28, "bad channel marker")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="earhaven-synthetic-video-") as tmp:
        base = Path(tmp)
        make_video_fixtures(base)
        check_inputs(base)
        print("Synthetic film + identical silent picture pass: 480 frames, 15 cuts, 24 L/R marker cycles.")
