"""Supplement the normal appearance proof only on the workflow's disposable API 35 AVD."""
import hashlib
import json
import os
import time

from android_home_glass_smoke import APP, _clickable, _tabs

SIZE = (360, 900)  # 160 dpi: preserve the existing native thumb calibration.
STAGES = ("normal", "large", "frost", "highlight", "off", "cold-off", "on", "reset")
SLIDERS = ("Frost strength", "Edge highlight")


def _preflight(serial, adb, sh):
    temp = os.environ.get("RUNNER_TEMP", "")
    if (serial != "emulator-5556" or os.environ.get("GITHUB_ACTIONS") != "true"
            or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted"
            or os.environ.get("GITHUB_REPOSITORY") != "wenqa1/earhaven"
            or os.environ.get("GITHUB_REF") != "refs/heads/6.3achonggou"
            or os.environ.get("EARHAVEN_ANDROID_APPEARANCE_PROOF") != "true"
            or os.environ.get("EARHAVEN_ANDROID_ADAPTIVE_REQUESTED") != "true"
            or not temp or os.environ.get("ANDROID_AVD_HOME") != temp + "/eh-adaptive-avd"
            or adb("emu", "avd", "name").splitlines()[:1] != [b"eh-adaptive"]
            or sh("getprop", "ro.build.version.sdk").strip() != b"35"
            or not any(sh("getprop", k).strip() == b"1" for k in ("ro.boot.qemu", "ro.kernel.qemu"))):
        raise RuntimeError("Expected the hosted adaptive AVD")


def _panel(nodes, box, enabled, sample):
    tabs = _tabs(nodes, "Settings", box, *SIZE)
    toggle = _clickable(nodes, "Frosted panels", box, *SIZE)
    reset = _clickable(nodes, "Reset glass effects", box, *SIZE)
    if not (tabs and toggle and reset):
        return None
    switch, row = toggle
    if switch.get("checkable") != "true" or switch.get("checked") != str(enabled).lower():
        return None
    # Restrict the geometry to the real panel, above the navigation and below the status bar.
    parent = next((n for n in nodes if switch in n), None)
    if (parent is None or parent.get("package") != APP or len(parent) != 6 + int(sample)
            or parent[0] is not switch or parent[-1] is not reset[0]):
        return None
    rects = [box(child) for child in parent]
    if (any(n.get("package") != APP for n in parent)
            or not all(r and 0 < r[0] < r[2] < SIZE[0] and 32 <= r[1] < r[3] <= tabs["Settings"][1][1] - 8
                       for r in rects)
            or any(a[3] > b[1] for a, b in zip(rects, rects[1:]))):
        return None
    # Cleared semantics leave an unlabelled View for each title, independent of text wrapping.
    # Measure precisely to the first *title*, not the thumb or second label.
    title = rects[-5]
    gap = title[1] - row[3]
    if gap != (95 if sample else 21):
        return None
    if sample and (rects[1][1] != row[3] + 21 or rects[1][3] + 10 != title[1]):
        return None
    for node in ([parent[1]] if sample else []) + [parent[-5], parent[-3]]:
        if (node.get("class") != "android.view.View" or node.get("clickable") != "false"
                or node.get("text") or node.get("content-desc") or len(node)):
            return None
    for i, label in zip((-4, -2), SLIDERS):
        node = parent[i]
        left, top, right, bottom = rects[i]
        if (node.get("class") != "android.widget.SeekBar" or node.get("enabled") != str(enabled).lower()
                or [n.get("content-desc") for n in node if n.get("content-desc")] != [label]
                or bottom - top != 44 or right - left < 250 or left <= 14 or right + 14 >= SIZE[0]):
            return None
    return {"switch": row, "reset": rects[-1], "sliders": [rects[-4], rects[-2]],
            "title_height": title[3] - title[1], "gap": gap, "specimen": rects[1] if sample else None}


def prove(out, *, serial, adb, sh, layout, wait, box, resumed_package, appearance_frame,
          thumb_center, thumb_fraction):
    stage = "preflight"
    try:
        _preflight(serial, adb, sh)
        end = time.monotonic() + 240
        frames, observations = {}, {}

        def check(size, scale):
            if (not sh("wm", "size").strip().endswith(f"size: {size[0]}x{size[1]}".encode())
                    or not sh("wm", "density").strip().endswith(b"density: 160")
                    or float(sh("settings", "get", "system", "font_scale")) != scale):
                raise RuntimeError("Incorrect AVD configuration")

        def until(predicate):
            left = end - time.monotonic()
            if left <= 0:
                raise RuntimeError("Glass proof timed out")
            return wait(predicate, "No stable glass state", seconds=min(15, left))[1]

        def tap(rect):
            l, t, r, b = rect
            sh("input", "tap", str((l + r) // 2), str((t + b) // 2))

        def launch(scale, enabled):
            old = sh("pidof", APP).strip()
            sh("am", "force-stop", APP)
            layout(*SIZE, scale)
            check(SIZE, scale)
            result = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                        "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
            new = sh("pidof", APP).strip()
            if b"Status: ok" not in result or not old.isdigit() or not new.isdigit() or old == new:
                raise RuntimeError("Expected a fresh app process")
            home = until(lambda n: _tabs(n, "Listen", box, *SIZE) and resumed_package() == "earhaven")
            tap(_tabs(home, "Listen", box, *SIZE)["Settings"][1])
            for step in range(10):
                nodes = until(lambda n: _tabs(n, "Settings", box, *SIZE) and resumed_package() == "earhaven")
                if _panel(nodes, box, enabled, scale == 1):
                    return
                if step < 9:
                    # Short vertical gestures in the scrolling gutter, outside slider hitboxes.
                    sh("input", "swipe", "16", "600", "16", "456", "750")
            raise RuntimeError("Glass controls not fully reachable")

        def observe(name, scale, enabled, expected, *, restart=False):
            nonlocal stage
            stage = name
            if restart:
                launch(scale, enabled)
            check(SIZE, scale)
            previous = None

            def steady(nodes):
                nonlocal previous
                panel = _panel(nodes, box, enabled, scale == 1)
                last, previous = previous, panel
                return panel and panel == last and resumed_package() == "earhaven"

            until(steady)
            raw = adb("exec-out", "screencap", "-p")
            rgb = appearance_frame(raw, dimensions=SIZE)
            positions = [thumb_fraction(rgb, rect) for rect in previous["sliders"]]
            if any(abs(actual - target) >= .024 for actual, target in zip(positions, expected)):
                raise RuntimeError("Unexpected glass levels")
            frames[name] = raw
            observations[name] = dict(previous, scale=scale, enabled=enabled,
                                      target_percent=[round(t * 100) for t in expected],
                                      fractions=[round(n, 4) for n in positions],
                                      sha256=hashlib.sha256(raw).hexdigest())
            return previous, rgb

        def drag(state, index):
            panel, rgb = state
            bounds = panel["sliders"][index]
            l, t, r, b = bounds
            start = round(thumb_center(rgb, bounds))
            y = str((t + b) // 2)
            sh("input", "swipe", str(start), y, str(l - 14 if index == 0 else r + 14), y, "650")

        check((1280, 900), 1.)
        try:
            normal, _ = observe("normal", 1., True, (.60, .45), restart=True)
            large = observe("large", 2., True, (.60, .45), restart=True)
            if large[0]["title_height"] <= normal["title_height"]:
                raise RuntimeError("No observed type enlargement")
            drag(large, 0)
            drag(observe("frost", 2., True, (0., .45)), 1)
            tap(observe("highlight", 2., True, (0., 1.))[0]["switch"])
            observe("off", 2., False, (0., 1.))
            tap(observe("cold-off", 2., False, (0., 1.), restart=True)[0]["switch"])
            tap(observe("on", 2., True, (0., 1.))[0]["reset"])
            observe("reset", 2., True, (.60, .45))
        finally:
            sh("settings", "put", "system", "font_scale", "1.0")
            sh("wm", "size", "1280x900")
            check((1280, 900), 1.)

        stage = "evidence"
        data = json.dumps({"size": SIZE, "dpi": 160, "api": 35, "frames": observations}, indent=2) + "\n"
        if len(data) > 12288 or tuple(frames) != STAGES:
            raise RuntimeError("Unexpected glass evidence")
        dest = out / "glass-large"
        dest.mkdir()
        for name in STAGES:
            (dest / (name + ".png")).write_bytes(frames[name])
        (dest / "observations.json").write_text(data, encoding="ascii")
    except Exception:
        # Don't send a failed large-type probe through the generic XML/logcat/screenshot collector.
        raise SystemExit("Large glass proof failed at " + stage) from None
