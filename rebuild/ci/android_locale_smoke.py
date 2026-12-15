"""API 35, en-US test AVD only. Called after the real adaptive import and play proof."""
import re
import time

APP = "com.earhaven.rebuild"
# Autonym, Settings tab, Follow System, palette heading, Pause action.
EXPECTED = {
    "zh-Hans": ("简体中文", "设置", "跟随系统", "配色", "暂停"),
    "zh-Hant": ("繁體中文", "設定", "跟隨系統", "配色", "暫停"),
    "en-GB": ("English (UK)", "Settings", "System default", "Colour palette", "Pause"),
    "en-US": ("English (US)", "Settings", "System default", "Color palette", "Pause"),
    "ja": ("日本語", "設定", "システム設定に従う", "カラーパレット", "一時停止"),
    "ko": ("한국어", "설정", "기기 설정 따르기", "색상 팔레트", "일시 정지"),
}


def radio_group(nodes, box, tag, large=False):
    """Require exactly one selection and seven full-sized, non-overlapping labelled rows."""
    choices = {"": EXPECTED[tag or "en-US"][2], **{t: row[0] for t, row in EXPECTED.items()}}
    parents = {child: parent for parent in nodes for child in parent}
    bottom = 0
    for current, name in choices.items():
        labels = [n for n in nodes if n.get("package") == APP and n.get("text") == name]
        if len(labels) != 1 or not box(labels[0]):
            return False
        node = labels[0]
        x, y, right, end = box(node)
        while node is not None and node.get("checkable") != "true":
            node = parents.get(node)
        if node is None or not box(node) or node.get("enabled") != "true":
            return False
        left, top, edge, base = box(node)
        if (node.get("checked") != str(current == tag).lower()
                or (current != tag and node.get("clickable") != "true")
                or top < bottom or base - top < 55 or edge - left < 48
                or not (left <= x < right <= edge and top <= y < end <= base)
                or (large and end - y < 30)):
            return False
        bottom = base
    return True


def check_override(sh, tag):
    # Read the OS record, never write a locale, app setting or preference.
    reply = sh("cmd", "locale", "get-app-locales", APP).decode().strip()
    pattern = r"Locales for " + re.escape(APP) + r" for user \d+ are \[([^\]]*)\]"
    match = re.fullmatch(pattern, reply)
    if not match or match[1] != tag:
        raise RuntimeError("App locale override disagrees with the visible selection: " + (tag or "System"))


def clock(nodes):
    def seconds(prefix):
        times = [60 * int(m[1]) + int(m[2]) for node in nodes if node.get("package") == APP
                 and (m := re.fullmatch(prefix + r"([0-2]):([0-5]\d)", node.get("text", "")))]
        return times[0] if len(times) == 1 else -1

    position, remaining = seconds(""), seconds("−")
    return position if remaining > 0 and 119 <= position + remaining <= 120 else -1


def locale_proof(first, second, out, *, sh, layout, wait, click, capture, find, box):
    if sh("getprop", "ro.build.version.sdk").strip() != b"35":
        raise RuntimeError("This language proof needs the isolated API 35 test image")
    check_override(sh, "")
    sh("settings", "put", "system", "screen_off_timeout", "300000")

    def settings(name, tag, live):
        _, tab, _, palette, pause = EXPECTED[tag or "en-US"]
        capture("locale-" + name, lambda n: radio_group(n, box, tag) and find(n, palette)
                and find(n, tab, area=lambda b: b[1] > 1200)
                and (find(n, first) and find(n, pause) if live else not find(n, pause)))
        check_override(sh, tag)

    def player(name, labels):
        begin = time.monotonic()
        nodes = capture("locale-" + name, lambda n: all(find(n, label) for label in (first, *labels))
                        and clock(n) > 0)
        return clock(nodes), begin, time.monotonic()

    # Start a fresh 120 s WAV through the Library, including after optional video/timer tests.
    layout(1280, 900, 1.0)
    left, right = lambda b: b[0] < 640, lambda b: b[0] > 640
    wait(lambda n: find(n, "Open player", area=right), "Expected wide library before language check")
    click(second, area=left)
    wait(lambda n: find(n, second, area=right), "Second WAV was not selected")
    click(first, area=left)
    wait(lambda n: find(n, first, area=right) and find(n, "Up next: " + second, area=right),
         "Expected a fresh two-item queue")
    layout(540, 1440, 1.0)
    bottom = lambda b: b[1] > 1200
    _, mini = wait(lambda n: find(n, first, area=bottom) and
                   any(find(n, label, area=bottom) for label in ("Pause", "Play")), "Narrow mini-player not found")
    if find(mini, "Play", area=bottom):
        click("Play", area=bottom)
    click("Listen", last=True)
    before, begin, started = player("music-before", ("Now playing", "Pause", "Up next: " + second + ".wav"))
    click("Minimize to library")
    click("Settings", last=True)
    settings("system-before", "", True)
    for tag in EXPECTED:
        click(EXPECTED[tag][0])
        settings("live-" + tag, tag, True)

    click("듣기", last=True)
    after, finishing, end = player("music-after", ("지금 재생 중", "일시 정지", "다음 트랙: " + second + ".wav"))
    if not (after > before and finishing - started - 3 <= after - before <= end - begin + 3):
        raise RuntimeError("The music clock did not follow elapsed time across language changes")
    click("일시 정지")
    wait(lambda n: find(n, "일시 정지됨") and find(n, "재생"), "Could not explicitly pause audio")
    (out / "LOCALE-PLAYBACK-PASS.txt").write_text(
        f"Observed {first} at {before}s -> {after}s with {second} still next. "
        "UI clock, title and transport controls only; not audible continuity.\n")

    # Reopen each choice without writing preferences or injecting launch defaults.
    current = "ko"
    for target in ("ja", "en-US", "en-GB", "zh-Hant", "zh-Hans", "", None):
        sh("am", "force-stop", APP)
        start = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                   "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        if b"Status: ok" not in start:
            raise RuntimeError("Language cold start failed")
        click(EXPECTED[current or "en-US"][1], last=True)
        settings("cold-" + (current or "system"), current, False)
        if target is not None:
            click(EXPECTED[target][0] if target else EXPECTED[current][2])
            settings("selected-" + (target or "system"), target, False)
            current = target

    # Scroll from the top of Settings at 2x; stay in the left content gutter,
    # outside the sliders. Check actual radio/label bounds, not just text presence.
    layout(420, 1200, 2.0)
    if float(sh("settings", "get", "system", "font_scale")) != 2:
        raise RuntimeError("AVD did not accept the large-text configuration")
    for _ in range(12):
        _, nodes = wait(lambda n: find(n, "Settings", area=lambda b: b[1] > 900), "Settings missing at 2x")
        if radio_group(nodes, box, "", True):
            break
        sh("input", "swipe", "16", "780", "16", "500", "650")
    else:
        raise RuntimeError("Could not expose all language choices at 2x")
    capture("locale-large-system", lambda n: radio_group(n, box, "", True))
    click("English (UK)")
    capture("locale-large-uk", lambda n: radio_group(n, box, "en-GB", True))
    check_override(sh, "en-GB")
    click("System default")
    capture("locale-large-return", lambda n: radio_group(n, box, "", True))
    check_override(sh, "")
    (out / "LOCALE-PASS.txt").write_text(
        "Native API 35 en-US emulator: six choices plus System, checked localized headings, "
        "OS app override, force-stop persistence and 420dp 2x picker targets. "
        "No system locale changed; not a device, TalkBack or API 29 proof.\n")
