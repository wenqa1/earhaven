"""[android-api29-background] only. Debug AVD clocks, not output, keyguard or endurance."""
import json
import os
from pathlib import Path
import re
import time
from typing import NamedTuple

import probe as p

APP = p.APP.encode("ascii")
MAIN = APP + b"/.MainActivity"
SESSION = APP + b"/EarHaven (userId=0)"
HOMES = {b"com.google.android.apps.nexuslauncher", b"com.android.launcher3"}
TITLE = next(iter(p.TRACKS))
DURATION = p.TRACKS[TITLE]


class Gap(RuntimeError):
    """Fixed failure codes only; never interpolate a dump, title or process ID."""

    codes = {"missing-or-duplicate-field", "missing-or-duplicate-record", "service-process",
             "service-foreground", "pause-resumed", "session-owner", "session-active", "generic-title",
             "state-format", "speed-or-action", "media-button-owner", "stale-update", "playing-window",
             "clock-disagreement", "playhead-discontinuity", "short-window", "screen-or-process",
             "activity-state", "interrupted-epoch", "total-progress"}

    def __init__(self, code):
        self.code = code if code in self.codes else "observation"
        super().__init__(self.code)


def require(value, code="observation"):
    if not value:
        raise Gap(code)


def poll(read, seconds=8):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        result = read()
        if result:
            return result
        time.sleep(.2)
    raise TimeoutError("Native state did not settle")


def read_dump(*args):
    raw = p.probe("dumpsys", *args)
    require(0 < len(raw) <= 512 * 1024 and b"DUMP TIMEOUT" not in raw)
    return raw


def field(raw, key):
    values = [s.strip()[len(key):] for s in raw.splitlines() if s.strip().startswith(key)]
    require(len(values) == 1, "missing-or-duplicate-field")
    return values[0]


def display(raw):
    # Android 10 PowerManagerService: the callback is the actual display power
    # state. Uptime epochs identify transitions; never subtract them from elapsedRealtime.
    if field(raw, b"mWakefulnessChanging=") != b"false" or field(raw, b"mDisplayReady=") != b"true":
        return None
    state = field(raw, b"Display Power: state="), field(raw, b"mWakefulness=")
    if state not in ((b"ON", b"Awake"), (b"OFF", b"Asleep")):
        return None

    def stamp(key):
        m = re.fullmatch(rb"(\d{1,12}) \((?:now|\d+ ms ago)\)", field(raw, key))
        require(m)
        return int(m[1])

    return state[0], stamp(b"mLastWakeTime="), stamp(b"mLastSleepTime=")


def power():
    return display(read_dump("power"))


def switch(previous):
    off = previous[0] == b"ON"
    p.probe("input", "keyevent", "KEYCODE_SLEEP" if off else "KEYCODE_WAKEUP")
    current = poll(lambda: (s := power()) and s[0] != previous[0] and s)
    if off:
        require(current[1] == previous[1] and current[2] > max(previous[1:]))
    else:
        require(current[2] == previous[2] and current[1] > max(previous[1:]))
    return current


def block(raw, pattern):
    # Accept one exact record. Fields from adjacent activities/sessions cannot fill in a gap.
    matches = list(re.finditer(rb"(?m)^( *)" + pattern + rb"\r?$", raw))
    require(len(matches) == 1, "missing-or-duplicate-record")
    record = matches[0]
    rows = []
    for row in raw[record.end():].splitlines()[1:]:
        if not row.startswith(record[1] + b" "):
            break
        rows.append(row)
    return record[0].strip(), b"\n".join(rows)


def activity(raw, background, *, dark=False):
    key, data = block(raw, rb"\* Hist #\d+: ActivityRecord\{[a-f0-9]+ u0 " + re.escape(MAIN) + rb" t\d+\}")
    front = re.findall(rb"(?m)^ *(?:m|top)?ResumedActivity[:=] ActivityRecord\{\w+ u0 ([^/ ]+)/", raw)
    if not background:
        require(set(front) == {APP} and field(data, b"state=").startswith(b"RESUMED stopped=false "))
    else:
        if not field(data, b"state=").startswith(b"STOPPED stopped=true "):
            return None
        if b" visible=false " not in field(data, b"keysPaused="):
            return None
        if not ((front or dark) and set(front) <= HOMES):
            return None
    return key


def service(raw, pid):
    tag, data = block(raw, rb"\* ServiceRecord\{[a-f0-9]+ u0 " + re.escape(APP) + rb"/\.BackgroundPlaybackService\}")
    require(re.fullmatch(rb"ProcessRecord\{[a-f0-9]+ " + pid + rb":" + re.escape(APP) + rb"/u0a\d+\}",
                         field(data, b"app=")), "service-process")
    require(field(data, b"isForeground=").startswith(b"true foregroundId=101 foregroundNoti=Notification("), "service-foreground")
    return tag


class State(NamedTuple):
    playing: bool
    pos: int
    updated: int


def session(raw, pid):
    # API 29 MediaSessionRecord.dump prints mPlaybackState directly, unlike the
    # client getter which can extrapolate. Don't infer progress from a playback flag.

    _, data = block(raw, b"EarHaven " + re.escape(SESSION))
    require(re.fullmatch(pid + rb", ownerUid=1\d{4}, userId=0", field(data, b"ownerPid=")), "session-owner")
    require(field(data, b"package=") == APP and field(data, b"active=") == b"true", "session-active")
    require(field(data, b"metadata: ") == b"size=2, description=Local audio, null, null", "generic-title")
    m = re.fullmatch(rb"PlaybackState \{state=([23]), position=(\d{1,6}), buffered position=-?\d+, "
                     rb"speed=([01]\.0), updated=(\d{1,12}), actions=(\d+), custom actions=\[\], "
                     rb"active item id=-1, error=null\}", field(data, b"state="))
    require(m, "state-format")
    playing = m[1] == b"3"
    require(m[3] == (b"1.0" if playing else b"0.0") and (int(m[5]) & 6) == (2 if playing else 4),
            "speed-or-action")
    require(0 < int(m[2]) < DURATION * 1000 and int(m[4]) > 0)
    if playing:
        require(field(raw, b"Media button session is ") == SESSION, "media-button-owner")
    return State(playing, int(m[2]), int(m[4]))


def elapsed():
    # Guest CLOCK_BOOTTIME includes sleep. /proc/uptime is truncated to 10 ms.
    m = re.fullmatch(rb"(\d{1,8})\.(\d\d)\s+\d{1,9}\.\d\d\s*", p.probe("cat", "/proc/uptime"))
    require(m)
    return int(m[1]) * 1000 + int(m[2]) * 10


class Sample(NamedTuple):
    state: State
    guest: int
    host: int


def observe(pid):
    start = elapsed()
    state = session(read_dump("media_session"), pid)
    end = elapsed()
    require(0 <= end - start <= 500 and state.updated <= end + 10)
    if state.playing:
        require(state.updated >= start - 900, "stale-update")  # 400 ms player ticks, allow one delayed update
    return Sample(state, end, time.monotonic_ns() // 1_000_000)


def progress(a, b, *, transition=False):
    guest = b.guest - a.guest
    updates = b.state.updated - a.state.updated
    step = b.state.pos - a.state.pos
    require(a.state.playing and b.state.playing and 0 <= guest <= 12000, "playing-window")
    require(abs((b.host - a.host) - guest) <= 800 and 0 <= updates and abs(guest - updates) <= 1100,
            "clock-disagreement")
    require(step >= 0 and abs(step - updates) <= 750 and abs(step - guest) <= 1200, "playhead-discontinuity")
    if not transition:
        require(guest >= 3000 and step >= 2200, "short-window")


def verify(pid, task, svc, screen, background=True):
    require(power() == screen and p.process_pid(p.probe) == pid, "screen-or-process")
    require(activity(read_dump("activity", "activities"), background, dark=screen[0] == b"OFF") == task,
            "activity-state")
    require(service(read_dump("activity", "services", p.APP), pid) == svc)
    sample = observe(pid)
    require(power() == screen, "interrupted-epoch")
    return sample


def parked(state):
    nodes = p.snapshot()
    require(not state.playing and p.player(nodes, TITLE, False)
            and p.clock(nodes, DURATION) == state.pos // 1000)
    return nodes


def cycle(pid, task, svc, screen, start, mark):
    mark("bg-home-playing")
    p.probe("input", "keyevent", "KEYCODE_HOME")
    require(poll(lambda: activity(read_dump("activity", "activities"), True)) == task)
    home = verify(pid, task, svc, screen)
    progress(start, home, transition=True)

    mark("bg-display-off-playing")
    off = switch(screen)
    dark_at = elapsed()
    # Collect three raw playhead updates entirely inside ONE verified
    # screen-off epoch, not a before/after delta that includes waking up.
    mark("bg-off-clock")
    time.sleep(1)
    series = [verify(pid, task, svc, off)]
    first = series[0].state
    progress(home, series[0], transition=True)
    require(first.updated >= dark_at + 10)
    for _ in range(2):
        time.sleep(3.2)
        sample = verify(pid, task, svc, off)
        progress(series[-1], sample)
        series.append(sample)
    last = series[-1].state
    advance = last.pos - first.pos
    require(advance >= 5000 and abs(advance - (series[-1].guest - series[0].guest)) <= 1200, "total-progress")
    mark("bg-system-pause")
    # Android 10 media dispatch sends MEDIA_PAUSE, not a toggle. session()
    # required the unique active target, media button owner, and pause action.
    command_at = elapsed()
    require(not p.probe("media", "dispatch", "pause").strip())
    stopped = poll(lambda: (s := observe(pid)) and not s.state.playing and s.state, seconds=4)
    require(command_at <= stopped.updated <= command_at + 3500)
    require(0 <= stopped.pos - last.pos <= stopped.updated - last.updated + 750)
    mark("bg-system-pause-hold")
    begin = verify(pid, task, svc, off)
    require(begin.state == stopped)
    time.sleep(3.2)
    end = verify(pid, task, svc, off)
    held = end.guest - begin.guest
    require(end.state == stopped and 3000 <= held <= 12000 and abs(held - (end.host - begin.host)) <= 800)

    mark("bg-system-wake")
    awake = switch(off)
    require(observe(pid).state == stopped)
    p.probe("input", "keyevent", "82")  # Same fresh, non-secure AVD as the import proof.
    require(poll(lambda: activity(read_dump("activity", "activities"), True)) == task)
    require(verify(pid, task, svc, awake).state == stopped)
    mark("bg-system-return")
    return_to_task()
    require(verify(pid, task, svc, awake, False).state == stopped)
    parked(stopped)
    time.sleep(1.5)
    tree = parked(stopped)
    require(verify(pid, task, svc, awake, False).state == stopped)
    return {"off_play_pos_ms": [v.state.pos for v in series],
            "off_guest_delta_ms": [v.guest - series[0].guest for v in series],
            "off_host_delta_ms": [v.host - series[0].host for v in series],
            "off_update_delta_ms": [v.state.updated - first.updated for v in series],
            "system_pause_off_hold_ms": held, "system_pause_ms": stopped.pos,
            "returned_paused_s": p.clock(tree, DURATION)}


def app_pause_cycle(pid, task, screen, position, mark):
    # A UI pause is not a requirement to retain an active foreground service.
    # Check only this app's actual activity/UI and, if present, its raw session.
    def verify_paused(display_state, *, hidden):
        require(power() == display_state and p.process_pid(p.probe) == pid, "screen-or-process")
        require(activity(read_dump("activity", "activities"), hidden,
                         dark=display_state[0] == b"OFF") == task, "activity-state")
        raw = read_dump("media_session")
        require(b"Sessions Stack - have " in raw, "missing-or-duplicate-field")
        if re.search(rb"(?m)^ *package=" + re.escape(APP) + rb"\r?$", raw):
            _, data = block(raw, b"EarHaven " + re.escape(SESSION))
            require(re.fullmatch(pid + rb", ownerUid=1\d{4}, userId=0", field(data, b"ownerPid=")),
                    "session-owner")
            require(field(data, b"package=") == APP, "session-owner")
            state = field(data, b"state=")
            # Null/idle/stopped/paused are all acceptable here; an inactive
            # retained media record cannot disprove a real UI pause.
            require(state == b"null" or re.match(rb"PlaybackState \{state=[012], position=", state),
                    "pause-resumed")
        require(power() == display_state, "interrupted-epoch")

    mark("bg-home-paused")
    p.probe("input", "keyevent", "KEYCODE_HOME")
    require(poll(lambda: activity(read_dump("activity", "activities"), True)) == task)
    mark("bg-display-off-paused")
    off = switch(screen)
    mark("bg-app-pause-hold")
    verify_paused(off, hidden=True)
    guest, host = elapsed(), time.monotonic_ns()
    time.sleep(3.2)
    verify_paused(off, hidden=True)
    held = elapsed() - guest
    require(3000 <= held <= 12000 and abs(held - (time.monotonic_ns() - host)//1000000) <= 800)
    mark("bg-app-wake")
    awake = switch(off)
    p.probe("input", "keyevent", "82")
    require(poll(lambda: activity(read_dump("activity", "activities"), True)) == task)
    verify_paused(awake, hidden=True)
    mark("bg-app-return")
    return_to_task()
    for _ in range(2):
        verify_paused(awake, hidden=False)
        tree = parked(State(False, position * 1000, 0))
        if _ == 0:
            time.sleep(1.5)
    return awake, tree, held


def return_to_task():
    result = p.sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                  "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", p.APP + "/.MainActivity")
    require(re.findall(rb"(?m)^Status: ([^\r\n]+)\r?$", result) == [b"ok"] and not re.search(rb"Error:|Exception", result))


def background(receipt, mark):
    mark("bg-user-profile")
    pid = p.process_pid(p.probe)
    require(pid and p.probe("settings", "get", "secure", "user_setup_complete").strip() == b"1")
    mark("bg-own-task")
    task = activity(read_dump("activity", "activities"), False)
    mark("bg-initial-display")
    screen = power()
    require(screen and screen[0] == b"ON")
    initial = receipt["paused_reread_s"]
    parked(State(False, initial * 1000, 0))
    awake, tree, held = app_pause_cycle(pid, task, screen, initial, mark)
    mark("bg-explicit-play")
    tapped = elapsed()
    p.tap(tree, "Play")
    nodes = p.wait(lambda n: p.player(n, TITLE, True)
                   and p.clock(n, DURATION) >= initial + 2, quiet=False, seconds=12)
    mark("bg-playing-service")
    svc = service(read_dump("activity", "services", p.APP), pid)
    resumed = verify(pid, task, svc, awake, False)
    step = resumed.state.pos - initial * 1000
    err = step - (resumed.guest - tapped)
    require(resumed.state.playing and resumed.state.updated >= tapped and step > 0
            and -1600 <= err <= 1600 + 999
            and 0 <= resumed.state.pos // 1000 - p.clock(nodes, DURATION) <= 3)
    result = cycle(pid, task, svc, awake, resumed, mark)
    mark("bg-source-and-process-integrity")
    p.check_sources(dict(zip(p.FILES, receipt["wav_sha256"], strict=True)))
    require(p.process_pid(p.probe) == pid and p.crash_summary(p.probe)[0] == p.NO_CRASH)
    require(p.sha(p.APK.read_bytes()) == receipt["apk_sha256"])
    result.update(app_pause_off_hold_ms=held, app_pause_ui_s=initial,
                  stopped_activity_same_service=True, media_title_generic=True, display_off_asleep=True)
    return result


def run(out, mark):
    require(os.environ.get("EH29_BACKGROUND") == "true" and os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_OS") == "Linux")
    # No adb until the existing hosted-only owner/attempt/AVD/branch checks.
    p.run(out, lambda stage: mark("import-passed" if stage == "passed" else stage))
    path = out / "receipt.json"
    receipt = json.loads(path.read_text("ascii"))
    stage = "bg-start"

    def step(name):
        nonlocal stage
        stage = name
        mark(name)

    try:
        receipt["background"] = background(receipt, step)
    except Gap as failure:
        # Gap codes originate only from the literal checks above.
        mark(stage + "." + failure.code)
        raise
    mark("bg-receipt")
    receipt["scope"] = "Debug AVD UI and sampled MediaSession clocks only; no sound, physical lock, endurance or signing proof"
    report = json.dumps(receipt, sort_keys=True, indent=2) + "\n"
    require(len(report) <= 2048)
    path.write_text(report, encoding="ascii")
    mark("passed")


if __name__ == "__main__":
    output = Path(os.environ["RUNNER_TEMP"]) / "eh29-import"
    try:
        run(output, lambda stage: (output / "stage.txt").write_text(stage + "\n", encoding="ascii"))
    except Exception:
        raise SystemExit("API 29 background proof incomplete; see the bounded stage marker") from None
