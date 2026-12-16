"""Opt-in, hosted-only API 35 Recents privacy probe. Export only a bounded verdict."""
import hashlib
import json
import os
import re
import subprocess
import tempfile
import time
from pathlib import Path
from xml.etree.ElementTree import ParseError

from android_player_layout_smoke import audio_clock

APP = "com.earhaven.rebuild"
ACTIVITY = APP + "/.MainActivity"
TITLE, FILE = "QA Recents Artwork Check", "QA-Recents-Public.mp3"
SIZE = 540, 1200
LAUNCHERS = {"com.google.android.apps.nexuslauncher", "com.android.launcher3"}
TOP = re.compile(rb"(?m)^[ \t]*topResumedActivity[ \t]*[:=][ \t]*(ActivityRecord\{[^\r\n]{1,256}\})[ \t]*$")
RECORD = re.compile(rb"ActivityRecord\{([a-f0-9]+) u0 (\S+) t([1-9][0-9]{0,8})\}")

# AOSP Android 15 TaskSnapshot.toString() opens with "TaskSnapshot{" but
# does not close it. Releases end with internal references; QPR adds UI mode.
SNAPSHOT_TAIL = re.compile(
    rb" mHasImeSurface=(?:true|false) mInternalReferences=-?\d{1,10}( mUiMode=[0-9a-f]{1,8})?\Z")


class Blocked(RuntimeError):
    pass


class Regression(RuntimeError):
    pass


def require(ok, stage):
    if not ok:
        raise Blocked(stage)


def preflight(serial, adb, sh):
    expected = {
        "GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "Linux",
        "GITHUB_REPOSITORY": "wenqa1/earhaven", "GITHUB_REF": "refs/heads/6.3achonggou",
        "EARHAVEN_ANDROID_RECENTS_PRIVACY_PROOF": "true",
    }
    require(serial == "emulator-5556" and all(os.environ.get(k) == v for k, v in expected.items())
            and not any(os.environ.get(k) for k in ("ADB_SERVER_SOCKET", "ADB_SERVER_PORT", "ANDROID_ADB_SERVER_ADDRESS",
                                                  "ANDROID_ADB_SERVER_PORT", "ADB_VENDOR_KEYS")), "not-isolated-hosted-runner")
    require(not any(k != "EARHAVEN_ANDROID_RECENTS_PRIVACY_PROOF" and k.startswith("EARHAVEN_ANDROID_")
                    and v == "true" for k, v in os.environ.items()), "other-android-mode")
    require(re.fullmatch(r"[a-f0-9]{40}", os.environ.get("GITHUB_SHA", "")), "missing-candidate-sha")
    avd_home = Path(os.environ.get("RUNNER_TEMP", "/nonexistent")) / "eh-adaptive-avd"
    require(avd_home.is_dir() and not avd_home.is_symlink()
            and all(os.environ.get(k) == str(avd_home) for k in ("ANDROID_AVD_HOME", "ANDROID_EMULATOR_HOME")),
            "unexpected-avd-home")
    require(adb("emu", "avd", "name").splitlines() == [b"eh-adaptive", b"OK"]
            and sh("getprop", "ro.kernel.qemu").strip() == b"1"
            and sh("getprop", "ro.build.version.sdk").strip() == b"35"
            and sh("getprop", "ro.product.cpu.abi").strip() == b"x86_64"
            and sh("getprop", "sys.boot_completed").strip() == b"1"
            and sh("am", "get-current-user").strip() == b"0"
            and re.findall(rb"UserInfo\{([0-9]+):", sh("pm", "list", "users")) == [b"0"],
            "avd-runtime-or-user")
    require(not sh("pm", "list", "packages", APP).strip(), "already-installed")


def resumed(raw):
    records = TOP.findall(raw)
    return RECORD.fullmatch(records[0]) if len(records) == 1 else None


def boot_ns(raw):
    m = re.fullmatch(rb"(\d{1,8})\.(\d\d)\s+\d{1,8}\.\d\d\s*", raw)
    require(m, "clock-unavailable")
    return (int(m[1]) * 100 + int(m[2])) * 10_000_000


def task_snapshot(raw, record, earliest, latest, *, observed=None, before_home=None):
    """Validate the same AOSP task and freshness. On failure expose only fixed categories."""
    facts = {} if observed is None else observed
    facts.clear()

    def reject(reason):
        facts["observation"] = reason
        return None

    if len(raw) > 1_500_000:
        reject("dump-oversize")
        raise Blocked("snapshot-dump-oversize")
    lines = raw.splitlines()
    facts["window_dump_header"] = any(line.strip() == b"WINDOW MANAGER WINDOWS (dumpsys window windows)"
                                      for line in lines)
    heads = [i for i, line in enumerate(lines) if line.strip() == b"SnapshotCache Task"]
    if len(heads) != 1:
        if not heads and b"Permission Denial" in raw:
            return reject("dump-permission-denied")
        return reject("task-cache-section-missing" if not heads else "task-cache-section-ambiguous")
    start = heads[0]
    enabled = lines[start - 1].strip() if start else b""
    if enabled in (b"mSnapshotEnabled=true", b"mSnapshotEnabled=false"):
        facts["task_snapshot_controller_enabled"] = enabled.endswith(b"true")
    indent = len(lines[start]) - len(lines[start].lstrip(b" "))
    items = []
    for line in lines[start + 1:]:
        if not line.strip() or len(line) - len(line.lstrip(b" ")) <= indent:
            break
        items.append(line.strip())
    token = b"Entry token=" + record[3]
    offsets = [i for i, line in enumerate(items) if line == token]
    facts["task_entries_seen"] = min(32, sum(line.startswith(b"Entry token=") for line in items))
    if len(offsets) != 1:
        return reject("owned-entry-missing" if not offsets else "owned-entry-ambiguous")
    i = offsets[0]
    if i + 2 >= len(items) or not items[i + 1].startswith(b"topApp="):
        return reject("owned-entry-layout-unrecognized")
    if items[i + 1] != b"topApp=" + record[0]:
        return reject("cache-owner-not-matching" if RECORD.fullmatch(items[i + 1][7:])
                      else "cache-owner-format-unrecognized")
    body = items[i + 2]
    tail = SNAPSHOT_TAIL.search(body) if len(body) <= 1600 else None
    if not body.startswith(b"snapshot=TaskSnapshot{ mId=") or tail is None:
        return reject("snapshot-line-unrecognized")
    facts["snapshot_line_format"] = "aosp15-qpr" if tail[1] else "aosp15"
    detail = re.search(
        rb" mCaptureTime=(\d{1,20}) mTopActivityComponent=(\S+) mSnapshot=[^\r\n]{1,300}?"
        rb" \(([1-9]\d{1,3})x([1-9]\d{1,3})\) .{1,1000}? mIsRealSnapshot=(true|false)(?=[ }])", body)
    if not detail or any(body.count(field) != 1 for field in (
            b" mCaptureTime=", b" mTopActivityComponent=", b" mSnapshot=", b" mIsRealSnapshot=")):
        facts["has_capture_time"] = bool(re.search(rb" mCaptureTime=\d{1,20}(?=[ }])", body))
        facts["has_top_activity"] = bool(re.search(rb" mTopActivityComponent=\S+", body))
        facts["has_nonzero_buffer_size"] = bool(re.search(rb" \(([1-9]\d{1,3})x([1-9]\d{1,3})\) ", body))
        facts["has_real_flag"] = bool(re.search(rb" mIsRealSnapshot=(true|false)(?=[ }])", body))
        return reject("snapshot-fields-or-layout-unrecognized")
    if detail[2] != record[2]:
        return reject("snapshot-component-not-matching")
    capture = int(detail[1])
    value = capture, (int(detail[3]), int(detail[4])), detail[5] == b"true"
    facts["snapshot_kind"] = "real" if value[2] else "theme"
    if before_home is not None:
        facts["matches_before_home"] = value == before_home
    if capture < earliest:
        return reject("capture-before-home-watermark")
    if capture > latest + 10_000_000:
        return reject("capture-after-uptime-sample")
    facts["observation"] = "fresh-real" if value[2] else "fresh-theme"
    return value


def optional_snapshot_sample(adb, command, record, earliest, before_home=None):
    """Bound each supplemental command. Never echo subprocess output or upgrade the result."""
    facts = {}
    try:
        raw = adb("shell", "dumpsys", "window", command, timeout=6)
        latest = boot_ns(adb("shell", "cat", "/proc/uptime", timeout=3))
        value = task_snapshot(raw, record, earliest, latest, observed=facts, before_home=before_home)
        return value, facts
    except (OSError, Blocked, subprocess.SubprocessError):
        return None, facts or {"observation": "dump-or-clock-unavailable"}


def diagnostic_overlay_disable(adb):
    try:
        raw = adb("shell", "cmd", "overlay", "lookup", "--user", "0", "android",
                  "android:bool/config_disableTaskSnapshots", timeout=5).strip()
        return {b"true": True, b"false": False}.get(raw)
    except (OSError, subprocess.SubprocessError):
        return None


def thumb(nodes, launcher, box):
    rid = launcher + ":id/"
    cards = [n for n in nodes if n.get("package") == launcher and n.get("resource-id") == rid + "task"]
    matches = []
    for card in cards:
        own = [n for n in card.iter("node") if n.get("package") == launcher]
        icons = [n for n in own if n.get("resource-id") == rid + "icon" and box(n)]
        images = [n for n in own if n.get("resource-id") == rid + "snapshot"]
        if len(icons) != 1 or len(images) != 1 or not box(images[0]) or not box(card):
            continue
        a, d, ra, db = box(icons[0])
        labels = [card, *icons[0].iter("node")]
        if not (0 <= a < ra <= SIZE[0] and 0 <= d < db <= SIZE[1]
                and any(n.get("package") == launcher and
                        re.fullmatch(r"(?:(?:App info|Menu) for )?EarHaven", n.get(k, ""))
                        for n in labels for k in ("text", "content-desc"))):
            continue
        x, y, r, b = box(images[0])
        l, t, rr, bb = box(card)
        if (14 <= l <= x < r <= rr <= SIZE[0] - 14 and 24 <= t <= y < b <= bb <= SIZE[1] - 24
                and r - x >= 180 and b - y >= 400):
            matches.append((x, y, r, b))
    return matches[0] if len(matches) == 1 else None


def marker(rgb):
    r, g, b = rgb
    return (1 if r >= g + 35 and b >= g + 28 else
            2 if g >= r + 36 and b >= r + 45 else 0)


def foreground_measure(rgb, text):
    left = [marker(rgb(x, y)) for y in range(265, 565, 12) for x in range(84, 232, 8)]
    right = [marker(rgb(x, y)) for y in range(265, 565, 12) for x in range(308, 456, 8)]
    x, y, r, b = text
    require(0 <= x < r <= SIZE[0] and 0 <= y < b <= SIZE[1], "title-bounds")
    ink = [sum(rgb(i, j)) // 3 for i in range(x, r, 2) for j in range(y, b, 2)]
    require(left.count(1) >= .70 * len(left) and right.count(2) >= .70 * len(right)
            and min(ink) < 110 and sum(v >= 150 for v in ink) >= 15, "foreground-marked-cover-or-title-not-visible")
    return left.count(1), right.count(2), sum(v >= 150 for v in ink)


def thumbnail_measure(rgb, tile):
    # Samples wholly inside the image, excluding the rounded corners, nav/status,
    # and the card's own app icon/header. Use two side edges against the actual
    # painted surroundings so a missing/censored entire frame cannot pass.
    x, y, r, b = tile
    w, h = r - x, b - y
    sample = [rgb(x + w * j // 20, y + h * i // 28) for i in range(4, 25) for j in range(2, 19)]
    marks = sum(marker(p) != 0 for p in sample)
    if marks > 3:
        raise Regression("cover-marker-visible-in-owned-card")
    center = tuple(sorted(pixel[k] for pixel in sample)[len(sample) // 2] for k in range(3))
    near_center = sum(max(abs(a - b) for a, b in zip(p, center)) <= 9 for p in sample)
    edges = sum(max(abs(a - b) for a, b in zip(rgb(inside, y + h * row // 10),
                                               rgb(outside, y + h * row // 10))) >= 18
                for row in (3, 4, 5, 6, 7)
                for inside, outside in ((x + 12, x - 12), (r - 12, r + 12)))
    require(near_center >= .97 * len(sample) and edges >= 7, "placeholder-not-visibly-resolved")
    return marks, near_center, edges


def generate(sample):
    cmd = ["ffmpeg", "-nostdin", "-v", "error", "-n", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=mono",
           "-f", "lavfi", "-i", "color=c=0xff20e0:s=600x600:r=1:d=1,drawbox=x=300:y=0:w=300:h=600:c=0x20e2ff:t=fill",
           "-map", "0:a:0", "-map", "1:v:0", "-t", "62", "-c:a", "libmp3lame", "-b:a", "64k",
           "-c:v", "mjpeg", "-threads:v", "1", "-disposition:v:0", "attached_pic",
           "-id3v2_version", "3", "-metadata", "title=" + TITLE, str(sample)]
    subprocess.run(cmd, capture_output=True, timeout=30, check=True)
    info = json.loads(subprocess.check_output(["ffprobe", "-v", "error", "-show_format", "-show_streams",
                                                "-of", "json", str(sample)], timeout=20))
    tracks = info["streams"]
    require(len(tracks) == 2 and tracks[0]["codec_name"] == "mp3" and tracks[1]["codec_name"] == "mjpeg"
            and tracks[1]["disposition"]["attached_pic"] and tracks[1]["width"] == 600
            and tracks[1]["height"] == 600 and 61.9 <= float(info["format"]["duration"]) <= 62.1
            and info["format"]["tags"]["title"] == TITLE, "fixture-metadata")
    return hashlib.sha256(sample.read_bytes()).hexdigest()


def poll(p, stage, seconds=12):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        value = p()
        if value:
            return value
        time.sleep(.45)
    raise Blocked(stage)


def prove(out, *, adb, sh, layout, wait, click, choose, snap, box, find, appearance_frame, folder, apk):
    """Receives the standard clean AVD UI driver. No app or launcher dumps are written to evidence."""
    stage = "offline"
    receipt = {"result": "BLOCKED", "api": 35, "commit": os.environ["GITHUB_SHA"]}
    try:
        sh("svc", "wifi", "disable")
        sh("cmd", "connectivity", "airplane-mode", "enable")
        require(sh("settings", "get", "global", "airplane_mode_on").strip() == b"1", "not-offline")
        layout(*SIZE, 1.0)
        home = sh("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                  "-c", "android.intent.category.HOME").strip().splitlines()
        launcher = home[-1].decode("ascii").split("/", 1)[0] if home else ""
        require(launcher in LAUNCHERS, "unsupported-launcher")
        stage = "fixture"
        target = "/sdcard/Download/" + folder + "/" + FILE
        sh("mkdir", "-p", "/sdcard/Download/" + folder)
        with tempfile.TemporaryDirectory(prefix="eh-recents-") as root:
            sample = Path(root) / FILE
            digest = generate(sample)
            adb("push", str(sample), target)
        require(sh("sha256sum", target).split()[:1] == [digest.encode()], "fixture-hash")
        sh("am", "broadcast", "--user", "0", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
           "-d", "file:///storage/emulated/0/Download/" + folder + "/" + FILE)
        stage = "app-foreground"
        def active():
            return resumed(sh("dumpsys", "activity", "activities"))
        def component(value):
            return value[2].decode("ascii") if value is not None else ""
        def player(n):
            return (len(find(n, TITLE)) == 1 and find(n, "Minimize to library") and find(n, "Playback position"))
        def pause(n):
            return player(n) and find(n, "Play") and not find(n, "Pause") and audio_clock(n) > 0
        def frame():
            return appearance_frame(adb("exec-out", "screencap", "-p"), dimensions=SIZE)
        launch = sh("am", "start", "-W", "-n", ACTIVITY)
        require(b"Status: ok" in launch and b"Error:" not in launch, "launch")
        wait(lambda n: find(n, "EarHaven") and component(active()) == ACTIVITY, "home-unavailable")
        click("Library", last=True)
        choose(FILE, expected_audio=TITLE)
        click("Listen", last=True)
        wait(lambda n: player(n) and find(n, "Pause") and audio_clock(n) > 0, "selected-track-not-playing")
        click("Pause")
        _, nodes = wait(pause, "fixture-not-paused")
        clock = audio_clock(nodes)
        record = active()
        pid = sh("pidof", APP).strip()
        require(component(record) == ACTIVITY and re.fullmatch(rb"[1-9]\d{0,7}", pid), "task-identity")
        before = foreground_measure(frame(), find(nodes, TITLE)[0])
        stage = "theme-snapshot"
        receipt.update(apk_sha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                       fixture_sha256=digest, foreground_before=before)
        before_home, facts = optional_snapshot_sample(adb, "windows", record, 0)
        diagnosis = {"before_home": facts}
        receipt["task_snapshot_diagnosis"] = diagnosis
        earliest = boot_ns(sh("cat", "/proc/uptime"))
        sh("input", "keyevent", "KEYCODE_HOME")
        poll(lambda: component(active()).startswith(launcher + "/"), "no-stopped-app-on-home")
        diagnosis["launcher_home_confirmed"] = True
        home_states = set()
        home_count = 0
        def cached():
            nonlocal home_count
            trace = {}
            try:
                raw = sh("dumpsys", "window", "windows")
                return task_snapshot(raw, record, earliest, boot_ns(sh("cat", "/proc/uptime")),
                                     observed=trace, before_home=before_home)
            finally:
                home_count += 1
                home_states.add(trace.get("observation", "dump-or-clock-unavailable"))
                diagnosis.update(last_snapshot_check=trace, snapshot_checks=min(64, home_count),
                                 observations=sorted(home_states))
        def check_theme():
            value = cached()
            if value and value[2]:
                raise Regression("system-cache-real-snapshot-for-app")
            return value
        try:
            first_snapshot = poll(check_theme, "no-fresh-owned-theme-snapshot", seconds=18)
        except Blocked as failure:
            if str(failure) != "no-fresh-owned-theme-snapshot":
                raise
            # Diagnostic only: a fresh entry on the alternate dump or after a
            # normal Overview key press does not satisfy the HOME proof.
            _, alternate = optional_snapshot_sample(adb, "all", record, earliest, before_home)
            diagnosis["window_all_after_home"] = alternate
            diagnosis["overlay_disables_task_snapshots"] = diagnostic_overlay_disable(adb)
            try:
                adb("shell", "input", "keyevent", "KEYCODE_APP_SWITCH", timeout=5)
                time.sleep(1)
                _, after_switch = optional_snapshot_sample(adb, "windows", record, earliest, before_home)
                diagnosis["after_app_switch_key"] = after_switch
            except (OSError, subprocess.SubprocessError):
                diagnosis["after_app_switch_key"] = {"observation": "key-unavailable"}
            raise
        stage = "open-system-overview"
        sh("input", "keyevent", "KEYCODE_APP_SWITCH")
        def card():
            if not component(active()).startswith(launcher + "/"):
                return None
            try:
                _, tree = snap()
            except (OSError, RuntimeError, ParseError, subprocess.SubprocessError):
                return None
            return thumb(tree, launcher, box)
        tile = poll(card, "launcher-card-or-thumbnail-not-exposed", seconds=18)
        first_pixels = thumbnail_measure(frame(), tile)
        require(card() == tile, "launcher-card-not-stable")
        second_pixels = thumbnail_measure(frame(), tile)
        require(check_theme() == first_snapshot and card() == tile, "launcher-snapshot-not-stable")
        stage = "return-via-owned-card"
        x, y, r, b = tile
        sh("input", "tap", str((x + r) // 2), str((y + b) // 2))
        _, nodes = wait(pause, "card-did-not-return-to-paused-player")
        after = foreground_measure(frame(), find(nodes, TITLE)[0])
        back = active()
        require(back is not None and back[0] == record[0] and sh("pidof", APP).strip() == pid
                and audio_clock(nodes) == clock, "wrong-task-or-paused-clock")
        require(sh("sha256sum", target).split()[:1] == [digest.encode()], "original-fixture-changed")
        receipt.update(result="PASS", stage="owned-native-overview", apk_sha256=hashlib.sha256(apk.read_bytes()).hexdigest(),
                       fixture_sha256=digest, foreground_before=before, foreground_after=after,
                       theme_snapshot_pixel_size=first_snapshot[1], thumbnail_samples=[first_pixels, second_pixels],
                       same_task_and_pause=True)
    except Regression as exc:
        receipt.update(result="FAIL", stage=stage, reason=str(exc))
    except Blocked as exc:
        receipt.update(stage=stage, reason=str(exc))
    except (OSError, RuntimeError, ParseError, subprocess.SubprocessError, ValueError, KeyError):
        receipt.update(stage=stage, reason="probe-unobservable")
    (out / "RECENTS-RESULT.json").write_text(json.dumps(receipt, sort_keys=True) + "\n", encoding="ascii")
    if receipt["result"] != "PASS":
        raise SystemExit("Recents " + receipt["result"] + ": " + receipt["stage"] + "/" + receipt["reason"])
