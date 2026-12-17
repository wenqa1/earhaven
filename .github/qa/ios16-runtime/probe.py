"""Exact-runtime preflight. This entry point never launches an app. Only the separate
release_smoke.py job supplies a Release probe, under a distinct, checked push marker.
"""
import json
import os
import platform
import re
import shutil
import signal
import stat
import subprocess
import tempfile
import time
import uuid
from pathlib import Path

RUNTIME = "com.apple.CoreSimulator.SimRuntime.iOS-16-0"
MODEL = "com.apple.CoreSimulator.SimDeviceType.iPhone-14"
XCODE = "/Applications/Xcode_16.1.app/Contents/Developer"
CATALOG_BYTES = 6_280_680_540
WORKFLOW = ".github/workflows/rebuild-ios16-runtime-preflight.yml"
SCRIPT = ".github/qa/ios16-runtime/probe.py"
UUID = re.compile(r"[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}")


class Blocked(RuntimeError):
    pass


def require(ok, reason):
    if not ok:
        raise Blocked(reason)


def command(args, timeout):
    # No stdin, child process lifetime bounded; its raw output never goes in a receipt.
    with tempfile.TemporaryFile() as log:
        with subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=log,
                              stderr=subprocess.DEVNULL, start_new_session=True) as proc:
            try:
                code = proc.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                proc.wait(timeout=10)
                raise Blocked("timeout") from None
            require(code == 0, "command-failed")
        require(log.tell() <= 2_000_000, "command-output-oversize")
        log.seek(0)
        return log.read()


def sim(*args, timeout=35):
    return command(["xcrun", "simctl", *args], timeout)


def runtime_state(raw):
    matches = [r for r in json.loads(raw)["runtimes"] if r.get("identifier") == RUNTIME]
    if not matches:
        return "missing"
    require(len(matches) == 1, "runtime-ambiguous")
    r = matches[0]
    require(r.get("version") == "16.0" and r.get("buildversion") == "20A360", "runtime-version-mismatch")
    require(r.get("isAvailable") is True, "runtime-unavailable")
    return "exact"


def inventory(raw):
    result = {}
    for runtime, devices in json.loads(raw)["devices"].items():
        for d in devices:
            key = d["udid"].upper()
            require(UUID.fullmatch(key) and key not in result, "device-inventory-ambiguous")
            result[key] = (runtime, d.get("deviceTypeIdentifier"), d.get("name"), d.get("state"))
    return result


def run(root, receipt, release=None):
    stage = "host"
    toolchain = release.xcode if release else XCODE
    toolchain_version = release.version if release else [b"Xcode 16.1", b"Build version 16B40"]
    marker = release.marker if release else "[ios-16-runtime-only]"
    paths_allowed = [SCRIPT, WORKFLOW] + (release.paths if release else [])
    name = "EarHaven-runtime-" + uuid.uuid4().hex
    original = None
    try:
        for key, expected in {
            "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
            "RUNNER_OS": "macOS", "RUNNER_ARCH": "ARM64", "DEVELOPER_DIR": toolchain,
            "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
            "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_RUN_ATTEMPT": "1",
        }.items():
            require(os.environ.get(key) == expected, "not-approved-runner")
        require(platform.system() == "Darwin" and platform.machine() == "arm64", "wrong-host-architecture")
        mac = command(["sw_vers", "-productVersion"], 10).decode().strip()
        require(re.fullmatch(r"15\.\d{1,2}(?:\.\d{1,2})?", mac), "wrong-host-os")
        require(command(["xcrun", "xcodebuild", "-version"], 30).splitlines() == toolchain_version, "wrong-xcode")
        require(command(["git", "rev-parse", "HEAD"], 10).strip().decode() == receipt["commit"], "wrong-checkout")
        require(command(["git", "rev-list", "--parents", "-n", "1", "HEAD"], 10).strip().count(b" ") == 1,
                "not-single-parent")
        message = command(["git", "log", "-1", "--format=%B"], 10).decode()
        require(re.findall(r"\[(?:android|ios|ipad)-[a-z0-9-]+\]", message.lower()) == [marker],
                "mixed-or-missing-ci-marker")
        paths = command(["git", "diff-tree", "--no-commit-id", "--name-only", "-r", "HEAD"], 10).decode().splitlines()
        require(sorted(paths) == sorted(paths_allowed), "not-isolated-change")
        receipt.update(host_os=mac, host_arch="arm64", xcode="16.4 (16F6)" if release else "16.1 (16B40)")
        if release:
            stage = "source"
            release.verify_source(receipt)

        stage = "runtime-list"
        # The first CoreSimulator inventory can cold-start the service. One bounded
        # read, not a retry or a switch to the bundled, newer runtime.
        kind = runtime_state(sim("list", "runtimes", "--json", timeout=180))
        if kind == "missing":
            stage = "disk-space"
            free = min(shutil.disk_usage(root).free, shutil.disk_usage("/Library/Developer").free)
            receipt["free_bytes"] = free
            require(free >= 12 * 1024**3, "insufficient-storage")
            with tempfile.TemporaryDirectory(prefix="eh-approved-apple-runtime-", dir=root) as folder:
                stage = "apple-download"
                # Ask Apple by OS version; never trust the export name as proof.
                command(["xcrun", "xcodebuild", "-downloadPlatform", "iOS",
                         "-exportPath", folder, "-buildVersion", "16.0"], 900)
                stage = "apple-image"
                images = list(Path(folder).glob("*.dmg"))
                require(len(images) == 1, "apple-image-not-unique")
                info = images[0].lstat()
                require(stat.S_ISREG(info.st_mode) and info.st_size == CATALOG_BYTES, "apple-image-shape-mismatch")
                receipt["image_bytes"] = info.st_size
                stage = "apple-import"
                if runtime_state(sim("list", "runtimes", "--json", timeout=90)) == "missing":
                    command(["xcrun", "xcodebuild", "-importPlatform", str(images[0])], 300)
            stage = "verify-installed-runtime"
            require(runtime_state(sim("list", "runtimes", "--json", timeout=180)) == "exact", "runtime-not-installed")
            receipt["runtime_source"] = "official-apple-download"
        else:
            receipt["runtime_source"] = "already-present-exact-runtime"
        receipt["runtime"] = "iOS 16.0 (20A360)"

        stage = "create"
        original = inventory(sim("list", "devices", "--json"))
        key = sim("create", name, MODEL, RUNTIME).decode().strip().upper()
        require(UUID.fullmatch(key) and key not in original, "device-id-not-new")
        fresh = inventory(sim("list", "devices", "--json"))
        require(fresh.get(key) == (RUNTIME, MODEL, name, "Shutdown"), "wrong-created-device")

        stage = "boot"
        sim("bootstatus", key, "-b", timeout=345)
        stage = "confirm"
        require(inventory(sim("list", "devices", "--json")).get(key) == (RUNTIME, MODEL, name, "Booted"),
                "booted-state-unconfirmed")
        springboard = sim("spawn", key, "launchctl", "list", "com.apple.SpringBoard", timeout=45)
        require(re.search(rb'(?m)^\s*"PID"\s*=\s*[1-9][0-9]*;?\s*$', springboard),
                "springboard-not-confirmed")
        receipt.update(stage="booted-exact-runtime", springboard_pid_confirmed=True)
        if release:
            stage = "release-smoke"
            release.exercise(root, key, receipt)
            receipt.update(stage="verified-release-home")
    except (Blocked, OSError, ValueError, TypeError, KeyError, AttributeError, subprocess.SubprocessError) as exc:
        receipt.update(stage=stage, reason=str(exc) if type(exc) is Blocked else "stage-unobservable")
    finally:
        receipt["cleanup"] = "not-created"
        if original is not None:
            receipt["cleanup"] = "unconfirmed"
            try:
                latest = inventory(sim("list", "devices", "--json"))
                owned = [key for key, d in latest.items() if key not in original and d[:3] == (RUNTIME, MODEL, name)]
                require(len(owned) <= 1, "ambiguous-owned-device")
                for key in owned:
                    if latest[key][3] != "Shutdown":
                        try:
                            sim("shutdown", key, timeout=30)
                        except Blocked:
                            pass
                    sim("delete", key, timeout=35)
                after = inventory(sim("list", "devices", "--json"))
                require(set(original) <= set(after) and not any(d[2] == name for d in after.values()), "cleanup-unconfirmed")
                receipt["cleanup"] = "verified-removed-or-not-created"
            except (Blocked, OSError, ValueError, TypeError, KeyError, subprocess.SubprocessError):
                pass
        expected_stage = "verified-release-home" if release else "booted-exact-runtime"
        if receipt["stage"] == expected_stage and receipt["cleanup"] == "verified-removed-or-not-created":
            receipt["result"] = "PASS_RELEASE_HOME_SIMULATOR_ONLY" if release else "PASS_ENVIRONMENT_ONLY"


def main(release=None):
    start = time.monotonic()
    commit, run_id = os.environ.get("GITHUB_SHA", ""), os.environ.get("GITHUB_RUN_ID", "")
    root = Path(os.environ.get("RUNNER_TEMP", "/nonexistent"))
    require(re.fullmatch(r"[a-f0-9]{40}", commit) and re.fullmatch(r"[1-9]\d{0,14}", run_id)
            and root.is_dir() and not root.is_symlink(), "invalid-receipt-target")
    receipt = {"result": "BLOCKED", "commit": commit, "run_id": run_id, "attempt": 1,
               "scope": "Simulator environment only; no app, device, hardware, release or signing evidence."}
    if release:
        receipt["scope"] = "Unsigned Release simulator first and cold home only; no device, audio, signing or publication."
    run(root, receipt, release)
    receipt["elapsed_seconds"] = int(time.monotonic() - start)
    data = json.dumps(receipt, sort_keys=True) + "\n"
    require(len(data) <= 8192, "receipt-oversize")
    with (root / "eh-ios16-runtime-result.json").open("x", encoding="ascii") as f:
        f.write(data)
    print(receipt["result"], receipt["stage"])
    expected = "PASS_RELEASE_HOME_SIMULATOR_ONLY" if release else "PASS_ENVIRONMENT_ONLY"
    return 0 if receipt["result"] == expected else 1


if __name__ == "__main__":
    raise SystemExit(main())
