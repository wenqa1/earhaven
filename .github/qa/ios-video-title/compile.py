"""Compile the disposable iOS title-test bundle without booting any simulator."""
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
import tempfile

import scene_probe

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(HERE.parent / "ios-empty-player"))
import run_empty_player_test as template

APP_TREE = "0b33a8ed71e365cdaceddec2640ac5ad9a576d94"
MARKER = "[ios-video-title-compile]"
XCODE = "/Applications/Xcode_16.4.app/Contents/Developer"


def require(condition):
    if not condition:
        raise ValueError("title build invariant")


def checkout(head):
    require(template.template.git(ROOT, "rev-parse", "HEAD").decode().strip() == head)
    require(template.template.git(ROOT, "rev-parse", "HEAD:rebuild/ios").decode().strip() == APP_TREE)
    require(not template.template.git(
        ROOT, "status", "--porcelain", "--untracked-files=all", "--", "rebuild/ios", "rebuild/ci",
        ".github/qa/ios-empty-player", ".github/qa/ios-files-cancel", ".github/qa/ios-video-title",
        ".github/workflows/rebuild-ios-video-title-compile.yml"))


def main():
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "macOS",
        "RUNNER_ARCH": "ARM64", "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_EVENT_NAME": "push",
        "GITHUB_REF": "refs/heads/6.3achonggou", "GITHUB_JOB": "title-test-build", "DEVELOPER_DIR": XCODE,
    }
    require(all(os.environ.get(k) == v for k, v in expected.items()))
    require(platform.system() == "Darwin" and platform.machine() == "arm64")
    require(Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True) == ROOT)
    head, attempt = os.environ["GITHUB_SHA"], os.environ["GITHUB_RUN_ATTEMPT"]
    require(re.fullmatch("[a-f0-9]{40}", head) and attempt == "1")
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    require(head == event["after"] == event["head_commit"]["id"])
    scene = scene_probe.requested(event["head_commit"]["message"])
    flags = set(re.findall(r"\[(?:ios|android|ipad)-[a-z0-9-]+\]", event["head_commit"]["message"], re.I))
    require(flags == {MARKER})
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    require(ROOT != temp and ROOT not in temp.parents)
    evidence = temp / "eh-title-compile"
    evidence.mkdir(mode=0o700)
    source = HERE / "MovieTitleUITests.swift"
    code = source.read_bytes()
    stage = "checkout"
    receipt = {
        "sha": head, "run_id": os.environ["GITHUB_RUN_ID"], "attempt": 1,
        "ios_tree": APP_TREE, "test_sha256": hashlib.sha256(code).hexdigest(),
        "runtime_tested": False, "screenshots": False, "device_booted": False,
    }
    try:
        checkout(head)
        require(not source.is_symlink() and 0 < len(code) <= 16384)
        stage = "xcode"
        require(template.output("xcrun", "xcodebuild", "-version") == "Xcode 16.4\nBuild version 16F6")
        with tempfile.TemporaryDirectory(prefix="eh-title-compile-", dir=temp) as work:
            work = Path(work)
            stage = "stage-test"
            project = template.stage_target(work)
            if scene:
                code = scene_probe.stage(work, code, receipt)
            (work / "QA" / template.SOURCE).write_bytes(code)
            stage = "build-for-testing"
            command = ["xcrun", "xcodebuild", "-project", str(project), "-scheme", template.SUITE,
                       "-configuration", "Debug", "-destination", "generic/platform=iOS Simulator",
                       "-parallel-testing-enabled", "NO", "-jobs", "2", "-derivedDataPath", str(work / "derived"),
                       "ARCHS=arm64", "CODE_SIGNING_ALLOWED=NO", "build-for-testing"]
            with (work / "build.log").open("xb") as stream:
                process = subprocess.Popen(command, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True)
                try:
                    result = process.wait(timeout=600)
                except (subprocess.TimeoutExpired, KeyboardInterrupt, InterruptedError):
                    template.stop_build_group(process)
                    raise
            if result:
                with (work / "build.log").open("rb") as stream:
                    stream.seek(max(0, stream.seek(0, 2) - (1 << 20)))
                    tail = stream.read()
                # Only permit fixed-source line numbers: no paths, log text or build settings leave the runner.
                for number in sorted(set(re.findall(rb"(?:EmptyPlayerUITests|ListeningRoom|EarHavenApp)\.swift:(\d{1,4}):\d{1,4}: error:", tail)))[:10]:
                    print("Title build diagnostic line " + number.decode("ascii"), flush=True)
                raise RuntimeError("Xcode did not build the test bundle")
            stage = "verify-test-binary"
            build = work / "derived/Build/Products"
            test, = list(build.glob("**/" + template.SUITE + ".xctest/" + template.SUITE))
            require(test.is_file() and not test.is_symlink() and template.output("xcrun", "lipo", "-archs", str(test)) == "arm64")
            if scene:
                stage = "verify-scene-binaries"
                scene_probe.confirm_build(build, test, template.output)
                receipt["scene_binaries_verified"] = True
            checkout(head)
        stage = "compile-only-pass"
    finally:
        receipt["stage"] = stage
        (evidence / "compile.json").write_text(json.dumps(receipt, sort_keys=True) + "\n", encoding="ascii")
        print("iOS title verification stage: " + stage, flush=True)


if __name__ == "__main__":
    main()
