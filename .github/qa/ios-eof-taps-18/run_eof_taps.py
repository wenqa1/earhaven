"""One opted-in XCUITest of the unchanged app, on an exact hosted simulator."""
from contextlib import ExitStack
import math
import json
import os
from pathlib import Path
import platform
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import wave

QA = Path(__file__).resolve().parent
sys.path.insert(0, str(QA.parent / "ios-queue-order"))
import run_queue_taps as queue
from run_queue_taps import ROOT, arm, git, intel, mark, phone, require

TREE = "a48158c246a2b6a244da3b7f8f528797b3284fca"
TEST_SHA = "308a69ef51f6ef6a42c151f832f1f717ce38041e41ae977d334e1ac27cbaa09a"
CASE = "VideoEOFTapsUITests/testVideoNaturallyContinuesToWAV"
MARKER = "[ios-eof-taps-18]"
WORKFLOW = ".github/workflows/rebuild-ios-eof-taps-18.yml"
INPUTS = "eh-ios-eof-taps-inputs"
KIND = "verified-synthetic-eof-taps-fixtures"
OUTPUT = "eh-ios-eof-taps-18"
FIXTURES = {"QA-Film.mp4": ("01 雨过杉林.mp4", 8 << 20), "QA-Long.wav": ("02 暮色回声.wav", 1 << 20)}
LIMITS = {name: limit for name, (_, limit) in FIXTURES.items()}
WAV = "QA-Long.wav"
FRAMES = {"EOF-Film": "01-video.png", "EOF-WAV": "02-wav-paused.png"}
STAGES = {"home", "film-route", "film-clock", "film-mid", "film-before-capture", "film-after-capture", "film-tail",
          "film-tail-route", "auto-wave-route", "wave-not-early", "wave-clock", "wave-advance", "pause-hittable",
          "pause-settled", "pause-nonzero", "pause-held", "wav-after-capture"}


def checkout():
    paths = ("rebuild/ios", "rebuild/ci", "rebuild/qa", ".github/qa", WORKFLOW)
    require(git(ROOT, "rev-parse", "HEAD").decode().strip() == intel.identify_run()["sha"] and
            git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == TREE and
            not git(ROOT, "status", "--porcelain", "--untracked-files=all", "--", *paths) and
            not git(ROOT, "ls-files", "--others", "--", *paths), "unbound app or test")


def hosted(mode):
    job, host, arch, system, cpu = {"prepare": ("fixtures", "Linux", "X64", "linux", "x86_64"),
                                     "native": ("taps", "macOS", "ARM64", "darwin", "arm64")}[mode]
    want = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": host,
            "RUNNER_ARCH": arch, "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
            "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": job}
    require(all(os.environ.get(k) == v for k, v in want.items()) and sys.platform == system and
            platform.machine() == cpu and ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve(), "wrong host")
    event = json.loads(intel.checked_file(Path(os.environ["GITHUB_EVENT_PATH"]), 1 << 20),
                       object_pairs_hook=intel.unique_pairs)
    require(event["after"] == event["head_commit"]["id"] == intel.identify_run()["sha"] and
            re.findall(r"\[(?:ios|android|ipad)-[^\]\n]+\]", event["head_commit"]["message"], re.I) == [MARKER],
            "expected isolated test opt-in")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents and temp not in ROOT.parents, "isolated scratch required")
    return temp


def prepare(temp):
    out = temp / INPUTS
    out.mkdir(exist_ok=False)
    with tempfile.TemporaryDirectory(dir=temp, prefix="synthetic-") as work:
        work = Path(work)
        digests = arm.video.prepare_fixtures(work, work)
        movie = "QA-Film.mp4"
        raw = intel.checked_file(work / movie, LIMITS[movie])
        require(phone.sha(raw) == digests[movie], "changed checked film")
        arm.write_new(out / movie, raw)
    # Extra gesture/AX time after EOF, not a change to the 48 s MP4 or to the product.
    queue.tone(out / WAV, 330, 22)
    with wave.open(str(out / WAV), "rb") as wav:
        require(wav.getparams()[:4] == (1, 2, 22050, 485100), "unexpected WAV")
    intel.publish_digest(intel.seal(out, KIND, LIMITS))


def clocks(row):
    names = ("filmFirst", "filmMid", "filmTail", "wavFirst", "wavAdvance", "paused", "held")
    require(set(row) == set(names) | {"waveUIWall", "tappedWall"}, "unexpected receipt shape")
    def number(v):
        return type(v) in (int, float) and math.isfinite(v)
    require(all(set(row[n]) == {"position", "wall"} and type(row[n]["position"]) is int and
                number(row[n]["wall"]) and row[n]["wall"] >= 0 for n in names) and
            all(number(row[n]) for n in ("waveUIWall", "tappedWall")), "incomplete or nonfinite clock")
    first, mid, tail, wav, advance, pause, hold = (row[n]["position"] for n in names)
    fw, mw, tw, ww, aw, pw, hw = (row[n]["wall"] for n in names)
    change, tap = row["waveUIWall"], row["tappedWall"]
    require(1 <= first <= 12 and 21 <= mid <= 32 and 42 <= tail <= 47 and
            first - 1 <= fw <= 17 and mid - first - 1.25 <= mw - fw and mw <= 42 and
            tail - mid - 1.25 <= tw - mw and tw <= 67 and tail - 1 <= tw < change and
            47.5 <= change <= 74, "wrong film timeline")
    require(1 <= wav <= 9 and change <= ww <= 77 and wav < advance <= 15 and
            .05 <= aw - ww <= 6 and advance - wav <= aw - ww + 2 and
            aw <= tap <= aw + 4 and tap <= pw <= tap + 7 and advance <= pause == hold < 21 and
            2.10 <= hw - pw <= 8, "wrong wave progress or pause")
    return row


def export(work, bundle, ident, device):
    at = work / "attachments"
    at.mkdir()
    phone.output("xcrun", "xcresulttool", "export", "attachments", "--test-id", ident,
                 "--path", str(bundle), "--output-path", str(at), timeout=45)
    receipt, = json.loads(intel.checked_file(at / "manifest.json", 256 << 10), object_pairs_hook=intel.unique_pairs)
    rows = receipt["attachments"]
    require(phone.recorded_case(receipt["testIdentifier"], CASE) and len(rows) == 3 and
            len({row["exportedFileName"] for row in rows}) == 3, "unexpected XCTest attachments")
    tag = r"EOF-Taps-Clock(?:_\d+_" + phone.UUID + r")?(?:\.json)?"
    timer, = [item for item in rows if re.fullmatch(tag, item.get("suggestedHumanReadableName", ""))]
    name = timer["exportedFileName"]
    require(timer["isAssociatedWithFailure"] is False and
            (not timer.get("deviceId") or timer["deviceId"].upper() == device) and
            re.fullmatch(r"[a-zA-Z0-9_.-]{1,160}\.json", name), "unbound playback clock")
    sample = clocks(json.loads(intel.checked_file(at / name, 2048), object_pairs_hook=intel.unique_pairs))
    images, pixels = {}, []
    for label, filename in FRAMES.items():
        frame, thumb = phone.allowed_png(at, CASE, label, device)
        images[filename] = intel.checked_file(frame, 16 << 20)
        pixels.append(thumb)
    lo, hi = 30 * phone.WIDTH, 127 * phone.WIDTH
    require(pixels[0][lo:hi] != pixels[1][lo:hi], "identical player frames")
    return sample, images


def installed(udid, built):
    value = Path(phone.sim("get_app_container", udid, phone.BUNDLE, "app", timeout=45))
    require(value.is_absolute() and udid in value.parts and value.name == "EarHaven.app" and
            value.resolve(strict=True) == value and arm.binaries(value) == built, "unbound installed binary")


def seed_and_test(work, data, udid, project, inputs, digests, binaries, record):
    mark(work, "seed")
    root = Path.home() / "Library/Developer/CoreSimulator/Devices" / udid / "data/Containers/Data/Application"
    library = data / "Library/Application Support/Audio"
    require(data.parent == root and re.fullmatch(phone.UUID, data.name) and data.resolve(strict=True) == data and
            not library.exists() and library.resolve(strict=False) == library, "not a fresh media folder")
    library.mkdir(parents=True)
    entries = {}
    with ExitStack() as stack:
        held = os.open(data, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        stack.callback(os.close, held)
        for name, (filename, cap) in FIXTURES.items():
            original = intel.checked_file(inputs / name, cap)
            require(phone.sha(original) == digests[name], "changed fixture")
            target = library / filename
            arm.write_new(target, original)
            fd = os.open(target, os.O_RDONLY | os.O_NOFOLLOW)
            stack.callback(os.close, fd)
            entries[filename] = fd, os.fstat(fd).st_mtime_ns, cap, digests[name]
        installed(udid, binaries)
        result = work / "EOF-Taps.xcresult"
        try:
            queue.xcode(work, project, "test-without-building", f"platform=iOS Simulator,id={udid}",
                        "-resultBundlePath", str(result), f"-only-testing:{phone.SUITE}/{CASE}")
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            log = work / "test-without-building.log"
            if log.is_file():
                with log.open("rb") as stream:
                    stream.seek(max(0, log.stat().st_size - 65536))
                    tags = set(re.findall(r"\[eof-tap:([a-z-]+)\]", stream.read().decode(errors="replace")))
                if len(tags) == 1 and tags <= STAGES:
                    mark(work, tags.pop())
            raise
        mark(work, "verify-test")
        ident = phone.verify_result(result, CASE, udid)
        installed(udid, binaries)
        mark(work, "verify-media")
        current = Path(phone.sim("get_app_container", udid, phone.BUNDLE, "data", timeout=45))
        require(current.parent == data.parent and re.fullmatch(phone.UUID, current.name) and
                current.resolve(strict=True) == current and os.path.samestat(os.fstat(held), current.lstat()) and
                (current == data or (not data.exists() and not data.is_symlink())), "replaced media container")
        copied = current / library.relative_to(data)
        require(copied.resolve(strict=True) == copied and {p.name for p in copied.iterdir()} == set(entries),
                "unexpected local media set")
        for filename, (fd, stamp, cap, digest) in entries.items():
            target = copied / filename
            meta = target.lstat()
            require(os.path.samestat(os.fstat(fd), meta) and meta.st_nlink == 1 and meta.st_mtime_ns == stamp and
                    phone.sha(intel.checked_file(target, cap)) == digest, "fixture was replaced or changed")
        record["sameMediaInodes"] = True
        mark(work, "export-exact-case")
        return export(work, result, ident, udid)


def native(temp, out, record):
    mark(out, "toolchain")
    arm.require_tools()
    inputs = temp / INPUTS
    digest = os.environ["EXPECTED_FIXTURE_MANIFEST"]
    media = intel.verify(inputs, KIND, LIMITS, digest)
    test = intel.checked_file(QA / "VideoEOFTapsUITests.swift", 12 << 10)
    require(phone.sha(test) == TEST_SHA, "unbound test source")
    with tempfile.TemporaryDirectory(dir=temp, prefix="eh-eof-tap-") as scratch:
        work = Path(scratch)
        try:
            mark(work, "stage-test-target")
            project = phone.stage_target(work)  # Git archive of unchanged app, only a test target is added.
            with (work / "QA" / phone.SOURCE).open("ab") as stream:
                stream.write(b"\n" + test)
            queue.xcode(work, project, "build-for-testing", "generic/platform=iOS Simulator")
            app = work / "derived/Build/Products/Debug-iphonesimulator/EarHaven.app"
            built = arm.binaries(app)
            arm.require_arm_slices(app, built)
            with queue.queue_phone(work, record) as device:
                with arm.lane.clean_install(device, app, work, None) as data:
                    timing, images = seed_and_test(work, data, device, project, inputs, media, built, record)
                    mark(work, "uninstall")
            checkout()
            require(record["cleanup"] == "confirmed-shutdown" and intel.verify(inputs, KIND, LIMITS, digest) == media,
                    "unverified cleanup or source drift")
        except Exception as error:
            phase = work / "stage.txt"
            which = phase.read_text().strip() if phase.is_file() else "preflight"
            mark(out, which if re.fullmatch(r"[a-z0-9-]{1,64}", which) else "unknown")
            raise
        record.update(scope="iOS 18.5 iPhone 16 Pro Max Simulator arm64, real taps, unchanged Debug app only",
                      case=CASE, appBinarySHA256=built, testSHA256=TEST_SHA, fixtureManifest=digest,
                      mediaSHA256=media, clock=timing, pngSHA256={n: phone.sha(raw) for n, raw in images.items()})
        ready = work / "verified"
        ready.mkdir()
        for filename, raw in images.items():
            arm.write_new(ready / filename, raw)
        arm.write_new(ready / "receipt.json", json.dumps(record, sort_keys=True, allow_nan=False).encode("ascii"))
        ready.rename(out / "verified")


def main(mode):
    temp = hosted(mode)
    checkout()
    if mode == "prepare":
        prepare(temp)
        checkout()
        return
    out = temp / OUTPUT
    out.mkdir(exist_ok=False)
    native(temp, out, {"run": intel.identify_run(), "tree": TREE})


if __name__ == "__main__":
    def interrupt(*_):
        raise InterruptedError()
    signal.signal(signal.SIGTERM, interrupt)
    try:
        main(sys.argv[1])
    except Exception as error:
        print("EOF taps not verified:", type(error).__name__, flush=True)
        sys.exit(1)
