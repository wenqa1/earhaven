#!/usr/bin/env python3
"""Generate the same opt-in, nonpersonal H.264/AAC inputs for both simulators."""
import hashlib
import json
import subprocess
import sys
from pathlib import Path


def make_video_fixtures(directory: Path):
    film = directory / "QA-Film.mp4"
    mute = directory / "QA-Mute.mp4"
    if not directory.is_dir() or any(p.exists() or p.is_symlink() for p in (film, mute)):
        raise RuntimeError("Use a disposable directory without existing video fixtures")

    # Top half makes a hard cyan/orange cut at 3 s, then repeats. The lower
    # pattern moves between cuts. Two half-separated tones let hardware QA
    # distinguish channels; CI cannot infer audible output from an image.
    picture = (
        "testsrc2=s=320x180:r=10:d=48,hue=h=37*t,"
        r"drawbox=x=0:y=0:w=iw:h=90:c=0x13B5C7:t=fill:enable=lt(mod(t\,6)\,3),"
        r"drawbox=x=0:y=0:w=iw:h=90:c=0xEF7438:t=fill:enable=gte(mod(t\,6)\,3)"
    )
    tones = (
        r"aevalsrc=0.10*sin(2*PI*440*t)*lt(mod(t\,2)\,0.8)|"
        r"0.10*sin(2*PI*880*t)*between(mod(t\,2)\,1\,1.8):s=44100:d=48:c=stereo"
    )
    encode = ["ffmpeg", "-nostdin", "-loglevel", "error", "-n"]
    subprocess.run(encode + [
        "-f", "lavfi", "-i", picture, "-f", "lavfi", "-i", tones,
        "-map", "0:v", "-map", "1:a", "-map_metadata", "-1", "-c:v", "libx264",
        "-profile:v", "baseline", "-pix_fmt", "yuv420p", "-g", "10", "-threads", "2",
        "-c:a", "aac", "-profile:a", "aac_low", "-b:a", "96k", "-movflags", "+faststart", str(film),
    ], check=True, timeout=60)
    subprocess.run(encode + [
        "-i", str(film), "-map", "0:v:0", "-c:v", "copy", "-an", "-movflags", "+faststart", str(mute),
    ], check=True, timeout=30)

    digests = {}
    for path, expected in ((film, ["aac", "h264"]), (mute, ["h264"])):
        info = json.loads(subprocess.check_output([
            "ffprobe", "-v", "error", "-show_entries", "stream=codec_name,channels:format=duration",
            "-of", "json", str(path),
        ], timeout=15))
        streams = info["streams"]
        if (sorted(s["codec_name"] for s in streams) != expected or
                any(s["channels"] != 2 for s in streams if s["codec_name"] == "aac") or
                abs(float(info["format"]["duration"]) - 48) > .1 or
                not 0 < path.stat().st_size <= 8 * 1024 * 1024):
            raise RuntimeError("Unexpected fixture streams, length or size")
        digests[path.name] = hashlib.sha256(path.read_bytes()).hexdigest()
    return digests


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: video_fixtures.py existing-temporary-directory")
    print(json.dumps(make_video_fixtures(Path(sys.argv[1]).resolve()), sort_keys=True))
