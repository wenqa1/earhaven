"""Real Settings layout gallery, not the player's picker or an online plug-in install."""
import hashlib
import json
import os
import re
import time

from android_home_glass_smoke import APP, _clickable, _tabs
from android_player_layout_smoke import IMMERSIVE, COMPACT, LYRICS, OPTIONS, SEEK, audio_clock

SIZE = (540, 1200)
GALLERY, CLOSE, BACK = "Built-in extensions", "Close extensions", "Back to extensions"
AUDIO, VIDEO = "Audio example", "Video example"
APPLY, RESTORE = "Apply layout", "Restore default layout"
LAYOUTS = (IMMERSIVE, COMPACT, LYRICS)
FRAMES = ("audio", "video", "catalog", "compact")


def require(value):
    if not value:
        raise RuntimeError("Built-in gallery observation did not match")


def saved_cards(nodes, preset, box):
    """Read the state *inside each layout card*, never an adjacent card or theme."""
    bottom = 0
    for layout in LAYOUTS:
        if sum(n.get("package") == APP and n.get("text") == layout for n in nodes) != 1:
            return False
        owner = _clickable(nodes, layout, box, *SIZE)
        if not owner or owner[1][1] < bottom:
            return False
        bottom = owner[1][3]
        labels = [n.get("text") for n in owner[0].iter() if n.get("package") == APP]
        if ([s for s in labels if s in LAYOUTS] != [layout]
                or [s for s in labels if s in ("Currently applied", "Not applied")]
                != ["Currently applied" if layout == preset else "Not applied"]
                or "Built in" not in labels or "Preview layout" not in labels):
            return False
    return True


def sketch_bounds(nodes, video, box):
    """Compare only the sample canvas between the radios and CTA (no radio pixels)."""
    parents = {child: parent for parent in nodes for child in parent}
    bottom = 0
    for name, selected in ((AUDIO, not video), (VIDEO, video)):
        hits = [n for n in nodes if n.get("package") == APP and n.get("text") == name]
        if len(hits) != 1:
            return None
        row = hits[0]
        while row is not None and row.get("checkable") != "true":
            row = parents.get(row)
        if (row is None or row.get("package") != APP or not (b := box(row))
                or row.get("enabled") != "true" or row.get("checked") != str(selected).lower()
                or (not selected and row.get("clickable") != "true")
                or b[1] < bottom or b[3] - b[1] < 48 or b[2] - b[0] < 300):
            return None
        bottom = b[3]
    button = _clickable(nodes, APPLY, box, *SIZE)
    if button and 176 <= button[1][1] - bottom <= 200:
        return (b[0] + 12, bottom + 20, b[2] - 12, button[1][1] - 20)
    return None


def changed_sample(before, after, rect):
    left, top, right, bottom = rect
    changes = [max(abs(a-b) for a, b in zip(before(x, y), after(x, y))) >= 18
               for y in range(top, bottom, 4) for x in range(left, right, 4)]
    require(changes and sum(changes) >= .08 * len(changes))
    return round(sum(changes) / len(changes), 4)


def player_order(nodes, layout, find):
    action, seek = find(nodes, "Play"), find(nodes, SEEK)
    if len(action) != 1 or len(seek) != 1 or any(find(nodes, label) for label in
                                                ("Open lyrics", "Pause", APPLY, CLOSE)):
        return False
    return (action[0][3] <= seek[0][1] if layout == COMPACT
            else seek[0][3] <= action[0][1] if layout == IMMERSIVE else False)


def offered(nodes, title, held, staged, find):
    heading = find(nodes, "Last listening session")
    cue = find(nodes, f"Last position: {held // 60}:{held % 60:02d}")
    if (len(heading) != 1 or len(cue) != 1 or not find(nodes, "Tracks: 2")
            or any(find(nodes, s) for s in ("Pause", OPTIONS, "Minimize to library"))
            or bool(find(nodes, "Restore queue")) == staged
            or bool(find(nodes, "Queue restored. Playback is paused.")) != staged
            or bool(find(nodes, "Play")) != staged):
        return False
    return len([b for b in find(nodes, title) if heading[0][3] <= b[1] < b[3] <= cue[0][1]]) == 1


def prove(out, title, following, held, *, adb, sh, wait, click, find, box, stage, parked,
          resumed_package, appearance_frame):
    require(os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and os.environ.get("GITHUB_REPOSITORY") == "wenqa1/earhaven"
            and os.environ.get("GITHUB_REF") == "refs/heads/6.3achonggou"
            and os.environ.get("EARHAVEN_ANDROID_GALLERY_LAYOUTS") == "true"
            and os.environ.get("EARHAVEN_ANDROID_EDITORIAL_PREVIEW") == "true"
            and sh("getprop", "ro.build.version.sdk").strip() == b"35"
            and any(sh("getprop", k).strip() == b"1" for k in ("ro.boot.qemu", "ro.kernel.qemu"))
            and sh("settings", "get", "global", "airplane_mode_on").strip() == b"1"
            and sh("wm", "size").strip().endswith(b"size: 540x1200")
            and sh("wm", "density").strip().endswith(b"density: 160")
            and float(sh("settings", "get", "system", "font_scale")) == 1)
    frames = {}

    def process():
        pid = sh("pidof", APP).strip()
        require(re.fullmatch(rb"[1-9][0-9]{0,8}", pid))
        return pid

    def see(match):
        return wait(lambda n: match(n) and resumed_package() == "earhaven",
                    "Gallery state not observed")[1]

    def shot(name, match):
        see(match)
        time.sleep(.5)
        png = adb("exec-out", "screencap", "-p")
        see(match)
        rgb = appearance_frame(png, dimensions=SIZE)
        tones = [sum(rgb(x, y)) for y in range(75, 1090, 5) for x in range(30, 510, 5)]
        require(max(tones) - min(tones) >= 150)
        frames[name] = png
        return rgb

    def same(n, layout):
        return (parked(n) and find(n, "Up next: " + following) and player_order(n, layout, find)
                and audio_clock(n) == held)

    def listing(n, current):
        return (find(n, CLOSE) and find(n, "Player layout") and not find(n, BACK)
                and saved_cards(n, current, box) and bool(find(n, RESTORE)) == (current != IMMERSIVE))

    def settings_entry(n, current):
        row = _clickable(n, GALLERY, box, *SIZE)
        return (row and _tabs(n, "Settings", box, *SIZE) and not find(n, CLOSE)
                and row[1][3] <= 1020 and row[1][1] >= 50
                and [leaf.get("text") for leaf in row[0].iter() if leaf.get("text") in LAYOUTS] == [current])

    def open_gallery(current):
        click(OPTIONS)
        click("Settings")
        for _ in range(5):
            nodes = see(lambda n: _tabs(n, "Settings", box, *SIZE))
            if settings_entry(nodes, current):
                break
            sh("input", "swipe", "500", "930", "500", "460", "530")
        see(lambda n: settings_entry(n, current))
        click(GALLERY)
        see(lambda n: listing(n, current))

    def leave_gallery(current):
        click(CLOSE)
        see(lambda n: settings_entry(n, current))
        click("Listen", last=True)
        see(lambda n: same(n, current))
        require(process() == pid)

    def sample(n, video):
        return (find(n, CLOSE) and find(n, BACK) and find(n, "Previewing: " + COMPACT)
                and not any(find(n, s) for s in (title, following, OPTIONS, "Pause", SEEK))
                and sketch_bounds(n, video, box))

    def restore_preview(n):
        return (find(n, "Previewing: " + IMMERSIVE) and find(n, BACK) and find(n, CLOSE)
                and find(n, RESTORE) and not find(n, APPLY) and find(n, AUDIO) and find(n, VIDEO)
                and find(n, "This returns audio and video to the default layout. All layouts will still be available here."))

    def cold(layout):
        nonlocal held, pid
        sh("input", "keyevent", "KEYCODE_HOME")
        time.sleep(1)
        sh("am", "force-stop", APP)
        launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                    "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        require(b"Status: ok" in launch and b"Error:" not in launch and b"Exception" not in launch)
        see(lambda n: offered(n, title, held, False, find))
        fresh = process()
        require(fresh != pid)
        pid = fresh
        click("Restore queue")
        see(lambda n: offered(n, title, held, True, find))
        start = time.monotonic()
        click("Play")
        playing = see(lambda n: find(n, OPTIONS) and find(n, "Pause") and find(n, title)
                      and find(n, "Up next: " + following))
        require(held - 1 <= audio_clock(playing) <= held + time.monotonic() - start + 2)
        click("Pause")
        stopped = see(lambda n: parked(n) and find(n, "Up next: " + following))
        previous, held = held, audio_clock(stopped)
        require(previous <= held < 55 and held <= previous + time.monotonic() - start + 2)
        see(lambda n: same(n, layout))
        require(process() == pid)
        return held

    stage("gallery-paused-queue")
    pid = process()
    click("Listen", last=True)
    see(lambda n: same(n, IMMERSIVE))
    if held < 3:
        click("Play")
        see(lambda n: find(n, title) and find(n, "Pause") and audio_clock(n) >= 3)
        click("Pause")
        held = audio_clock(see(parked))
    require(3 <= held < 40)
    see(lambda n: same(n, IMMERSIVE))
    first = held

    stage("gallery-local-sketches")
    open_gallery(IMMERSIVE)
    click(COMPACT)
    rect = sketch_bounds(see(lambda n: sample(n, False)), False, box)
    audio = shot("audio", lambda n: sample(n, False) == rect)
    click(VIDEO)
    video = shot("video", lambda n: sample(n, True) == rect)
    fraction = changed_sample(audio, video, rect)
    stage("gallery-cancel")
    click(BACK)
    see(lambda n: listing(n, IMMERSIVE))
    leave_gallery(IMMERSIVE)

    stage("gallery-apply")
    open_gallery(IMMERSIVE)
    click(COMPACT)
    see(lambda n: sample(n, False))
    click(APPLY)
    shot("catalog", lambda n: listing(n, COMPACT))
    leave_gallery(COMPACT)
    shot("compact", lambda n: same(n, COMPACT))

    stage("gallery-cold-compact")
    after_compact = cold(COMPACT)
    stage("gallery-reset-cancel")
    open_gallery(COMPACT)
    click(RESTORE)
    see(restore_preview)
    sh("input", "keyevent", "KEYCODE_BACK")
    see(lambda n: listing(n, COMPACT))
    stage("gallery-confirm-default")
    click(RESTORE)
    see(restore_preview)
    click(RESTORE)
    see(lambda n: listing(n, IMMERSIVE))
    leave_gallery(IMMERSIVE)
    stage("gallery-cold-default")
    after_default = cold(IMMERSIVE)

    apk = (out / "apk-sha256.txt").read_text(encoding="ascii").strip()
    require(re.fullmatch(r"[0-9a-f]{64}", apk) and tuple(frames) == FRAMES)
    hashes = {name: hashlib.sha256(data).hexdigest() for name, data in frames.items()}
    require(len(set(hashes.values())) == len(FRAMES))
    payload = out / "gallery-layouts"
    payload.mkdir()
    for name, data in frames.items():
        (payload / (name + ".png")).write_bytes(data)
    receipt = {"api": 35, "size": list(SIZE), "apk_sha256": apk, "frames": hashes,
               "sha": os.environ["GITHUB_SHA"], "run": os.environ["GITHUB_RUN_ID"],
               "attempt": os.environ["GITHUB_RUN_ATTEMPT"], "sketch_bounds": rect, "changed": fraction,
               "same_paused_seconds": first, "cold_compact_paused_seconds": after_compact,
               "cold_default_paused_seconds": after_default,
               "scope": "Settings gallery sketches and real audio UI only. Cold queue staging waits for explicit Play. "
                        "No MP4 playback, plug-in installation, acoustic or physical-device assertion."}
    (payload / "observations.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="ascii")
    (payload / "screenshots.sha256").write_text("".join(
        f"{hashes[s]}  {s}.png\n" for s in FRAMES), encoding="ascii")
