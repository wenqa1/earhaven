"""Same-run, synthetic-media-only iOS 18.5 Intel evidence stages."""
from functools import partial
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time

import ios_local_video_smoke as video

INPUTS = {"QA-Film.mp4": 8 << 20, "QA-Mute.mp4": 8 << 20, "QA-Audio.wav": 1 << 20}
CAPTURES = {label + ".png": 16 << 20 for label, _ in video.SHOTS} | {"stage.txt": 1024}
REJECTED = {"audio-rejected.png": 16 << 20, "stage.txt": 1024, "imageio.json": 8 << 10}
MANIFEST = "manifest.json"
DIGEST = re.compile(r"[0-9a-f]{64}")


def identify_run():
    fields = {"sha": r"[0-9a-f]{40}", "run_id": r"[1-9][0-9]*", "run_attempt": r"[1-9][0-9]*"}
    found = {key: os.environ.get("GITHUB_" + key.upper(), "") for key in fields}
    video.require(all(re.fullmatch(pattern, found[key]) for key, pattern in fields.items()), "missing exact workflow identity")
    return found


def checked_file(path, limit):
    meta = path.lstat()
    video.require(stat.S_ISREG(meta.st_mode) and 0 < meta.st_size <= limit,
                  "missing, linked, empty or oversized proof member")
    data = path.read_bytes()
    video.require(len(data) == meta.st_size, "proof member changed while reading")
    return data


def members(folder, limits):
    video.require(folder.is_dir() and not folder.is_symlink(), "not a fresh proof directory")
    result = {}
    for name, limit in limits.items():
        data = checked_file(folder / name, limit)
        result[name] = {"sha256": hashlib.sha256(data).hexdigest(), "size": len(data)}
    return result


def unique_pairs(pairs):
    result = {}
    for key, value in pairs:
        video.require(key not in result, "duplicate proof manifest field")
        result[key] = value
    return result


def manifest_record(folder, kind, limits, fixture_manifest):
    return {"schema": 1, "kind": kind, "run": identify_run(), "fixture_manifest": fixture_manifest,
            "files": members(folder, limits)}


def seal(folder, kind, limits, fixture_manifest=None):
    video.require({p.name for p in folder.iterdir()} == set(limits), "unexpected proof members")
    raw = (json.dumps(manifest_record(folder, kind, limits, fixture_manifest), sort_keys=True) + "\n").encode()
    with (folder / MANIFEST).open("xb") as output:
        output.write(raw)
    return hashlib.sha256(raw).hexdigest()


def verify(folder, kind, limits, published_digest, fixture_manifest=None):
    video.require(DIGEST.fullmatch(published_digest), "missing upstream manifest SHA-256")
    video.require(folder.is_dir() and not folder.is_symlink() and
                  {p.name for p in folder.iterdir()} == set(limits) | {MANIFEST}, "unexpected transported proof members")
    raw = checked_file(folder / MANIFEST, 16 << 10)
    video.require(hashlib.sha256(raw).hexdigest() == published_digest, "transported manifest digest mismatch")
    record = json.loads(raw, object_pairs_hook=unique_pairs)
    video.require(record == manifest_record(folder, kind, limits, fixture_manifest),
                  "wrong same-attempt proof provenance or content")
    return {name: member["sha256"] for name, member in record["files"].items()}


def publish_digest(value, *, output_name="manifest_sha256"):
    video.require(output_name in ("manifest_sha256", "rejected_manifest_sha256"), "invalid evidence output")
    video.require(DIGEST.fullmatch(value), "could not publish proof digest")
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="ascii") as output:
        output.write(output_name + "=" + value + "\n")


def prepare(temp):
    folder = temp / "eh-ios-video-intel-inputs"
    folder.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-fixture-stage-", dir=temp) as status:
        media_digests = video.prepare_fixtures(folder, Path(status))
    video.require(media_digests == {name: entry["sha256"] for name, entry in members(folder, INPUTS).items()},
                  "checked fixture digests changed")
    publish_digest(seal(folder, "verified-synthetic-fixtures", INPUTS))


def audio_thresholds(raw):
    """Report the exact old audio thresholds without deciding original acceptance."""
    stride = 160 * 3
    height, remainder = divmod(len(raw), stride)
    video.require(not remainder and 280 <= height <= 400, "unexpected audio diagnostic geometry")

    def pixel(x, y):
        start = stride * y + 3 * x
        return raw[start:start + 3]

    def longest(band):
        longest_run = run = 0
        for y in range(height):
            if all(max(abs(a - b) for a, b in zip(pixel(x, y), band)) <= 48 for x in range(24, 137, 5)):
                run += 1
                longest_run = max(longest_run, run)
            else:
                run = 0
        return longest_run

    def count(left, right, top, bottom, match):
        return sum(match(*pixel(x, y)) for y in range(int(top * height), int(bottom * height)) for x in range(left, right))

    sky = lambda r, g, b: b > 65 and b > r + 20 and b > g + 8
    measures = {
        "cyan_consecutive_rows": (longest(video.CYAN), "<", 8),
        "orange_consecutive_rows": (longest(video.ORANGE), "<", 8),
        "left_sky_pixels": (count(12, 30, .21, .31, sky), ">", 180),
        "right_sky_pixels": (count(130, 148, .21, .31, sky), ">", 180),
        "lower_bright_pixels": (count(12, 148, .52, .94, lambda r, g, b: min(r, g, b) > 160), ">", 48),
    }
    checks = {key: {"measured": value, "rule": how, "threshold": threshold,
                    "met": value < threshold if how == "<" else value > threshold}
              for key, (value, how, threshold) in measures.items()}
    original_match = video.screen_matches(None, None, "audio", read_rgb=lambda _: raw)
    video.require(original_match == all(c["met"] for c in checks.values()), "diagnostic does not match the original predicate")
    return {"width": 160, "height": height, "original_match": original_match, "thresholds": checks}


def preserve_rejected_audio(temp, png, last_rgb, fixture):
    # Never write to the success directory or acknowledge the app marker here.
    sample = checked_file(png, REJECTED["audio-rejected.png"])
    video.require(sample.startswith(b"\x89PNG\r\n\x1a\n"), "native rejected frame is not a PNG")
    stats = audio_thresholds(last_rgb)
    video.require(not stats["original_match"], "not the rejected native audio frame")
    out = temp / "eh-ios-video-intel-rejected-audio"
    out.mkdir(exist_ok=False)
    (out / "audio-rejected.png").write_bytes(sample)
    (out / "stage.txt").write_text("fail-frame-audio\n", encoding="ascii")
    write_report(out / "imageio.json", {"run": identify_run(), "label": "audio", "disposition": "failed-not-preview",
                                     "png_sha256": hashlib.sha256(sample).hexdigest(), "imageio": stats})
    publish_digest(seal(out, "failed-native-intel-ios18-audio", REJECTED, fixture), output_name="rejected_manifest_sha256")


def write_report(path, record):
    with path.open("x", encoding="ascii") as output:
        output.write(json.dumps(record, sort_keys=True, indent=2) + "\n")


def diagnose_pixels(temp):
    folder = temp / "eh-ios-video-intel-rejected-audio"
    fixture = os.environ.get("EXPECTED_FIXTURE_MANIFEST", "")
    video.require(DIGEST.fullmatch(fixture), "missing linked synthetic input digest")
    hashes = verify(folder, "failed-native-intel-ios18-audio", REJECTED,
                    os.environ.get("EXPECTED_CAPTURE_MANIFEST", ""), fixture)
    video.require(checked_file(folder / "stage.txt", 1024) == b"fail-frame-audio\n", "not a failed audio marker")
    report = json.loads(checked_file(folder / "imageio.json", REJECTED["imageio.json"]), object_pairs_hook=unique_pairs)
    video.require(report["run"] == identify_run() and report["label"] == "audio" and
                  report["disposition"] == "failed-not-preview" and report["png_sha256"] == hashes["audio-rejected.png"] and
                  report["imageio"]["original_match"] is False, "not the exact rejected native sample")
    raw = video.decode(folder / "audio-rejected.png", "-frames:v", "1", "-vf", "scale=160:-2", "-pix_fmt", "rgb24", "-f", "rawvideo")
    report["ffmpeg"] = audio_thresholds(raw)
    info = temp / "eh-ios-video-intel-failed-audio-decoder-comparison.json"
    write_report(info, report)


def capture_with_deadline(device, data, output, scratch, label, expected, *, read_rgb, on_rejected_audio):
    """Observe one already-present Intel marker; never spend its Swift ACK window twice."""
    deadline = time.monotonic() + 26.0
    video.mark(output, "capture-" + label)
    marker = data / "tmp" / "qa-stage"

    def fail(reason):
        video.mark(output, f"fail-screenshot-{reason}-{label}")
        raise RuntimeError(f"native {label} screenshot {reason}") from None

    def budget(limit):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            fail("deadline")
        return min(limit, remaining)

    def current():
        budget(26.0)
        try:
            stage = checked_file(marker, 64)
        except (OSError, RuntimeError):
            fail("marker")
        if stage != label.encode("ascii"):
            fail("marker")
        budget(26.0)

    def sample_bytes(png):
        try:
            raw = checked_file(png, CAPTURES[label + ".png"])
        except (OSError, RuntimeError):
            fail("invalid-png")
        if not (raw.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR") and
                raw.endswith(b"\x00\x00\x00\x00IEND\xaeB\x60\x82")):
            fail("invalid-png")
        return raw

    for attempt in range(1, 5):
        time.sleep(budget(.45))
        current()
        png = scratch / f"{label}-read-{attempt}.png"
        if png.exists() or png.is_symlink():
            fail("stale")
        limit = budget(20.0)
        try:
            video.sim("io", device, "screenshot", png, timeout=limit)
        except (OSError, subprocess.SubprocessError):
            fail("read")
        current()
        raw = sample_bytes(png)
        limit = budget(8.0)
        try:
            # Read only; the unmodified pixel oracle sees the genuine screenshot.
            accepted = video.screen_matches(png, expected, label,
                                            read_rgb=lambda source: read_rgb(source, timeout=limit))
        except (OSError, RuntimeError, subprocess.SubprocessError):
            fail("decode")
        current()
        if not accepted:
            continue
        if sample_bytes(png) != raw:
            fail("changed-png")

        final = output / (label + ".png")
        created = False
        try:
            with final.open("xb") as image:
                created = True
                image.write(raw)
            current()
            (data / "tmp" / ("qa-ack-" + label)).touch(exist_ok=False)
        except (OSError, RuntimeError) as error:
            if created:
                final.unlink(missing_ok=True)
            if isinstance(error, OSError):
                fail("ack")
            raise
        return

    # As before, only four shape/color rejections can produce this diagnostic.
    video.mark(output, "fail-frame-" + label)
    if label == "audio":
        try:
            on_rejected_audio(png)
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            print("Could not preserve the rejected audio diagnostic: " + type(error).__name__, flush=True)
    raise RuntimeError("visible frame did not match marker")


def intel_capture(temp):
    out = temp / "eh-ios-video-intel-candidate"
    out.mkdir(exist_ok=False)
    video.mark(out, "require-intel-xcode-16-4-and-verify-transport")
    tools = subprocess.check_output(["xcodebuild", "-version"], text=True, timeout=30)
    sdk = subprocess.check_output(["xcrun", "--sdk", "iphonesimulator", "--show-sdk-version"], text=True, timeout=30)
    video.require(os.uname().machine == "x86_64" and tools.splitlines()[:1] == ["Xcode 16.4"] and
                  sdk.strip() == "18.5", "needs x86_64 Xcode 16.4 and simulator SDK 18.5")
    inputs = temp / "eh-ios-video-intel-inputs"
    fixture = os.environ.get("EXPECTED_FIXTURE_MANIFEST", "")
    hashes = verify(inputs, "verified-synthetic-fixtures", INPUTS, fixture)
    with tempfile.TemporaryDirectory(prefix="earhaven-video-intel-", dir=temp) as stage:
        scratch = Path(stage)
        for name, digest in hashes.items():
            target = scratch / name
            shutil.copyfile(inputs / name, target)
            video.require(hashlib.sha256(checked_file(target, INPUTS[name])).hexdigest() == digest,
                          "native scratch differs from the verified input")
        reader = scratch / "eh-ios-native-png-rgb24"
        video.mark(out, "build-and-calibrate-native-pixel-reader")
        subprocess.run(["xcrun", "swiftc", str(video.HERE / "ios_video_intel_rgb.swift"), "-o", str(reader)],
                       check=True, timeout=90)
        subprocess.run([str(reader), "--self-test"], check=True, timeout=8)
        last_rgb = b""

        def read_rgb(png, *, timeout):
            nonlocal last_rgb
            last_rgb = subprocess.check_output([str(reader), str(png)], timeout=timeout)
            return last_rgb

        def on_rejected_audio(png):
            preserve_rejected_audio(temp, png, last_rgb, fixture)

        capture_stage = partial(capture_with_deadline, read_rgb=read_rgb, on_rejected_audio=on_rejected_audio)
        with video.preflight_ios_18_phone(out) as device:
            video.prove(scratch, out, hashes=hashes, existing_phone=device, intel_build=True,
                        capture_observer=partial(video.observe, capture_stage=capture_stage))
    video.require((out / "stage.txt").read_text(encoding="utf-8").startswith("pass: iOS 18.5 baseline; "),
                  "native simulator stage never completed")
    publish_digest(seal(out, "native-intel-ios18-samples", CAPTURES, fixture))


def verify_pixels(temp):
    candidate = temp / "eh-ios-video-intel-candidate"
    fixture = os.environ.get("EXPECTED_FIXTURE_MANIFEST", "")
    video.require(DIGEST.fullmatch(fixture), "missing linked synthetic input digest")
    manifest = os.environ.get("EXPECTED_CAPTURE_MANIFEST", "")
    hashes = verify(candidate, "native-intel-ios18-samples", CAPTURES, manifest, fixture)
    video.require(checked_file(candidate / "stage.txt", 1024).startswith(b"pass: iOS 18.5 baseline; "),
                  "missing completed native result")
    for label, expected in video.SHOTS:
        video.require(video.screen_matches(candidate / (label + ".png"), expected, label),
                      f"independent FFmpeg check rejected native {label} PNG")
    final = temp / "eh-ios-video-intel-verified"
    final.mkdir(exist_ok=False)
    for name, digest in hashes.items():
        data = checked_file(candidate / name, CAPTURES[name])
        video.require(hashlib.sha256(data).hexdigest() == digest, "verified native original changed before delivery")
        with (final / name).open("xb") as output:
            output.write(data)
    (final / "screenshots.sha256").write_text("".join(f"{digest}  {name}\n" for name, digest in hashes.items()),
                                             encoding="ascii")
    publish_digest(seal(final, "independent-ffmpeg-verified-native-ios18", CAPTURES | {"screenshots.sha256": 1024}, fixture))


if __name__ == "__main__":
    phases = {"prepare": ("linux", prepare), "capture": ("darwin", intel_capture),
              "verify": ("linux", verify_pixels), "diagnose": ("linux", diagnose_pixels)}
    video.require(len(sys.argv) == 2 and sys.argv[1] in phases and os.environ.get("GITHUB_ACTIONS") == "true"
                  and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted", "requires the isolated hosted proof workflow")
    platform, run = phases[sys.argv[1]]
    video.require(sys.platform == platform, "wrong hosted phase platform")
    identify_run()
    run(Path(os.environ["RUNNER_TEMP"]).resolve(strict=True))
