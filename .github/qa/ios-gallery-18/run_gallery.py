"""Clean iOS 18.5 Settings gallery taps; no app seed or display overrides."""
import json
import os
from pathlib import Path
import platform
import re
import signal
import subprocess
import sys
import tempfile

QA = Path(__file__).resolve().parent
sys.path.insert(0, str(QA.parent / "ios-queue-order"))
import run_queue_taps as queue
from run_queue_taps import ROOT, arm, git, intel, mark, phone, require

APP_TREE = "a48158c246a2b6a244da3b7f8f528797b3284fca"
TEST_SHA = "b34d8cecba3319562377597a7434d6edf3377dd27d119ef9e747cf129d8df9b7"
CASE = "GalleryCatalogUITests/testSettingsGalleryPreviewApplyAndReset"
MARKER = "[ios-gallery-18]"
CAPTURES = {"Gallery-Default": "default.png", "Gallery-Applied": "applied.png"}
UI_STAGES = {"listen", "appearance", "settings-scroll", "entry", "default-catalog",
             "default-capture", "compact-preview", "gallery-back", "preview-cancel",
             "apply-ready", "applied-detail", "applied-catalog", "applied-capture", "settings-return",
             "disable-ready", "disable-choice", "disable-cancelled", "reset-ready", "reset-choice", "reset-confirmed"}


def hosted():
    expected = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                "RUNNER_OS": "macOS", "RUNNER_ARCH": "ARM64", "GITHUB_REPOSITORY": "wenqa1/earhaven",
                "GITHUB_EVENT_NAME": "push", "GITHUB_REF": "refs/heads/6.3achonggou",
                "GITHUB_JOB": "gallery-18", "DEVELOPER_DIR": phone.DEVELOPER}
    require(all(os.environ.get(k) == v for k, v in expected.items()) and sys.platform == "darwin"
            and platform.machine() == "arm64" and ROOT == Path(os.environ["GITHUB_WORKSPACE"]).resolve(),
            "requires isolated hosted branch")
    event = json.loads(intel.checked_file(Path(os.environ["GITHUB_EVENT_PATH"]), 1 << 20),
                       object_pairs_hook=intel.unique_pairs)
    require(event["after"] == event["head_commit"]["id"] == intel.identify_run()["sha"] and
            re.findall(r"\[(?:android|ios|ipad)-[^\]\n]+\]", event["head_commit"]["message"], re.I) == [MARKER],
            "wrong push")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents, "separate scratch required")
    return temp


def checkout():
    require(git(ROOT, "rev-parse", "HEAD").decode().strip() == intel.identify_run()["sha"] and
            git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE and
            not git(ROOT, "status", "--porcelain", "--untracked-files=all", "--",
                    "rebuild/ios", "rebuild/ci", "rebuild/qa", ".github/qa",
                    ".github/workflows/rebuild-ios-gallery-18.yml"), "unexpected checkout")


def failure_kinds(error):
    # Uninstall or shutdown in a finally block can mask an earlier error.
    # Preserve the bounded exception chain, never messages, commands or paths.
    allowed = {"CalledProcessError", "TimeoutExpired", "TimeoutError", "RuntimeError",
               "ValueError", "OSError", "FileNotFoundError", "InterruptedError"}
    chain = []
    while error is not None and len(chain) < 4:
        name = type(error).__name__
        chain.append(name if name in allowed else "OtherError")
        error = error.__context__
    return chain[::-1]


def export(work, bundle, case_id, device):
    at = work / "attachments"
    at.mkdir()
    phone.output("xcrun", "xcresulttool", "export", "attachments", "--test-id", case_id,
                 "--path", str(bundle), "--output-path", str(at), timeout=45)
    receipt, = json.loads(intel.checked_file(at / "manifest.json", 256 << 10),
                           object_pairs_hook=intel.unique_pairs)
    rows = receipt["attachments"]
    require(phone.recorded_case(receipt["testIdentifier"], CASE) and len(rows) == len(CAPTURES) and
            len({row["exportedFileName"] for row in rows}) == len(CAPTURES), "unexpected attachments")
    frames, reduced = {}, []
    for label, name in CAPTURES.items():
        file, pixels = phone.allowed_png(at, CASE, label, device)
        frames[name] = intel.checked_file(file, 8 << 20)
        reduced.append(pixels)
    start, end = 30 * phone.WIDTH, 127 * phone.WIDTH  # Not the OS clock, home indicator, or page header.
    require(sum(abs(a - b) >= 20 for a, b in zip(reduced[0][start:end], reduced[1][start:end])) >= 12,
            "stale gallery captures")
    return frames


def native(work, info):
    mark(work, "checkout")
    checkout()
    arm.require_tools()
    test = intel.checked_file(QA / "GalleryCatalogUITests.swift", 8192)
    require(phone.sha(test) == TEST_SHA, "unexpected gallery test")
    # The exact app tree is archived unchanged. Only the temporary UI test target is extended.
    project = phone.stage_target(work)
    with (work / "QA" / phone.SOURCE).open("ab") as stream:
        stream.write(b"\n" + test)
    queue.xcode(work, project, "build-for-testing", "generic/platform=iOS Simulator")
    app = work / "derived/Build/Products/Debug-iphonesimulator/EarHaven.app"
    hashes = arm.binaries(app)
    arm.require_arm_slices(app, hashes)
    with queue.queue_phone(work, info) as device:
        # A runner trait or simctl output is not the app window's Dynamic Type.
        # Test all three live rows as rendered; make no font-size claim.
        with arm.lane.clean_install(device, app, work, None):
            bundle = work / "Gallery.xcresult"
            try:
                queue.xcode(work, project, "test-without-building", f"platform=iOS Simulator,id={device}",
                            "-resultBundlePath", str(bundle), f"-only-testing:{phone.SUITE}/{CASE}")
            except subprocess.CalledProcessError:
                log = work / "test-without-building.log"
                with log.open("rb") as stream:
                    stream.seek(max(0, log.stat().st_size - 65536))
                    tags = set(re.findall(r"\[gallery-tap:([a-z-]+)\]", stream.read().decode(errors="replace")))
                if len(tags) == 1 and tags <= UI_STAGES:
                    mark(work, tags.pop())
                raise
            mark(work, "verify-test-and-app")
            ident = phone.verify_result(bundle, CASE, device)
            installed = Path(phone.sim("get_app_container", device, phone.BUNDLE, "app"))
            require(device in installed.parts and installed.name == app.name and
                    installed.resolve(strict=True) == installed and arm.binaries(installed) == hashes,
                    "app bytes changed")
            mark(work, "extract-originals")
            frames = export(work, bundle, ident, device)
            mark(work, "uninstall")
        info["appUninstalled"] = True
    require(info["cleanup"] == "confirmed-shutdown", "simulator cleanup not confirmed")
    checkout()
    info.update(appBinarySHA256=hashes, verifiedCase=CASE)
    return frames


def main():
    temp = hosted()
    out = temp / "earhaven-gallery-18"
    out.mkdir(mode=0o700)
    info = dict(scope="empty-library, live Settings gallery taps only", simulator="iPhone 16 Pro Max iOS 18.5 ARM64",
                dynamicType="unverified; no size override", run=intel.identify_run(), tree=APP_TREE, testSHA256=TEST_SHA,
                cleanup="not-started")

    def interrupt(*_):
        raise InterruptedError

    signal.signal(signal.SIGINT, interrupt)
    signal.signal(signal.SIGTERM, interrupt)
    with tempfile.TemporaryDirectory(dir=temp, prefix="eh-gallery-18-") as td:
        work = Path(td)
        try:
            frames = native(work, info)
            verified = work / "verified"
            verified.mkdir()
            for name, raw in frames.items():
                (verified / name).write_bytes(raw)
            info.update(result="passed", stage="complete", images={name: phone.sha(raw) for name, raw in frames.items()})
            proof = dict(info, checkedResetFlow=True)
            (verified / "receipt.json").write_text(json.dumps(proof, sort_keys=True) + "\n", encoding="ascii")
            verified.rename(out / "verified")
        except Exception as error:
            phase = work / "stage.txt"
            value = phase.read_text().strip() if phase.is_file() else "preflight"
            kinds = failure_kinds(error)
            info.update(result="not-passed", stage=value if re.fullmatch("[a-z0-9-]{1,64}", value) else "unknown",
                        error=kinds[-1], errorsOldestFirst=kinds)
            (out / "failure.json").write_text(json.dumps(info, sort_keys=True) + "\n", encoding="ascii")
            print("Gallery test did not pass:", info["stage"], info["error"], flush=True)
            return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
