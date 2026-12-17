"""Supplement the plain adaptive lane on its clean, synthetic, API 35 emulator."""
import hashlib
import json

from android_home_glass_smoke import APP, TABS

# Physical pixels, density, system font scale. Do not infer a tablet from its model.
TABLET = (1280, 900, 160, 1.0)
PORTRAIT = (800, 1280, 160, 1.0)
MEDIUM = (600, 960, 160, 1.0)
LANDSCAPE = (800, 360, 160, 1.0)
SHALLOW = (640, 320, 160, 2.0)
PHONE = (720, 1600, 320, 1.0)
NARROW = (640, 1280, 320, 2.0)


def _targets(nodes, box, config, active):
    """Find enabled owners, not decorative icon or text bounds. No fixed tap positions."""
    width, height, dpi, _ = config
    minimum = 48 * dpi // 160
    parents = {child: parent for parent in nodes for child in parent}

    def owner(label, *, tab=False, area=lambda b: True, desc=False):
        hits = {}
        for leaf in nodes:
            if leaf.get("content-desc") != label and (desc or leaf.get("text") != label):
                continue
            node = leaf
            while node is not None and node.get("package") == APP:
                selected = node.get("selected") == "true" or node.get("checked") == "true"
                if node.get("clickable") == "true" or (selected and node.get("focusable") == "true"):
                    b = box(node)
                    if b and node.get("enabled") == "true" and area(b):
                        l, t, r, bottom = b
                        if (0 <= l < r <= width and 0 <= t < bottom <= height
                                and min(r - l, bottom - t) >= minimum and (not tab or selected == (label == active))):
                            hits[node] = b
                    break
                node = parents.get(node)
        return next(iter(hits.values())) if len(hits) == 1 else None

    tabs = {label: owner(label, tab=True) for label in TABS}
    if not all(tabs.values()):
        return None
    a, b, c = tabs.values()
    if not (a[2] <= b[0] and b[2] <= c[0] and min(a[1], b[1], c[1]) > height * .45
            and max(a[1], b[1], c[1]) < min(a[3], b[3], c[3])):
        return None
    return tabs, owner


def prove(out, first, second, *, adb, sh, layout, wait, click, find, box, resumed_package, appearance_frame):
    if (adb("emu", "avd", "name").splitlines()[0].strip() != b"eh-adaptive"
            or sh("getprop", "ro.build.version.sdk").strip() != b"35"
            or {first, second} != {"QA-Tide-A", "QA-Tide-B"}):
        raise RuntimeError("Expected the isolated API 35 adaptive fixture")
    root = out / "window-sizes"
    root.mkdir()
    records = {}
    sh("svc", "wifi", "disable")
    sh("cmd", "connectivity", "airplane-mode", "enable")
    if sh("settings", "get", "global", "airplane_mode_on").strip() != b"1":
        raise RuntimeError("Window checks require the offline AVD")

    def check(config):
        w, h, dpi, scale = config
        if (not sh("wm", "size").strip().endswith(f"size: {w}x{h}".encode())
                or not sh("wm", "density").strip().endswith(f"density: {dpi}".encode())
                or float(sh("settings", "get", "system", "font_scale").strip()) != scale
                or resumed_package() != "earhaven"):
            raise RuntimeError("Unexpected window, font, density or foreground activity")

    def resize(config):
        w, h, dpi, scale = config
        layout(w, h, scale)
        if dpi != 160:
            sh("wm", "density", str(dpi))

    def tap(rect):
        l, t, r, b = rect
        sh("input", "tap", str((l + r) // 2), str((t + b) // 2))

    def frame(nodes, config, page):
        controls = _targets(nodes, box, config, page)
        if not controls or find(nodes, "Minimize to library"):
            return None
        tabs, owner = controls
        width, height, dpi, _ = config
        bottom = min(b[1] for b in tabs.values())
        if page == "Library":
            # Only the actual mini-player, not the duplicate row or cover icon.
            def beside(b):
                return b[2] <= tabs["Listen"][0] and b[1] < tabs["Listen"][3] and b[3] > bottom

            lead = owner(first, area=beside, desc=True)
            toggle = owner("Play", area=beside, desc=True)
            if lead and toggle and lead[2] <= toggle[0] and not owner("Pause", area=beside, desc=True):
                return dict(tabs, shortcut=lead, transport=toggle)
        elif page == "Settings":
            style, language = owner("Mist"), owner("System default")
            if (style and language and style[2] <= width / 2 <= language[0]
                    and max(style[1], language[1]) < min(style[3], language[3])
                    and max(style[3], language[3]) < bottom):
                return dict(tabs, style=style, language=language)
        else:
            play = owner("Play")
            favorite = [target for name in (first, second)
                        if (target := owner("Add " + name + " to Favorites"))
                        and play and target[0] >= play[2] and max(target[1], play[1]) < min(target[3], play[3])]
            folder = owner("Choose folder")
            if not play or len(favorite) != 1 or find(nodes, "Pause") or find(nodes, "Restore queue"):
                return None
            if not (24 * dpi // 160 <= play[1] and max(play[3], favorite[0][3]) < bottom):
                return None
            if config in (TABLET, LANDSCAPE):
                if not folder or folder[2] > play[0] or folder[3] >= bottom:
                    return None
            elif config in (PORTRAIT, MEDIUM, PHONE) and (not folder or folder[3] > play[1] or folder[0] < width / 2):
                return None
            return dict(tabs, play=play, favorite=favorite[0], folder=folder)
        return None

    def shot(name, config, page, *, align_top=False):
        resize(config)
        w, h, dpi, scale = config
        _, nodes = wait(lambda n: _targets(n, box, config, page), "No accessible tabs: " + name)
        check(config)
        if align_top:
            # Re-anchor the photograph after moving it out of the list and back.
            x = str(w // 5)
            sh("input", "swipe", x, str(h // 4), x, str(h * 3 // 5), "520")
        _, nodes = wait(lambda n: frame(n, config, page), "Wrong adaptive layout: " + name)
        observed = frame(nodes, config, page)
        raw = adb("exec-out", "screencap", "-p")
        wait(lambda n: frame(n, config, page) == observed, "Moving controls: " + name)
        check(config)
        rgb = appearance_frame(raw, dimensions=(w, h))
        colors = {rgb(x, y) for x in range(10, w, 19) for y in range(34, h - 32, 19)}
        if len(colors) < 12:
            raise RuntimeError("Blank window capture: " + name)
        (root / (name + ".png")).write_bytes(raw)
        records[name] = dict(px=[w, h], dpi=dpi, dp=[w * 160 // dpi, h * 160 // dpi], font_scale=scale,
                             page=page, bounds_px=observed, sha256=hashlib.sha256(raw).hexdigest())
        return observed

    try:
        # The base lane has already imported, searched, played and resized both ways.
        # Pause the in-app transport before extending the run beyond the fixture duration.
        def pause(nodes):
            pair = _targets(nodes, box, TABLET, "Library")
            if pair:
                tabs, owner = pair
                return owner("Pause", desc=True, area=lambda b: b[1] >= tabs["Listen"][1] - 8)
        _, live = wait(pause, "No playing mini-player at the adaptive baseline")
        tap(pause(live))
        wait(lambda n: frame(n, TABLET, "Library"), "Pause did not preserve the selected title")
        shot("library-landscape", LANDSCAPE, "Library")
        dock = shot("library-shallow-2x", SHALLOW, "Library")
        tap(dock["Settings"])
        wait(lambda n: _targets(n, box, SHALLOW, "Settings"), "Icon-only Settings did not open")
        shot("settings-portrait", PORTRAIT, "Settings")
        settings = shot("settings-wide", TABLET, "Settings")
        tap(settings["Library"])
        wait(lambda n: frame(n, TABLET, "Library") and find(n, "Clear search") and find(n, "Open player")
             and find(n, "Up next: " + second), "Lost query, track or queue after resizing and tab changes")

        sh("am", "force-stop", APP)
        launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                    "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        if b"Status: ok" not in launch:
            raise RuntimeError("Adaptive cold start failed")
        _, cold = wait(lambda n: _targets(n, box, TABLET, "Listen") and find(n, first)
                       and (find(n, "Restore queue") or find(n, "Play")), "Synthetic library did not reopen")
        if find(cold, "Restore queue"):
            # This is the disposable AVD's own saved position; no file or library entry is removed.
            click("Clear saved session")
            wait(lambda n: find(n, "Cancel") and find(n, "Clear saved session"),
                 "No confirmation for the synthetic queue")
            click("Clear saved session", last=True)
        shot("home-wide", TABLET, "Listen")
        shot("home-portrait", PORTRAIT, "Listen", align_top=True)
        shot("home-medium", MEDIUM, "Listen", align_top=True)
        shot("home-phone", PHONE, "Listen", align_top=True)
        shot("home-narrow-2x", NARROW, "Listen", align_top=True)
        shot("home-landscape", LANDSCAPE, "Listen")
    finally:
        resize(TABLET)

    (root / "observations.json").write_text(json.dumps({
        "scope": "API 35 isolated AVD; synthetic WAV; native window and 48dp control bounds. "
                 "Not physical devices, actual split-screen, hinge, audio quality or TalkBack.",
        "apk_sha256": (out / "apk-sha256.txt").read_text().strip(), "frames": records,
    }, indent=2) + "\n", encoding="ascii")
    (root / "screenshots.sha256").write_text("".join(
        f"{item['sha256']}  {name}.png\n" for name, item in records.items()), encoding="ascii")
