"""Opt-in six-locale Library scope evidence on the clean, offline editorial AVD."""
import hashlib
import json

from android_home_glass_smoke import APP, _clickable
from android_home_large import MIN_TOUCH, SIZE, _contrast
from android_locale_smoke import EXPECTED, check_override, radio_group
from android_player_large import _steady

# Navigation (Listen, Library), filters, then a distinct body anchor for each scope.
LABELS = {
    "en-US": (("Listen", "Library"), ("All", "Favorites", "Playlists"),
              ("Search library", "No favorites yet", "No playlists yet")),
    "en-GB": (("Listen", "Library"), ("All", "Favourites", "Playlists"),
              ("Search library", "No favourites yet", "No playlists yet")),
    "ja": (("聴く", "ライブラリ"), ("すべて", "お気に入り", "プレイリスト"),
           ("ライブラリを検索", "お気に入りはまだありません", "プレイリストはまだありません")),
    "ko": (("듣기", "보관함"), ("전체", "즐겨찾기", "플레이리스트"),
           ("보관함 검색", "아직 즐겨찾기가 없습니다", "아직 플레이리스트가 없습니다")),
    "zh-Hans": (("聆听", "资料库"), ("全部", "收藏", "歌单"),
                ("搜索曲库", "还没有收藏的音频", "还没有歌单")),
    "zh-Hant": (("聆聽", "資料庫"), ("全部", "收藏", "播放清單"),
                ("搜尋資料庫", "還沒有收藏的曲目", "還沒有播放清單")),
}

SCOPES = ("all", "favorites", "playlists")

# The two actual overflowing locales in the prior API 35 run.
PLAYLIST_LABELS = {
    "ja": ("新規プレイリスト", "プレイリスト名", "プレイリストを作成", "キャンセル",
           "プレイリストを作成して、好きな曲をまとめましょう。"),
    "ko": ("새 플레이리스트", "플레이리스트 이름", "플레이리스트 만들기", "취소",
           "플레이리스트를 만들어 함께 듣고 싶은 트랙을 모아 보세요."),
}


def selected(node):
    return node.get("selected") == "true" or (
        node.get("checkable") == "true" and node.get("checked") == "true")


def navigation(nodes, tag, section, box, height):
    listen, library = LABELS[tag][0]
    names = (listen, library, EXPECTED[tag][1])
    targets = [_clickable(nodes, label, box, SIZE[0], height, tab=True) for label in names]
    if not all(targets) or [i for i, (node, _) in enumerate(targets) if selected(node)] != [section]:
        return None
    boxes = [bounds for _, bounds in targets]
    return boxes if all(height - 100 <= b[3] <= height for b in boxes) else None


def scope_frame(nodes, tag, current, *, box, find, title, reject=lambda _reason: None):
    _, names, anchors = LABELS[tag]
    tabs = navigation(nodes, tag, 1, box, SIZE[1])
    headers = [b for b in find(nodes, LABELS[tag][0][1]) if b[1] < 250]
    if not tabs:
        return reject("navigation")
    if len(headers) != 1:
        return reject("header")
    if find(nodes, EXPECTED[tag][4]):
        return reject("not-paused")
    before = headers[0][3]
    after = min(b[1] for b in tabs)
    body = find(nodes, anchors[current])
    if len(body) != 1 or any(find(nodes, a) for i, a in enumerate(anchors) if i != current):
        return reject("scope-body")
    if not find(nodes, title, area=lambda b: after - 205 <= b[1] < b[3] <= after):
        return reject("mini-player-title")
    after = min(after, body[0][1])
    parents = {child: parent for parent in nodes for child in parent}
    hits = []
    labels = []
    states = []
    for index, name in enumerate(names):
        matching = [n for n in nodes if n.get("package") == APP and n.get("text") == name and
                    (rect := box(n)) and before <= rect[1] < rect[3] <= after]
        if len(matching) != 1:
            return reject(f"label-{index}")
        label = node = matching[0]
        while node is not None and node.get("package") == APP:
            if node.get("clickable") == "true" or selected(node):
                break
            node = parents.get(node)
        if node is None or node.get("enabled") != "true" or not (rect := box(node)):
            return reject(f"enabled-target-{index}")
        l, t, r, b = rect
        if not (0 <= l < r <= SIZE[0] and before <= t < b <= after
                and r - l >= MIN_TOUCH and b - t >= MIN_TOUCH):
            return reject(f"target-bounds-{index}")
        x, y, ink_right, ink_bottom = box(label)
        if not (l + 4 <= x < ink_right <= r - 4 and t + 4 <= y < ink_bottom <= b - 4):
            return reject(f"label-inset-{index}")
        hits.append(rect)
        labels.append((x, y, ink_right, ink_bottom))
        states.append(selected(node))
    if states != [i == current for i in range(3)]:
        return reject("selected-scope")
    for i, (l, t, r, b) in enumerate(hits):
        for p, q, s, z in hits[:i]:
            if not (z <= t or (q == t and s <= l)):
                return reject(f"target-order-{i}")
    rows = len({b[1] for b in hits})
    if tag == "en-US" and rows != 1:
        raise RuntimeError("The previously verified en-US single filter row regressed")
    return {"targets": hits, "text": labels, "rows": rows}


def playlist_action_frame(nodes, tag, title, box, find):
    action = PLAYLIST_LABELS[tag][0]
    dock = _clickable(nodes, title, box, *SIZE)
    button = _clickable(nodes, action, box, *SIZE)
    heading = find(nodes, LABELS[tag][2][2])
    labels = find(nodes, action)
    if not dock or not button or len(heading) != 1 or len(labels) != 1:
        return None
    l, t, r, b = button[1]
    x, y, u, v = labels[0]
    if (min(r - l, b - t) < MIN_TOUCH or not heading[0][3] <= t < b <= dock[1][1] - 8
            or not (l <= x < u <= r and t <= y < v <= b)):
        return None
    return {"button": button[1], "dock": dock[1]}


def blank_playlist_dialog(nodes, tag, box, find):
    action, name, create, cancel, _ = PLAYLIST_LABELS[tag]
    if not all(find(nodes, x) for x in (action, name, create, cancel)) or not _clickable(nodes, cancel, box, *SIZE):
        return False
    parents = {child: parent for parent in nodes for child in parent}
    for node in nodes:
        if node.get("package") != APP or create not in (node.get("text"), node.get("content-desc")):
            continue
        while node is not None and node.get("package") == APP:
            if node.get("enabled") == "false" and box(node):
                return True
            node = parents.get(node)
    return False


def prove(out, title, *, adb, sh, layout, wait, click, capture, find, box, stage,
          resumed_package, appearance_frame):
    if (sh("getprop", "ro.build.version.sdk").strip() != b"35"
            or sh("settings", "get", "global", "airplane_mode_on").strip() != b"1"
            or not any(sh("getprop", k).strip() == b"1" for k in ("ro.boot.qemu", "ro.kernel.qemu"))):
        raise RuntimeError("Expected a clean offline API 35 AVD")
    check_override(sh, "")
    dest = out / "library-filters"
    dest.mkdir()
    records = {}
    empty_playlist_checks = {}
    current_tag = "en-US"

    def config(height, dpi, scale):
        if (not sh("wm", "size").strip().endswith(f"size: {SIZE[0]}x{height}".encode())
                or not sh("wm", "density").strip().endswith(f"density: {dpi}".encode())
                or float(sh("settings", "get", "system", "font_scale").strip()) != scale):
            raise RuntimeError("Unexpected library-filter viewport")

    def tap(rect):
        x, y, r, b = rect
        sh("input", "tap", str((x+r)//2), str((y+b)//2))

    def set_language(tag):
        height = 1440
        layout(SIZE[0], height, 1.0)
        config(height, 160, 1.0)
        nav = lambda n: navigation(n, current_tag, 1, box, height)
        _, nodes = wait(nav, "Library navigation unavailable before locale change")
        tap(nav(nodes)[2])

        def settings(n, lang, override):
            return navigation(n, lang, 2, box, height) and radio_group(n, box, override)
        override = current_tag if records else ""
        for step in range(9):
            _, nodes = wait(lambda n: navigation(n, current_tag, 2, box, height),
                            "Could not find localized Settings")
            if settings(nodes, current_tag, override):
                break
            if step == 8:
                raise RuntimeError("Could not expose all genuine language options")
            # Use the Settings gutter, avoiding the glass sliders and nav bar.
            start, end = ("830", "552") if step < 6 else ("552", "830")
            sh("input", "swipe", "16", start, "16", end, "600")

        click(EXPECTED[tag][0] if tag else EXPECTED[current_tag][2])
        actual = tag or "en-US"
        _, nodes = wait(lambda n: settings(n, actual, tag), "Localized radio selection disagreed")
        check_override(sh, tag)
        tap(navigation(nodes, actual, 2, box, height)[1])
        wait(lambda n: navigation(n, actual, 1, box, height), "Could not return to localized Library")

    def layout_large():
        layout(*SIZE, 1.0)
        sh("wm", "density", "240")
        sh("settings", "put", "system", "font_scale", "2.0")
        config(SIZE[1], 240, 2.0)

    try:
        for tag in LABELS:
            stage("library-filters-" + tag + "-language")
            set_language(tag)
            current_tag = tag
            layout_large()

            def frame(n, current, reject=lambda _reason: None):
                if resumed_package() != "earhaven":
                    return reject("foreground")
                return scope_frame(n, tag, current, box=box, find=find, title=title, reject=reject)

            def stable(current):
                previous = None
                verdict = "no-fresh-hierarchy"

                def record(code):
                    nonlocal verdict
                    verdict = code

                def same(n):
                    nonlocal previous
                    verdict_before = previous
                    record("awaiting-stable-frame")
                    a = frame(n, current, reject=record)
                    previous = a
                    return a is not None and a == verdict_before

                try:
                    wait(same, "No stable Library evidence")
                except RuntimeError:
                    # Fixed structural codes only: never emit UI XML, app data or screenshots.
                    raise RuntimeError(f"Library scope {tag}/{SCOPES[current]} rejected: {verdict}") from None
                return previous

            baseline = stable(0)
            receipt = {}
            for index in (0, 1, 2, 0):
                scope = SCOPES[index]
                stage("library-filters-" + tag + "-" + scope)
                # Tap every scope, including All again after playlists.
                tap(baseline["targets"][index])
                observed = stable(index)
                if observed["targets"] != baseline["targets"]:
                    raise RuntimeError("Selected font weight moved the scope targets")
                if scope in receipt:
                    if observed != receipt[scope]["geometry"]:
                        raise RuntimeError("Returning to All did not restore the initial content layout")
                    continue
                key = tag.lower() + "-" + scope
                verify_empty = index == 2 and tag in PLAYLIST_LABELS

                def allowed(n):
                    return frame(n, index) == observed and (
                        not verify_empty or playlist_action_frame(n, tag, title, box, find) is not None)
                nodes = capture("library-filters/" + key, allowed)
                raw = (dest / (key + ".png")).read_bytes()
                rgb = appearance_frame(raw, dimensions=SIZE)
                if stable(index) != observed:
                    raise RuntimeError("Scope geometry changed after capture")
                other = appearance_frame(adb("exec-out", "screencap", "-p"), dimensions=SIZE)
                _steady(rgb, other, observed["text"])
                receipt[scope] = {
                    "geometry": observed,
                    "sha256": hashlib.sha256(raw).hexdigest(),
                    "contrast_samples": [_contrast(rgb, rect, "title") for rect in observed["text"]],
                }
                if verify_empty:
                    geometry = playlist_action_frame(nodes, tag, title, box, find)
                    if geometry is None:
                        raise RuntimeError("The empty playlist action is not fully visible")
                    _steady(rgb, other, (geometry["button"],))
                    stage("library-filters-" + tag + "-open-cancel-playlist")
                    tap(geometry["button"])
                    _, dialog = wait(lambda n: resumed_package() == "earhaven"
                                     and blank_playlist_dialog(n, tag, box, find),
                                     "New playlist did not open a blank form with Create disabled")
                    cancel_target = _clickable(dialog, PLAYLIST_LABELS[tag][3], box, *SIZE)
                    tap(cancel_target[1])
                    wait(lambda n: allowed(n) and not find(n, PLAYLIST_LABELS[tag][1]),
                         "Cancel did not dismiss the form and return to the same empty scope")
                    if stable(index) != observed:
                        raise RuntimeError("Cancelling changed the scope geometry")
                    stage("library-filters-" + tag + "-read-playlist-help")
                    hint = PLAYLIST_LABELS[tag][4]

                    def visible_help(n):
                        rects = find(n, hint)
                        dock = _clickable(n, title, box, *SIZE)
                        return (resumed_package() == "earhaven" and len(rects) == 1 and dock is not None
                                and navigation(n, tag, 1, box, SIZE[1]) is not None
                                and not find(n, EXPECTED[tag][4])
                                and 60 <= rects[0][1] < rects[0][3] <= dock[1][1] - 18)

                    _, tree = wait(lambda n: visible_help(n) or allowed(n), "Could not inspect playlist help")
                    if not visible_help(tree):
                        sh("input", "swipe", "16", "768", "16", "510", "650")
                        wait(visible_help, "The complete playlist explanation was not reachable by scrolling")
                        sh("input", "swipe", "16", "494", "16", "794", "650")
                    if stable(index) != observed:
                        raise RuntimeError("Returning from playlist help changed the scope or paused item")
                    empty_playlist_checks[tag] = {"cta_bounds_px": geometry["button"],
                                                 "mini_player_top_px": geometry["dock"][1],
                                                 "blank_create_disabled_then_cancelled": True,
                                                 "full_help_reachable": True}
            check_override(sh, tag)
            records[tag] = receipt
        stage("library-filters-return-system")
        set_language("")
    finally:
        layout(*SIZE, 1.0)

    (dest / "observations.json").write_text(json.dumps({
        "viewport": "API 35, 540x1200, 240dpi, 360x800dp; system font_scale 2.0",
        "apk_sha256": (out / "apk-sha256.txt").read_text().strip(),
        "scope": "Real locale and scope taps, complete UI labels, 48dp targets, sampled pixels and scope body changes. "
                 "Review original glyphs visually; not OCR for every script, VoiceOver, TalkBack, RTL or device proof.",
        "roundtrip": "All -> Favorites -> Playlists -> All per locale; restored system language.",
        "frames": records,
        "empty_playlist_checks": empty_playlist_checks,
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (dest / "screenshots.sha256").write_text("".join(
        f"{entry['sha256']}  {tag.lower()}-{scope}.png\n"
        for tag, frames in records.items() for scope, entry in frames.items()), encoding="ascii")
