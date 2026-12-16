"""Real Android 10 DocumentsUI and player, only on this workflow's disposable AVD."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "rebuild/ci"))
from android_adaptive_smoke import APP, BOUNDS, appearance_frame, tone
from android_api29_locale_smoke import NO_CRASH, crash_summary, process_pid, system_locale, wait_pid
from android_editorial_preview import distinct_home_and_player, native_pixels
from android_saved_video_smoke import assert_continuity, clock

SERIAL = "emulator-5560"
DOCS = {"com.android.documentsui", "com.google.android.documentsui"}
TRACKS = {"Moonrise": 90, "Undertow": 120}
FILES = tuple(title + ".wav" for title in TRACKS)
REPORT = {"Import results", "Added: 2 · Already in library: 0 · Failed: 0", "Done"}
LIBRARY = {"2 tracks", "Search library", *TRACKS}
NOT_IDLE = {"Pause", "Open player", "Player options", "Minimize to library", "Restore queue", "Session only"}
APK = ROOT / "rebuild/android/app/build/outputs/apk/debug/app-debug.apk"


def require(value):
    if not value:
        raise RuntimeError("Observation did not match the API 29 gate")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def adb(*args, timeout=25):
    return subprocess.check_output(["adb", "-s", SERIAL, *args], stderr=subprocess.PIPE, timeout=timeout)


def sh(*args):
    return adb("shell", *args)


def probe(*args):
    return adb("shell", *args, timeout=3)


def preflight():
    env = os.environ
    require(env.get("RUNNER_ENVIRONMENT") == "github-hosted" and env.get("GITHUB_EVENT_NAME") == "push"
            and env.get("GITHUB_REPOSITORY") == "wenqa1/earhaven"
            and env.get("GITHUB_REF") == "refs/heads/6.3achonggou")
    commit, run, attempt = (env[k] for k in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT"))
    require(re.fullmatch("[0-9a-f]{40}", commit) and all(re.fullmatch("[1-9][0-9]{0,19}", s) for s in (run, attempt)))
    require(subprocess.check_output(["git", "rev-parse", "HEAD"]).strip() == commit.encode())
    require(adb("emu", "avd", "name").splitlines()[0].strip() == f"eh-import29-{run}-{attempt}".encode())
    for name, expected in (("ro.build.version.sdk", b"29"), ("ro.product.cpu.abi", b"x86_64"),
                           ("ro.kernel.qemu", b"1"), ("sys.boot_completed", b"1")):
        require(sh("getprop", name).strip() == expected)
    require(not sh("pm", "list", "packages", APP).strip())
    system_locale(sh)
    return {"commit": commit, "run": run, "attempt": attempt, "api": 29, "abi": "x86_64",
            "apk_sha256": sha(APK.read_bytes())}


def launch(old=None):
    if old is not None:
        require(process_pid(probe) == old)
        sh("am", "force-stop", APP)
        wait_pid(probe, old, stopped=True)
    require(process_pid(probe) is None)
    result = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
    require(re.findall(rb"(?m)^Status: ([^\r\n]+)\r?$", result) == [b"ok"] and not re.search(rb"Error:|Exception", result))
    current, _ = wait_pid(probe, old)
    require(crash_summary(probe)[0] == NO_CRASH)
    return current


def foreground(pkg, *, picker=False):
    rows = sh("dumpsys", "activity", "activities").splitlines()
    component = rb"(?:^|\s)" + re.escape(pkg.encode()) + rb"/"
    require(any(re.search(rb"(?:topResumedActivity|mResumedActivity)\b", row)
                and re.search(component, row) for row in rows))
    if picker:
        require(pkg in DOCS and any(re.search(rb"\bact=android\.intent\.action\.OPEN_DOCUMENT(?=\s|})", row)
                                    and b"cmp=" + pkg.encode() + b"/" in row for row in rows))


def snapshot():
    # On Android 10, use a unique guest-only file; never attach XML or dump logs.
    path = "/data/local/tmp/eh29-" + str(time.monotonic_ns()) + ".xml"
    try:
        reply = sh("uiautomator", "dump", path)
        if b"dumped" not in reply.lower():
            return []
        raw = adb("exec-out", "cat", path)
        require(0 < len(raw) <= 262144 and b"<!" not in raw)
        return list(ET.fromstring(raw).iter("node"))
    finally:
        sh("rm", "-f", path)


def labels(nodes, pkg=APP):
    return {node.get(k) for node in nodes if node.get("package") == pkg
            for k in ("text", "content-desc") if node.get(k)}


def idle(items):
    return not (items & NOT_IDLE or any("session only" in item.lower() for item in items))


def wait(test, *, quiet=True, seconds=35):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        nodes = snapshot()
        if quiet:
            require(idle(labels(nodes)))
        if nodes and test(nodes):
            return nodes
        time.sleep(.35)
    raise TimeoutError("Required UI did not appear")


def tap(nodes, label, pkg=APP, *, hold=False, bottom=False):
    targets = []
    for n in nodes:
        if n.get("package") != pkg or label not in (n.get("text"), n.get("content-desc")):
            continue
        if n.get("enabled") != "true" or not (match := BOUNDS.fullmatch(n.get("bounds", ""))):
            continue
        l, t, r, b = map(int, match.groups())
        if 0 <= l < r <= 540 and 0 <= t < b <= 1200 and (not bottom or t >= 860):
            targets.append((str((l + r) // 2), str((t + b) // 2)))
    require(len(targets) == 1)
    xy = targets[0]
    if hold:
        sh("input", "swipe", *xy, *xy, "900")
    else:
        sh("input", "tap", *xy)


def stage_samples():
    hashes = {}
    directory = "/sdcard/Download/"
    sh("mkdir", "-p", directory)
    require(not set(FILES).intersection(sh("ls", "-A", directory).decode().splitlines()))
    with tempfile.TemporaryDirectory() as tmp:
        for name, pitch, duration in zip(FILES, (330, 440), TRACKS.values()):
            path = Path(tmp) / name
            tone(path, pitch, duration)
            hashes[name] = sha(path.read_bytes())
            adb("push", str(path), directory + name)
            sh("am", "broadcast", "--user", "current", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
               "-d", "file:///storage/emulated/0/Download/" + name)
    check_sources(hashes)
    return hashes


def check_sources(hashes):
    require(set(hashes) == set(FILES) and len(set(hashes.values())) == 2)
    for name in FILES:
        require(sh("sha256sum", "/sdcard/Download/" + name).split()[0] == hashes[name].encode())


def pick_pair(mark):
    tap(wait(lambda n: {"No audio added yet", "Add audio"} <= labels(n)), "Add audio")
    tap(wait(lambda n: "Choose files" in labels(n)), "Choose files")
    mark("confirm-document-provider")
    tree = wait(lambda n: any(labels(n, pkg) for pkg in DOCS))
    pkg, = [pkg for pkg in DOCS if labels(tree, pkg)]
    foreground(pkg, picker=True)

    def documents(test, *, seconds=35):
        return wait(lambda n: test(labels(n, pkg)), seconds=seconds)

    def both(items):
        return set(FILES) <= items

    def open_root(name):
        drawer = documents(lambda items: "Show roots" in items or "Open from" in items)
        if "Open from" not in labels(drawer, pkg):
            tap(drawer, "Show roots", pkg)
        tap(documents(lambda items: {"Open from", name} <= items), name, pkg)

    mark("locate-both-wavs")
    if not both(labels(tree, pkg)):
        open_root("Downloads")
    try:
        tree = documents(both, seconds=15)
    except TimeoutError:
        # Some Android 10 Downloads providers omit files copied outside DownloadManager.
        # Stay in the actual picker, using only its own advertised local storage root.
        mark("local-download-folder")
        model = sh("getprop", "ro.product.model").decode().strip()
        require(model and len(model) <= 120)
        open_root(model)
        tap(documents(lambda items: "Download" in items), "Download", pkg)
        tree = documents(both)
    mark("select-first-wav")
    tap(tree, FILES[0], pkg, hold=True)
    tree = documents(lambda items: both(items) and bool(items & {"1 selected", "1 item selected", "1 file selected"}))
    mark("select-second-wav")
    tap(tree, FILES[1], pkg)
    tree = documents(lambda items: both(items) and bool(items & {"2 selected", "2 items selected", "2 files selected"}))
    action, = labels(tree, pkg) & {"Select", "SELECT", "Open", "OPEN"}
    foreground(pkg, picker=True)
    mark("confirm-batch")
    tap(tree, action, pkg)
    report = wait(lambda n: REPORT <= labels(n))
    foreground(APP)
    mark("idle-imported-library")
    tap(report, "Done")
    wait(lambda n: LIBRARY <= labels(n) and "Import results" not in labels(n))


def player(nodes, title, playing):
    items = labels(nodes)
    state = ("Pause", "Play") if playing else ("Play", "Pause")
    return ({title, "Playback position", "Player options", "Minimize to library", state[0]} <= items
            and not items.intersection({state[1], "Library", "Settings", "Listen"})
            and (playing or "Paused" in items)
            and clock(nodes, TRACKS[title]) >= 0)


def play_and_pause(tree):
    # One explicit tap on a retained Library row, never another picker or an app-private hook.
    title = next(iter(TRACKS))
    start = time.monotonic()
    tap(tree, title)
    first = wait(lambda n: player(n, title, True), quiet=False)
    a = (clock(first, TRACKS[title]), start, time.monotonic())
    require(a[0] <= a[2] - start + 2)
    second = wait(lambda n: player(n, title, True) and clock(n, TRACKS[title]) >= a[0] + 2, quiet=False)
    b = (clock(second, TRACKS[title]), a[2], time.monotonic())
    assert_continuity(a, b)
    tap(second, "Pause")
    parked = wait(lambda n: player(n, title, False), quiet=False)
    position = clock(parked, TRACKS[title])
    require(b[0] <= position <= b[0] + (time.monotonic() - b[1]) + 2)
    return title, [a[0], b[0], position]


def picture(out, filename):
    foreground(APP)
    path = out / filename
    path.write_bytes(adb("exec-out", "screencap", "-p"))
    foreground(APP)
    return native_pixels(path, appearance_frame)


def run(out, mark):
    mark("isolated-target")
    receipt = preflight()
    mark("install-and-stage")
    sh("svc", "wifi", "disable")
    sh("svc", "data", "disable")
    sh("input", "keyevent", "82")
    sh("settings", "put", "system", "screen_off_timeout", "600000")
    sh("wm", "density", "160")
    require(sh("wm", "size").strip() == b"Physical size: 540x1200")
    require(b"Success" in adb("install", "-t", str(APK), timeout=90))
    hashes = stage_samples()
    mark("first-launch")
    old = launch()
    tab = wait(lambda n: {"Open audio", "Open MP4 video", "Library"} <= labels(n) and "Play" not in labels(n))
    tap(tab, "Library", bottom=True)
    mark("documentsui-batch")
    pick_pair(mark)
    mark("cold-reopen")
    current = launch(old)
    tab = wait(lambda n: {"Library", "Play", "EarHaven"} <= labels(n) and bool(labels(n) & TRACKS.keys()))
    mark("retained-library")
    tap(tab, "Library", bottom=True)
    wait(lambda n: LIBRARY <= labels(n))
    library, first = picture(out, "library.png")
    tree = wait(lambda n: LIBRARY <= labels(n))
    require(process_pid(probe) == current)
    mark("explicit-play-pause")
    title, times = play_and_pause(tree)
    mark("held-pause")
    paused, second = picture(out, "paused.png")
    require(distinct_home_and_player(first, second))
    time.sleep(1)
    after = snapshot()
    require(player(after, title, False) and clock(after, TRACKS[title]) == times[-1])
    mark("source-and-process-integrity")
    check_sources(hashes)
    require(process_pid(probe) == current and crash_summary(probe)[0] == NO_CRASH)
    require(sha(APK.read_bytes()) == receipt["apk_sha256"])
    receipt.update({"scope": "Debug emulator UI only; no sound, device reboot, revocation or signing proof",
                    "batch_added": 2, "idle_at_report_and_cold_library": True, "process_changed": True,
                    "wav_sha256": list(hashes.values()), "played_duration_s": TRACKS[title],
                    "playing_s": times[:2], "paused_s": times[-1], "paused_reread_s": clock(after, TRACKS[title]),
                    "library_png_sha256": sha(library), "paused_png_sha256": sha(paused)})
    report = json.dumps(receipt, sort_keys=True, indent=2) + "\n"
    require(len(report) <= 2048)
    (out / "receipt.json").write_text(report, encoding="ascii")
    mark("passed")


if __name__ == "__main__":
    output = Path(os.environ["RUNNER_TEMP"]) / "eh29-import"
    try:
        run(output, lambda stage: (output / "stage.txt").write_text(stage + "\n", encoding="ascii"))
    except Exception:
        raise SystemExit("API 29 batch proof incomplete; see the bounded stage marker") from None
