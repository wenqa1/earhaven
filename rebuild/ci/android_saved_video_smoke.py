"""Opt-in API 35 isolated AVD proof. Called only by android_adaptive_smoke.py."""
import re
import time

APP = "com.earhaven.rebuild"
FILM = "QA-Film.mp4"
MUTE = "QA-Mute.mp4"
REJECT = "Cannot play this MP4. Choose a video with sound in a format supported by this device."


def require_document_picker(activities, package):
    # Do not log the activity dump or any provider URI. Require the intent for
    # the visible DocumentsUI package, not the separate GET_CONTENT viewer.
    intent = rb"\bact=android\.intent\.action\.OPEN_DOCUMENT(?=\s|})"
    component = b"cmp=" + package.encode() + b"/"
    if not any(re.search(intent, row) and component in row and b"typ=video/mp4 " in row
               for row in activities.splitlines()):
        raise RuntimeError("The visible picker did not expose an MP4 OPEN_DOCUMENT intent")


def clock(nodes, duration=48):
    """The saved player has separate elapsed and Unicode-minus remaining labels."""
    def seconds(prefix):
        values = [60 * int(m[1]) + int(m[2]) for node in nodes if node.get("package") == APP
                  and (m := re.fullmatch(prefix + r"([0-2]):([0-5]\d)", node.get("text", "")))]
        return values[0] if len(values) == 1 else -1

    current, remaining = seconds(""), seconds("−")
    if current < 0 or remaining <= 0 or not duration - 1 <= current + remaining <= duration:
        return -1
    return current


def assert_continuity(before, after):
    # UI dumps take non-zero time. Bracket each sample and allow rounding plus
    # one player tick; a positive clock alone would not detect a decoder restart.
    first, _, first_end = before
    last, last_start, last_end = after
    if (first < 0 or last <= first or last - first < last_start - first_end - 2
            or last - first > last_end - before[1] + 2):
        raise RuntimeError("Video clock skipped, rewound or stalled across picture switch")


def wav_result_pane(nodes, find, title, upcoming):
    """Locate actual filtered Library results, not the two player surfaces."""
    search = [n for n in nodes if n.get("package") == APP and
              n.get("class") == "android.widget.EditText" and n.get("text") == "QA-Tide"]
    if len(search) != 1:
        return None
    parents = {child: parent for parent in nodes for child in parent}
    pane = parents.get(search[0])
    if pane is None or pane.get("package") != APP:
        return None
    results = list(pane.iter("node"))
    if not all(find(results, label) for label in ("Clear search", "2 tracks", title, upcoming)):
        return None
    if find(results, FILM) or find(results, "Open player"):
        return None
    bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", pane.get("bounds", ""))
    if bounds:
        l, t, r, b = map(int, bounds.groups())
        if l < r and t < b:
            return l, t, r, b
    return None


def saved_video_proof(title, upcoming, out, *, adb, sh, layout, wait, click, capture, find,
                      choose, wide, video_scene):
    left = lambda b: b[0] < 640
    right = lambda b: b[0] > 640
    bottom = lambda b: b[1] > 930
    layout(1280, 900, 1.0)
    wait(wide, "Expected the original two-WAV selection")
    click(upcoming, area=left)
    wait(lambda n: find(n, upcoming, area=right), "Could not refresh the synthetic queue")
    click(title, area=left)
    wait(wide, "Could not restore the original WAV order")
    layout(540, 1200, 1.0)
    wait(lambda n: find(n, title, area=bottom), "Missing initial narrow mini-player")
    click("Listen", last=True)
    next_label = "Up next: " + upcoming + ".wav"
    _, nodes = wait(lambda n: find(n, next_label) and clock(n, 120) >= 0, "WAV player missing")
    if find(nodes, "Play"):
        click("Play")
    wait(lambda n: find(n, "Pause") and clock(n, 120) >= 2, "WAV clock did not advance")
    click("Pause")

    def parked(n):
        return all(find(n, label) for label in (title, "Play", "Paused", next_label))

    before = capture("saved-00-parked", lambda n: parked(n) and clock(n, 120) > 0)
    position = clock(before, 120)

    def check_queue(name):
        click("Queue")
        labels = ("Close queue", "Current track", title + ".wav", upcoming + ".wav",
                  "Remove " + upcoming + ".wav from the queue")
        capture(name, lambda n: all(find(n, t) for t in labels) and not find(n, FILM)
                and not find(n, MUTE))
        click("Close queue")
        wait(lambda n: parked(n) and clock(n, 120) == position, "WAV position or order changed")

    check_queue("saved-01-original-queue")
    click("Minimize to library")
    click("Clear search")

    def library(n, count):
        return (find(n, f"{count} tracks") and find(n, "Add audio") and not find(n, "Clear search")
                and not find(n, MUTE) and not find(n, "Checking video and audio…")
                and not find(n, "Pause") and not find(n, "Close video") and not find(n, "Listen only")
                and not find(n, "Minimize to library") and len(find(n, FILM)) == count - 2)

    def same_audio(n):
        return find(n, title, area=bottom) and find(n, "Play", area=bottom)

    capture("saved-02-original-library", lambda n: library(n, 2) and same_audio(n))
    returned = choose(MUTE, video=True, saved=True)
    if not find(returned, REJECT):
        wait(lambda n: find(n, REJECT), "Silent MP4 lacked an explicit rejection", seconds=9)
    capture("saved-03-muted-rejected", lambda n: library(n, 2) and same_audio(n))
    choose(FILM, video=True, saved=True)
    added = "Add " + FILM + " to Favorites"
    favorite = "Remove " + FILM + " from Favorites"
    capture("saved-04-imported", lambda n: library(n, 3) and same_audio(n)
            and find(n, "Local video") and find(n, added))
    time.sleep(3)
    capture("saved-05-held", lambda n: library(n, 3) and same_audio(n))
    click("Listen", last=True)
    capture("saved-06-still-parked", lambda n: parked(n) and clock(n, 120) == position)
    check_queue("saved-07-unchanged-queue")
    click("Minimize to library")
    click(added)
    wait(lambda n: find(n, favorite), "Video favorite was not committed")

    def player(n, watching, playing):
        labels = ("Playback position", "Pause" if playing else "Play")
        if watching:
            labels += ("Listen only",)
        else:
            labels += (FILM, "Local video", "Show video", favorite, "Up next: " + title + ".wav")
        return (all(find(n, text) for text in labels) and clock(n) >= 0 and not find(n, "Close video")
                and not find(n, "Play" if playing else "Pause")
                and not find(n, "Show video" if watching else "Listen only"))

    def sample(name, watching):
        start = time.monotonic()
        current = capture(name, lambda n: player(n, watching, True))
        return clock(current), start, time.monotonic()

    def motion(prefix):
        # The full-screen saved surface sits slightly above the temporary viewer.
        first = None
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            frame = adb("exec-out", "screencap", "-p")
            try:
                scene = video_scene(frame, rows=(438, 452, 466))
            except RuntimeError:
                if first is not None:
                    raise
            else:
                if first is None:
                    first = scene
                    (out / (prefix + "-first.png")).write_bytes(frame)
                elif scene != first:
                    (out / (prefix + "-cut.png")).write_bytes(frame)
                    return first + " -> " + scene
            time.sleep(.35)
        raise RuntimeError("No visible color cut on the saved video surface")

    click(FILM)
    wait(lambda n: player(n, False, True) and 4 <= clock(n) <= 20, "Video did not start in Listen mode")
    sound = sample("saved-08-listening", False)
    click("Show video")
    image = sample("saved-09-watching", True)
    assert_continuity(sound, image)
    cut = motion("saved-10")
    click("Listen only")
    again = sample("saved-11-listening", False)
    assert_continuity(image, again)
    assert_continuity(sound, again)
    click("Pause")
    stopped = clock(capture("saved-12-paused", lambda n: player(n, False, False)))
    click("Show video")
    capture("saved-13-paused-watch", lambda n: player(n, True, False) and clock(n) == stopped)
    click("Listen only")
    capture("saved-14-paused-listen", lambda n: player(n, False, False) and clock(n) == stopped)

    # Force-stop and launch normally. No app-private reads, direct URI intents,
    # permission injection or reselection of the document after process death.
    sh("am", "force-stop", APP)
    launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
    if b"Status: ok" not in launch:
        raise RuntimeError("Saved video cold restart failed")
    click("Library", last=True)
    capture("saved-15-cold-library", lambda n: library(n, 3) and find(n, favorite) and find(n, "Local video")
            and not any(find(n, t, area=bottom) for t in (title, upcoming, FILM, "Play")))
    click(FILM)
    wait(lambda n: player(n, False, True) and clock(n) >= 1, "Cold video selection failed")
    click("Show video")
    cold = sample("saved-16-cold-watch", True)
    cold_cut = motion("saved-17-cold")
    click("Listen only")
    returned = sample("saved-18-cold-return", False)
    assert_continuity(cold, returned)
    click("Pause")
    wait(lambda n: player(n, False, False), "Cold player did not pause")
    click("Minimize to library")

    # Re-establish the two-WAV view for a separately enabled locale proof.
    layout(1280, 900, 1.0)
    wait(lambda n: find(n, "Open player", area=right), "Wide library not restored")
    click("Search library")
    sh("input", "text", "QA-Tide")
    sh("input", "keyevent", "66")
    _, filtered = wait(lambda n: wav_result_pane(n, find, title, upcoming),
                       "Could not restore the WAV filter")
    l, t, r, b = wav_result_pane(filtered, find, title, upcoming)
    click(title, area=lambda box: l <= box[0] < box[2] <= r and t <= box[1] < box[3] <= b)
    wait(wide, "Original WAV queue could not be restored")
    click("Pause", area=lambda b: b[1] > 650)
    wait(lambda n: wide(n) and not find(n, "Pause"), "Restored queue was not paused")
    (out / "saved-video-observations.txt").write_text(
        f"WAV {title}: held at {position}s with {upcoming} next. Silent MP4 rejected. "
        f"Listen -> Watch -> Listen: {sound[0]}s -> {image[0]}s -> {again[0]}s ({cut}). "
        f"Paused switch held {stopped}s. Favorite survived force-stop. "
        f"Cold Watch -> Listen: {cold[0]}s -> {returned[0]}s ({cold_cut}).\n")
