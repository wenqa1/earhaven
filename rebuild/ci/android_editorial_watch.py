"""Optional native API 35 Watch preview; not the saved-video acceptance suite."""
import hashlib
import json
import os
from pathlib import Path
import shlex
import subprocess
import sys
from urllib.parse import quote

APP = "com.earhaven.rebuild"
SIZE = (540, 1200)
DURATION = 12
SAMPLE = "Quiet Lake at Dusk.mp4"
SHOT = "editorial-03-watch"
ASSET = Path(__file__).resolve().parents[1] / "android/app/src/main/res/drawable-nodpi/editorial_dusk.jpg"
ASSET_SHA = "ab24d71a6e7f06b771d915febacc48236322db74d81d43aaf13843aad96e2143"
COLS, ROWS = 12, 7


def prepare_media(folder):
    if hashlib.sha256(ASSET.read_bytes()).hexdigest() != ASSET_SHA:
        raise RuntimeError("The repo-owned editorial lake artwork changed")
    folder.mkdir(exist_ok=False)
    mp4 = folder / SAMPLE
    ffmpeg = ["ffmpeg", "-nostdin", "-loglevel", "error"]
    # Slow horizontal pan; keep the cabin and its reflection visible.
    pan = "crop=1440:810:2*floor((8+72*t/12)/2):108,scale=640:360:in_range=full:out_range=limited"
    subprocess.run(ffmpeg + ["-n", "-loop", "1", "-framerate", "12", "-i", str(ASSET),
                             "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo",
                             "-map", "0:v:0", "-map", "1:a:0", "-map_metadata", "-1",
                             "-t", str(DURATION), "-vf", pan, "-c:v", "libx264", "-profile:v", "baseline",
                             "-pix_fmt", "yuv420p", "-color_range", "tv", "-preset", "fast", "-crf", "21", "-g", "12", "-threads", "2",
                             "-c:a", "aac", "-profile:a", "aac_low", "-b:a", "48k", "-movflags", "+faststart", str(mp4)],
                   check=True, timeout=30)
    info = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_entries", "stream=codec_name,profile,width,height,pix_fmt,channels:"
        "format=duration", "-of", "json", str(mp4)], timeout=10))
    streams = info["streams"]
    if (len(streams) != 2 or [(s.get("codec_name"), s.get("profile")) for s in streams] !=
            [("h264", "Constrained Baseline"), ("aac", "LC")] or
            (streams[0]["width"], streams[0]["height"], streams[0]["pix_fmt"], streams[1]["channels"]) !=
            (640, 360, "yuv420p", 2) or not 0 < mp4.stat().st_size < 2 * 1024 * 1024 or
            abs(float(info["format"]["duration"]) - DURATION) > .12):
        raise RuntimeError("Unexpected QA-only lake clip streams, duration, or size")
    # Private reference for the paused midpoint, never delivered as a preview.
    reference = subprocess.check_output(
        ffmpeg + ["-ss", "5", "-i", str(mp4), "-frames:v", "1", "-vf", f"scale={COLS}:{ROWS}:flags=area",
                  "-pix_fmt", "rgb24", "-f", "rawvideo", "pipe:1"], timeout=10)
    if len(reference) != COLS * ROWS * 3:
        raise RuntimeError("Missing bounded reference to the actual encoded picture")
    (folder / "reference.rgb").write_bytes(reference)
    (folder / "video.sha256").write_text(hashlib.sha256(mp4.read_bytes()).hexdigest() + "\n", encoding="ascii")


def picture_match(rgb, reference, upper, lower):
    """Match the encoded clip in a centered 16:9 area of the raw native PNG."""
    if len(reference) != COLS * ROWS * 3 or not 0 <= upper < lower <= SIZE[1]:
        raise RuntimeError("Invalid Watch picture or reference geometry")
    colors = [tuple(reference[i:i + 3]) for i in range(0, len(reference), 3)]
    best = None
    for width in (540, 526, 510, 494, 478):
        height = round(width * 9 / 16)
        x = (SIZE[0] - width) // 2
        for y in range(upper, lower - height + 1, 6):
            errors, contrast = [], []
            for i, want in enumerate(colors):
                col, row = i % COLS, i // COLS
                pixels = [rgb(x + int((col + dx) * width / COLS), y + int((row + dy) * height / ROWS))
                          for dx, dy in ((.25, .25), (.75, .25), (.25, .75), (.75, .75))]
                have = tuple(sum(p[channel] for p in pixels) / 4 for channel in range(3))
                errors.append(sum(abs(a - b) for a, b in zip(have, want)) / 3)
                contrast.append(sum(have) / 3)
            mean = sum(errors) / len(errors)
            if (mean <= 14 and sum(error <= 22 for error in errors) >= .90 * len(errors) and
                    max(contrast) - min(contrast) >= 38 and (best is None or mean < best[0])):
                best = mean, (x, y, width, height)
    return best


def prove_watch(out, *, adb, sh, wait, click, capture, find, box, choose,
                resumed_package, appearance_frame, folder):
    from android_saved_video_smoke import clock

    source = Path(os.environ["RUNNER_TEMP"]) / "eh-editorial-watch-input"
    clip = source / SAMPLE
    reference = (source / "reference.rgb").read_bytes()
    digest = (source / "video.sha256").read_text(encoding="ascii").strip()
    if hashlib.sha256(clip.read_bytes()).hexdigest() != digest:
        raise RuntimeError("Prepared demo MP4 changed before the Android picker")

    def mark(name):
        (out / "editorial-watch-stage.txt").write_text(name + "\n", encoding="ascii")

    def has(nodes, *labels):
        return all(find(nodes, label) for label in labels)

    def watching(nodes):
        return (resumed_package() == "earhaven" and
                has(nodes, SAMPLE, "Local video", "Return to audio player", "Listen only", "Playback position", "Play")
                and not find(nodes, "Pause") and not find(nodes, "Show video"))

    remote = "/sdcard/Download/" + folder + "/" + SAMPLE
    mark("import-scenic-mp4-with-system-picker")
    adb("push", str(clip), remote)
    if sh("sha256sum", shlex.quote(remote)).decode().split()[0] != digest:
        raise RuntimeError("Android demo document bytes differ from the prepared sample")
    sh("am", "broadcast", "--user", "current", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
       "-d", "file://" + quote("/storage/emulated/0/Download/" + folder + "/" + SAMPLE))
    choose(SAMPLE, video=True, saved=True)
    wait(lambda n: has(n, SAMPLE, "Local video", "Library") and
         not any(find(n, label) for label in ("Pause", "Minimize to library", "Listen only")),
         "Saving a scenic video must leave playback paused in Library", seconds=18)
    # Use the real single-result queue so a short demo reaching EOF cannot start a WAV.
    click("Search library")
    sh("input", "text", "Lake")
    sh("input", "keyevent", "66")
    wait(lambda n: has(n, SAMPLE, "Clear search", "1 track"),
         "The lake demo was not isolated in the actual Library search results", seconds=12)
    mark("select-video-then-open-watch-while-paused")
    click(SAMPLE)
    _, listening = wait(lambda n: has(n, SAMPLE, "Show video") and (find(n, "Pause") or find(n, "Play")),
                        "Selected scenic clip did not expose its native player", seconds=14)
    pause = find(listening, "Pause")
    if len(pause) == 1 and 0 <= clock(listening, DURATION) <= 8:
        x, y, right, bottom = pause[0]
        sh("input", "tap", str((x + right) // 2), str((y + bottom) // 2))
    wait(lambda n: has(n, SAMPLE, "Show video", "Play") and not find(n, "Pause"),
         "Scenic clip could not be paused before Watch", seconds=12)
    click("Show video")
    _, watch = wait(watching, "The native paused Watch surface did not open", seconds=15)
    seek = [box(n) for n in watch if n.get("package") == APP and n.get("class") == "android.widget.SeekBar"]
    if len(seek) != 1 or seek[0] is None:
        raise RuntimeError("No unique native Watch seek control")
    l, t, r, b = seek[0]
    if not (0 <= l < r <= SIZE[0] and 0 <= t < b <= SIZE[1] and r - l >= 48 and b - t >= 48):
        raise RuntimeError("Native Watch seek control is not on screen")
    sh("input", "tap", str(l + (r - l) * 5 // DURATION), str((t + b) // 2))
    _, parked = wait(lambda n: watching(n) and 3 <= clock(n, DURATION) <= 6,
                     "Paused seek did not confirm a middle frame of the scenic video", seconds=14)
    parked_at = clock(parked, DURATION)
    mark("capture-native-watch-landscape")
    nodes = capture(SHOT, lambda n: watching(n) and clock(n, DURATION) == parked_at)
    upper = max(edge[3] for edge in find(nodes, "Return to audio player"))
    lower = min(edge[1] for edge in find(nodes, "Playback position"))
    raw = (out / (SHOT + ".png")).read_bytes()
    match = picture_match(appearance_frame(raw, dimensions=SIZE), reference, upper, lower)
    if match is None:
        raise RuntimeError("No native Watch viewport matches the encoded lake scene")
    click("Listen only")
    wait(lambda n: has(n, SAMPLE, "Show video", "Play") and not find(n, "Pause") and
         clock(n, DURATION) == parked_at, "Back to Listen changed the clip, pause or clock", seconds=12)
    if sh("sha256sum", shlex.quote(remote)).decode().split()[0] != digest:
        raise RuntimeError("Preview changed the original generated MP4")
    sha = hashlib.sha256(raw).hexdigest()
    (out / "editorial-watch.sha256").write_text(f"{sha}  {SHOT}.png\n", encoding="ascii")
    (out / "editorial-watch-observations.json").write_text(json.dumps({
        "scope": "Native Android API 35 emulator, paused Watch with a generated lake example; not device audio proof.",
        "source_art_sha256": ASSET_SHA, "synthetic_video_sha256": digest, "png_sha256": sha,
        "paused_second": parked_at, "matched_viewport_px": match[1], "mean_channel_error": round(match[0], 2),
    }, indent=2) + "\n", encoding="ascii")
    mark("pass")


if __name__ == "__main__":
    if sys.argv[1:] != ["--prepare"]:
        raise SystemExit("Use --prepare only on the isolated proof runner")
    prepare_media(Path(os.environ["RUNNER_TEMP"]) / "eh-editorial-watch-input")
