"""Read-only app-volume observations on a fresh, offline, debug API 35 AVD.

All settings changes are real UI gestures. Read only this fixture APK's stored
app-volume integer, not a private media library. No preference injection,
media import, Play, volume key or system-volume mutation.
"""
import json
import re
import subprocess
from pathlib import Path
from xml.etree import ElementTree as ET

APP = "com.earhaven.rebuild"
SETTING = "App volume"
LOWER = "Decrease app volume by 1 percentage point"
HIGHER = "Increase app volume by 1 percentage point"
STREAM_READ = re.compile(rb"volume is\s+(\d+)\s+in range\s+\[\s*(\d+)\.\.(\d+)\s*\]", re.I)


def _parse_stream(raw):
    matches = STREAM_READ.findall(raw)
    if len(matches) != 1:
        raise RuntimeError("No unambiguous read-only STREAM_MUSIC index and range")
    index, low, high = map(int, matches[0])
    if not 0 <= low <= index <= high:
        raise RuntimeError("Incoherent STREAM_MUSIC range")
    return index, low, high


def _parse_app_percent(raw, *, allow_default=False):
    if not raw or len(raw) > 65_536:
        raise RuntimeError("Fixture preference XML is missing or oversized")
    root = ET.fromstring(raw)
    if root.tag != "map":
        raise RuntimeError("Unexpected fixture preference structure")
    matches = [node for node in root if node.get("name") == "app-volume"]
    if not matches and allow_default:
        return 100
    if len(matches) != 1 or matches[0].tag != "int":
        raise RuntimeError("App volume is not a single saved integer")
    value = matches[0].get("value", "")
    if not re.fullmatch(r"(?:100|[1-9]?[0-9])", value):
        raise RuntimeError("Persisted app volume is outside 0–100")
    return int(value)


def _volume_controls(nodes, box):
    parents = {child: parent for parent in nodes for child in parent}

    def visible(n):
        coords = box(n)
        return (coords is not None and 8 <= coords[0] < coords[2] <= 532
                and 65 <= coords[1] < coords[3] <= 1060)

    sliders = [
        n for n in nodes if n.get("package") == APP and n.get("enabled") == "true"
        and n.get("class") in ("android.widget.SeekBar", "android.widget.ProgressBar")
        and visible(n) and any(c.get("content-desc") == SETTING for c in n.iter("node"))
    ]
    if len(sliders) != 1 or box(sliders[0])[2] - box(sliders[0])[0] < 180:
        return None
    slider = sliders[0]

    def button(label):
        for child in nodes:
            if child.get("package") != APP or label not in (child.get("text"), child.get("content-desc")):
                continue
            node = child
            for _ in range(6):
                if node is None or node.get("package") != APP:
                    break
                if visible(node):
                    l, t, r, b = box(node)
                    state = node.get("enabled")
                    if (t >= box(slider)[1] and r - l >= 48 and b - t >= 48 and state in ("true", "false")
                            and (node.get("class") == "android.widget.Button"
                                 or node.get("clickable") == "true" or state == "false")):
                        return node
                node = parents.get(node)
        return None

    lower, higher = button(LOWER), button(HIGHER)
    if lower is None or higher is None:
        return None
    return slider, lower, higher


def app_volume_proof(out, *, adb, sh, layout, wait, click, capture, find, box, resumed_package,
                     appearance_frame, thumb_center, thumb_fraction):
    """The adaptive runner has already checked the AVD name, clean install and debug APK."""
    out = Path(out)
    if sh("getprop", "ro.build.version.sdk").strip() != b"35":
        raise RuntimeError("App volume proof requires isolated API 35")
    sh("svc", "wifi", "disable")
    sh("cmd", "connectivity", "airplane-mode", "enable")
    if sh("settings", "get", "global", "airplane_mode_on").strip() != b"1":
        raise RuntimeError("Failed to take the isolated AVD offline")
    layout(540, 1200, 1.0)
    density = dict(re.findall(rb"(?m)^(Physical|Override) density: ([0-9]+)[ \r]*$",
                              sh("wm", "density")))
    if density.get(b"Override", density.get(b"Physical")) != b"160":
        raise RuntimeError("App volume pointer geometry requires an effective density of 160 dpi")

    def system_music():
        try:
            return _parse_stream(sh("cmd", "media_session", "volume", "--stream", "3", "--get"))
        except (RuntimeError, subprocess.CalledProcessError):
            # AOSP also exposes the read-only invocation as the older media shell entry point.
            return _parse_stream(sh("media", "volume", "--stream", "3", "--get"))

    system_before = system_music()
    observations = []
    gestures = []

    def saved(*, allow_default=False):
        # Debuggable *fixture install only*. Reads one test preference value; never writes or saves the XML.
        try:
            raw = sh("run-as", APP, "cat", "shared_prefs/listening.xml")
        except subprocess.CalledProcessError as exc:
            if allow_default and b"No such file" in (exc.output or b""):
                return 100
            raise
        return _parse_app_percent(raw, allow_default=allow_default)

    def idle(nodes):
        return (resumed_package() == "earhaven"
                and not any(find(nodes, label) for label in (
                    "Play", "Pause", "Local video", "Player options", "Open player", "Restore queue",
                )))

    def launch():
        raw = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                 "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        if b"Status: ok" not in raw or b"Exception" in raw or b"Error:" in raw:
            raise RuntimeError("Clean app did not launch")
        wait(lambda n: idle(n) and find(n, "Open audio"), "Expected an empty launch without playback")

    def tab(label):
        click(label, last=True, area=lambda bounds: bounds[1] >= 900)

    def volume_nodes():
        def in_settings(n):
            return idle(n) and find(n, "Settings", area=lambda bounds: bounds[1] >= 900)
        _, nodes = wait(in_settings, "Settings is not the active app screen")
        for _ in range(9):
            if _volume_controls(nodes, box):
                return nodes
            sh("input", "swipe", "24", "860", "24", "455", "580")
            _, nodes = wait(in_settings, "Settings lost foreground during scroll")
        raise RuntimeError("Could not fully expose app-volume slider and both 1% buttons")

    def frame():
        return appearance_frame(adb("exec-out", "screencap", "-p"))

    def check(expected, label, *, screenshot=None, allow_default=False):
        def expected_ui(nodes):
            result = _volume_controls(nodes, box)
            return (idle(nodes) and result is not None
                    and (result[1].get("enabled") == "true") == (expected > 0)
                    and (result[2].get("enabled") == "true") == (expected < 100)
                    and saved(allow_default=allow_default) == expected)
        try:
            _, nodes = wait(expected_ui, f"{label}: expected saved app volume {expected}%")
        except RuntimeError as failure:
            # Report only this fixture's sanitized integer, not the preferences XML.
            try:
                observed = saved(allow_default=allow_default)
            except (RuntimeError, ET.ParseError, subprocess.CalledProcessError):
                observed = "unavailable"
            raise RuntimeError(f"{failure}; observed saved app volume {observed}%") from failure
        slider, _, _ = _volume_controls(nodes, box)
        fraction = thumb_fraction(frame(), box(slider))
        state_label = slider.get("state-description") or slider.get("stateDescription")
        if state_label and state_label != f"{expected}%":
            raise RuntimeError(f"{label}: slider accessibility state did not match {expected}%")
        if abs(fraction - expected / 100) > .024:
            raise RuntimeError(f"{label}: rendered slider disagreeing with saved percent ({fraction:.3f})")
        if system_music() != system_before:
            raise RuntimeError(f"{label}: system media stream volume changed")
        row = {"step": label, "app_percent": expected, "native_slider_fraction": round(fraction, 4)}
        if screenshot:
            capture(screenshot, expected_ui)
            row["png"] = screenshot + ".png"
        observations.append(row)

    def step(button_index, expected, label, *, screenshot=None, deliberately_disabled=False):
        n = _volume_controls(volume_nodes(), box)[button_index]
        if (n.get("enabled") == "true") == deliberately_disabled:
            raise RuntimeError("Fine-step action is not in the expected enabled state")
        left, top, right, bottom = box(n)
        previous = observations[-1] if observations else None
        sh("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
        check(expected, label, screenshot=screenshot, allow_default=(expected == 100 and deliberately_disabled))
        if previous and abs(previous["app_percent"] - expected) == 1:
            direction = expected - previous["app_percent"]
            shift = observations[-1]["native_slider_fraction"] - previous["native_slider_fraction"]
            if direction * shift < .003:
                raise RuntimeError(f"{label}: saved percentage changed but the rendered thumb did not follow")

    def log_gesture(kind, bounds, start, end, *, pointer_x_bounds=None):
        row = {"input": kind, "bounds": bounds, "start": start, "end": end}
        if pointer_x_bounds is not None:
            row["pointer_x_bounds"] = pointer_x_bounds
        gestures.append(row)
        (out / "app-volume-gestures.json").write_text(json.dumps(gestures, indent=2) + "\n")

    def swipe_to_slider_interior(fraction):
        slider = _volume_controls(volume_nodes(), box)[0]
        left, top, right, bottom = box(slider)
        bounds = (left, top, right, bottom)
        start = round(thumb_center(frame(), bounds))
        y = (top + bottom) // 2
        end = round(left + 12 + (right - left - 24) * fraction)
        log_gesture("swipe", bounds, (start, y), (end, y))
        sh("input", "swipe", str(start), str(y), str(end), str(y), "620")

    def tap_slider_edge(*, upper):
        slider, decrease, increase = _volume_controls(volume_nodes(), box)
        left, top, right, bottom = box(slider)
        # Material3 1.4.0 Slider.kt applies AccessibilityUtil.kt's
        # IncreaseHorizontalSemanticsBounds (10dp per side) before pointer input.
        # At 160dpi the fine-step row in the same Column confirms the real x bounds.
        pointer_left, pointer_right = box(decrease)[0], box(increase)[2]
        if pointer_left - left != 10 or right - pointer_right != 10:
            raise RuntimeError("App volume slider bounds do not match the padded Material3 geometry")
        # SliderState uses half the 4dp handle at each pointer edge for its range.
        x, y = (pointer_right - 2 if upper else pointer_left + 2), (top + bottom) // 2
        log_gesture("tap at upper handle centre" if upper else "tap at lower handle centre",
                    (left, top, right, bottom), (x, y), (x, y),
                    pointer_x_bounds=(pointer_left, pointer_right))
        sh("input", "tap", str(x), str(y))

    launch()
    tab("Settings")
    volume_nodes()
    check(100, "fresh default", screenshot="app-volume-01-upper", allow_default=True)
    step(2, 100, "tap disabled increase at 100", deliberately_disabled=True)
    step(1, 99, "decrease exactly one", screenshot="app-volume-02-99")
    step(2, 100, "increase exactly one")
    tap_slider_edge(upper=False)
    check(0, "in-bounds slider tap at lower rail", screenshot="app-volume-03-lower")
    step(1, 0, "tap disabled decrease at zero", deliberately_disabled=True)
    step(2, 1, "increase exactly one from zero", screenshot="app-volume-04-01")
    step(1, 0, "decrease exactly one to zero")
    tap_slider_edge(upper=True)
    check(100, "in-bounds slider tap at upper rail", screenshot="app-volume-08-slider-upper")
    step(2, 100, "tap disabled increase after slider reaches 100", deliberately_disabled=True)
    swipe_to_slider_interior(.42)
    wait(lambda n: idle(n) and 30 <= saved() <= 55, "Interior seed did not settle")
    seed = saved()
    step(2, seed + 1, "interior increase exactly one", screenshot="app-volume-05-interior")
    step(1, seed, "interior decrease exactly one")
    step(2, seed + 1, "restore interior test value")
    tab("Listen")
    wait(lambda n: idle(n) and find(n, "Open audio"), "Leaving Settings started a playback view")
    tab("Settings")
    volume_nodes()
    check(seed + 1, "Settings reopened", screenshot="app-volume-06-reopened")
    sh("am", "force-stop", APP)
    launch()
    tab("Settings")
    volume_nodes()
    check(seed + 1, "cold reopen persisted", screenshot="app-volume-07-cold")
    if b"BackgroundPlaybackService" in sh("dumpsys", "activity", "services", APP):
        raise RuntimeError("App volume proof unexpectedly activated background playback")
    if system_music() != system_before:
        raise RuntimeError("System media stream changed by the end of the run")
    (out / "app-volume-observations.json").write_text(json.dumps({
        "api": 35, "configured_audio_fixture": False, "system_volume_changes_requested": False,
        "system_music_index_min_max": system_before, "system_music_unchanged": True,
        "scope": "Settings instance of shared app-volume controls, not live playback HUD or acoustics",
        "observations": observations,
    }, indent=2) + "\n")
    (out / "APP-VOLUME-PASS.txt").write_text(
        f"Actual API 35 debug app: UI −1/+1 controls, 0/100 clamp and cold re-open at {seed + 1}%. "
        "Exact single fixture preference integer read-only; original PNGs and drawn slider agree. "
        "System STREAM_MUSIC index/range stayed invariant. No media fixture, file picker, Play, "
        "system volume setter, audio-route or applied-gain proof.\n"
    )
