"""Home glass proof for a fresh, already isolated API 35 adaptive AVD."""
import json
from pathlib import Path

APP = "com.earhaven.rebuild"
TABS = ("Listen", "Library", "Settings")
ACTIONS = ("Open audio", "Open MP4 video")
GLASS = "Frosted panels"


def _clickable(nodes, label, box, width, height, *, tab=False):
    parents = {child: parent for parent in nodes for child in parent}
    for leaf in nodes:
        if leaf.get("package") != APP or label not in (leaf.get("text"), leaf.get("content-desc")):
            continue
        node = leaf
        for _ in range(8):
            if node is None or node.get("package") != APP:
                break
            bounds = box(node)
            # The active Compose tab is selected and focusable, not a redundant click target.
            active_tab = tab and node.get("selected") == "true" and node.get("focusable") == "true"
            if bounds and (node.get("clickable") == "true" or active_tab) and node.get("enabled") == "true":
                l, t, r, b = bounds
                area_ok = 0 <= l < r <= width and 0 <= t < b <= height
                touch_ok = r - l >= 48 and b - t >= 48
                zone_ok = not tab or t >= height * .72
                if area_ok and touch_ok and zone_ok:
                    return node, bounds
                break
            node = parents.get(node)
    return None


def _tabs(nodes, active, box, width, height):
    all_tabs = {label: _clickable(nodes, label, box, width, height, tab=True) for label in TABS}
    if not all(all_tabs.values()):
        return None
    # A Compose Role.Tab exposes isSelected; do not accept a tinted image as selection evidence.
    selected = [
        label for label, (node, _) in all_tabs.items()
        if node.get("selected") == "true"
        or (node.get("checkable") == "true" and node.get("checked") == "true")
    ]
    return all_tabs if selected == [active] else None


def _roi(rgb, bounds):
    left, top, right, bottom = bounds
    return [
        rgb(left + int((right - left) * x), top + int((bottom - top) * y))
        for x in (.16, .22, .28, .72, .78, .84)
        for y in (.18, .24, .76, .82)  # Clear of centered text and icons.
    ]


def home_glass_proof(out, *, sh, layout, wait, click, capture, find, box, tag_checked,
                     resumed_package, appearance_frame):
    """Do not tap a media action, open any picker, create fixtures, or start playback."""
    out = Path(out)
    if sh("getprop", "ro.build.version.sdk").strip() != b"35":
        raise RuntimeError("Home glass proof requires isolated API 35")
    # These adb changes are only permitted after the caller has verified a clean eh-adaptive AVD.
    sh("svc", "wifi", "disable")
    sh("cmd", "connectivity", "airplane-mode", "enable")
    if sh("settings", "get", "global", "airplane_mode_on").strip() != b"1":
        raise RuntimeError("Home glass proof could not put the isolated AVD offline")
    width, height = 540, 1200
    layout(width, height, 1.0)
    app = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
             "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
    (out / "launch.txt").write_bytes(app[-4096:])
    if b"Status: ok" not in app or b"Error:" in app or b"Exception" in app:
        raise RuntimeError("Clean home did not launch")

    def idle(nodes):
        return not any(find(nodes, label) for label in (
            "Play", "Pause", "Local video", "Player options", "Open player", "Restore queue",
        ))

    def switch_and_sliders(nodes, enabled):
        if not _tabs(nodes, "Settings", box, width, height):
            return False
        if tag_checked(nodes, GLASS) is not enabled or tag_checked(nodes, "Mist") is not True:
            return False
        if tag_checked(nodes, "Pine Mist") is not True or not idle(nodes):
            return False
        for label in ("Frost strength", "Edge highlight"):
            slider = next((node for node in nodes if node.get("package") == APP and box(node)
                           and node.get("class") in ("android.widget.SeekBar", "android.widget.ProgressBar")
                           and any(c.get("content-desc") == label for c in node.iter("node"))), None)
            if slider is None or (slider.get("enabled") == "true") != enabled:
                return False
        return True

    def home(nodes, labels=ACTIONS):
        return (_tabs(nodes, "Listen", box, width, height) is not None and idle(nodes)
                and all(_clickable(nodes, label, box, width, height) for label in labels))

    def tab(label):
        click(label, last=True, area=lambda bounds: bounds[1] >= height * .72)

    def geometry(nodes):
        return {
            **{label: _clickable(nodes, label, box, width, height)[1] for label in ACTIONS},
            "Listen selected": _tabs(nodes, "Listen", box, width, height)["Listen"][1],
        }

    wait(home, "Clean Listen screen did not expose both local media actions")
    tab("Settings")
    capture("home-glass-00-settings-on", lambda n: switch_and_sliders(n, True))
    tab("Listen")
    on = geometry(capture("home-glass-01-on", home))
    tab("Settings")
    click(GLASS)
    capture("home-glass-02-settings-off", lambda n: switch_and_sliders(n, False))
    tab("Listen")
    off = geometry(capture("home-glass-03-off", home))
    if on != off:
        raise RuntimeError("Glass toggle unexpectedly moved an actionable control")
    on_rgb = appearance_frame((out / "home-glass-01-on.png").read_bytes())
    off_rgb = appearance_frame((out / "home-glass-03-off.png").read_bytes())
    deltas = {}
    for label, bounds in on.items():
        a, b = _roi(on_rgb, bounds), _roi(off_rgb, bounds)
        delta = sum(abs(x - y) for rgb1, rgb2 in zip(a, b) for x, y in zip(rgb1, rgb2)) / (3 * len(a))
        if delta < .70:
            raise RuntimeError(f"No meaningful native on/off surface change for {label}: {delta:.2f}")
        deltas[label] = round(delta, 3)

    # Restore the fresh visual defaults before the large-font sample, via normal Settings.
    tab("Settings")
    click(GLASS)
    wait(lambda n: switch_and_sliders(n, True), "Could not restore the original glass setting")
    tab("Listen")
    wait(home, "Listen did not return before the large-text check")
    width, height = 420, 1100
    layout(width, height, 2.0)
    if float(sh("settings", "get", "system", "font_scale").strip()) != 2.0:
        raise RuntimeError("The isolated emulator did not set font scale to 2")
    wait(lambda n: _tabs(n, "Listen", box, width, height) and idle(n),
         "Large-font bottom navigation did not expose selected Listen")
    tab("Library")
    capture("home-glass-04-library-2x",
            lambda n: _tabs(n, "Library", box, width, height) and idle(n) and find(n, "Add audio"))
    tab("Listen")

    def expose(label):
        # If the viewport cannot show both buttons at 2×, scroll the outer gutter deliberately.
        _, nodes = wait(lambda n: _tabs(n, "Listen", box, width, height) and idle(n),
                        "Listen state was not restored at 2×")
        for _ in range(4):
            if home(nodes, (label,)):
                break
            sh("input", "swipe", "34", "800", "34", "335", "550")
            _, nodes = wait(lambda n: _tabs(n, "Listen", box, width, height) and idle(n),
                            "Scrolling left the home screen")
        wait(lambda n: home(n, (label,)), "Not reachable at 2×: " + label)

    for idx, label in enumerate(ACTIONS):
        expose(label)
        capture(("home-glass-05-audio-2x", "home-glass-06-video-2x")[idx], lambda n: home(n, (label,)))
    if resumed_package() != "earhaven" or b"BackgroundPlaybackService" in sh("dumpsys", "activity", "services", APP):
        raise RuntimeError("Home proof left the app or activated its playback service")
    (out / "home-glass-observations.json").write_text(json.dumps({
        "api": 35, "airplane_mode": True, "media_actions_tapped": False,
        "native_geometry_160dpi": on, "mean_rgb_delta_in_action_interiors": deltas,
        "font_scale": 2.0, "large_text_viewport": [width, height],
        "selected_tabs_observed": ["Settings", "Listen", "Library"],
    }, indent=2) + "\n")
    (out / "HOME-GLASS-PASS.txt").write_text(
        "Fresh offline API 35 app: enabled Open audio/Open MP4 video and selected tabs verified through "
        "native accessibility hierarchy; original on/off PNGs, stable action bounds and region colour change. "
        "2× font scale: both actions reachable, Library/Listen navigation verified. "
        "No media fixture, picker or playback; not a TalkBack speech, GPU refraction or physical-device claim.\n"
    )
