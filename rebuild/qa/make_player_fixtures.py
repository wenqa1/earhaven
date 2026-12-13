#!/usr/bin/env python3
"""Generate three private-data-free player fixtures locally with FFmpeg and verify them."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess


# File, audio codec, duration, tone, embedded title, artwork codec, background, marker.
SAMPLES = (
    ("01-窗边细雨.mp3", "mp3", 50, 330, "窗边细雨", "mjpeg", "133A69", "E3EDF9"),
    ("02-清晨日光.m4a", "aac", 31, 440, "清晨日光", "png", "FFD774", "9C3229"),
    ("03-无封面 · 雨后安静的房间与很长的文件名 Long track title for layout checks.wav",
     "pcm_s16le", 17, 550, None, None, None, None),
)


def run(command):
    result = subprocess.run(command, capture_output=True, timeout=60)
    if result.returncode:
        raise ValueError(result.stderr.decode("utf-8", errors="replace").strip())
    return result.stdout


def create(path, codec, seconds, hz, title, artwork, color, marker):
    args = ["ffmpeg", "-nostdin", "-hide_banner", "-v", "error", "-n",
            "-f", "lavfi", "-i", f"sine=frequency={hz}:duration={seconds}:sample_rate=44100"]
    if artwork:
        # High-contrast left/right markers reveal stale images and flipped artwork.
        x = 200 if codec == "mp3" else 316
        cover = (f"color=c=0x{color}:s=600x600:r=1:d=1,"
                 f"drawbox=x={x}:y=120:w=84:h=360:c=0x{marker}:t=fill")
        args += ["-f", "lavfi", "-i", cover, "-map", "0:a:0", "-map", "1:v:0",
                 "-c:v", artwork, "-threads:v", "1",
                 "-disposition:v:0", "attached_pic", "-metadata", f"title={title}",
                 "-metadata", "artist=静听测试音", "-metadata", "album=EarHaven QA"]
        if codec == "mp3":
            args += ["-id3v2_version", "3", "-metadata:s:v", "comment=Cover (front)"]
    args += ["-af", f"volume=0.15,afade=t=in:d=0.05,afade=t=out:st={seconds - 0.1}:d=0.1",
             "-c:a", "libmp3lame" if codec == "mp3" else codec]
    if artwork:
        args += ["-b:a", "64k"]
    run([*args, str(path)])


def validate(info, codec, seconds, title, artwork):
    streams = info["streams"]
    audio = [s["codec_name"] for s in streams if s["codec_type"] == "audio"]
    pictures = [s for s in streams if s["codec_type"] == "video"]
    if audio != [codec] or abs(float(info["format"]["duration"]) - seconds) > 0.15:
        raise ValueError("Unexpected audio codec or duration")
    if len(pictures) != int(artwork is not None):
        raise ValueError("Unexpected number of pictures")
    tags = info["format"].get("tags", {})
    if tags.get("title") != title:
        raise ValueError("Unexpected title metadata")
    if artwork:
        picture = pictures[0]
        if (picture["codec_name"] != artwork or not picture["disposition"]["attached_pic"]
                or (picture["width"], picture["height"]) != (600, 600)):
            raise ValueError("Cover is not an embedded 600×600 image")
        if tags.get("artist") != "静听测试音":
            raise ValueError("Unexpected artist metadata")


def requirements():
    missing = [name for name in ("ffmpeg", "ffprobe") if not shutil.which(name)]
    if missing:
        return "Missing " + ", ".join(missing)
    encoders = run(["ffmpeg", "-hide_banner", "-encoders"]).decode("utf-8", errors="ignore")
    names = {row.split()[1] for row in encoders.splitlines() if len(row.split()) >= 2}
    missing = sorted({"libmp3lame", "aac", "mjpeg", "png", "pcm_s16le"} - names)
    return "Missing encoders: " + ", ".join(missing) if missing else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, help="new folder, never overwritten")
    folder = parser.parse_args().folder.resolve()
    try:
        missing = requirements()
        if missing:
            parser.error(missing + ". Install FFmpeg with ffprobe on PATH. Media checks NOT RUN.")
        folder.mkdir(parents=True, exist_ok=False)
        for name, codec, seconds, hz, title, artwork, color, marker in SAMPLES:
            path = folder / name
            create(path, codec, seconds, hz, title, artwork, color, marker)
            info = run(["ffprobe", "-v", "error", "-show_format", "-show_streams",
                        "-of", "json", str(path)])
            validate(json.loads(info), codec, seconds, title, artwork)
            # Check decoding, not only the presence of container metadata.
            run(["ffmpeg", "-nostdin", "-v", "error", "-xerror", "-i", str(path),
                 "-map", "0:a:0", "-map", "0:v?", "-f", "null", "-"])
            print(f"Verified {name[:2]}: {codec}, {seconds}s, {artwork or 'no cover'}")
    except (OSError, ValueError, subprocess.TimeoutExpired) as exc:
        parser.error(str(exc))
    print("Media verified. Native app, device and screenshot checks NOT RUN.")


if __name__ == "__main__":
    main()
