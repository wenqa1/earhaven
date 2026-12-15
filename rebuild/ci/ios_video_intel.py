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

import ios_local_video_smoke as video

INPUTS = {"QA-Film.mp4": 8 << 20, "QA-Mute.mp4": 8 << 20, "QA-Audio.wav": 1 << 20}
CAPTURES = {label + ".png": 16 << 20 for label, _ in video.SHOTS} | {"stage.txt": 1024}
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


def publish_digest(value):
    video.require(DIGEST.fullmatch(value), "could not publish proof digest")
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="ascii") as output:
        output.write("manifest_sha256=" + value + "\n")


def prepare(temp):
    folder = temp / "eh-ios-video-intel-inputs"
    folder.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(prefix="earhaven-fixture-stage-", dir=temp) as status:
        media_digests = video.prepare_fixtures(folder, Path(status))
    video.require(media_digests == {name: entry["sha256"] for name, entry in members(folder, INPUTS).items()},
                  "checked fixture digests changed")
    publish_digest(seal(folder, "verified-synthetic-fixtures", INPUTS))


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
        read_rgb = lambda png: subprocess.check_output([str(reader), str(png)], timeout=8)
        with video.preflight_ios_18_phone(out) as device:
            video.prove(scratch, out, hashes=hashes, existing_phone=device, intel_build=True,
                        capture_observer=partial(video.observe, read_rgb=read_rgb))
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
    phases = {"prepare": ("linux", prepare), "capture": ("darwin", intel_capture), "verify": ("linux", verify_pixels)}
    video.require(len(sys.argv) == 2 and sys.argv[1] in phases and os.environ.get("GITHUB_ACTIONS") == "true"
                  and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted", "requires the isolated hosted proof workflow")
    platform, run = phases[sys.argv[1]]
    video.require(sys.platform == platform, "wrong hosted phase platform")
    identify_run()
    run(Path(os.environ["RUNNER_TEMP"]).resolve(strict=True))
