"""API 35 native evidence for the mini-player's two independent buttons."""
import hashlib
import json
import time

from android_home_glass_smoke import APP, _tabs
from android_home_large import MIN_TOUCH, SIZE, _contrast
from android_player_large import _steady
from android_player_layout_smoke import audio_clock


def mini_targets(nodes, title, playing, *, box, find):
    tabs = _tabs(nodes, "Library", box, *SIZE)
    if not tabs or any(find(nodes, s) for s in ("Minimize to library", "Player options", "Open player")):
        return None
    tab_top = min(b[1] for _, b in tabs.values())
    if not all(min(r - l, b - t) >= MIN_TOUCH for _, (l, t, r, b) in tabs.values()):
        return None
    parents = {child: node for node in nodes for child in node}

    def owners(label):
        hits = {}
        for node in nodes:
            if node.get("package") != APP or node.get("content-desc") != label:
                continue
            while node is not None and node.get("package") == APP:
                if node.get("clickable") == "true" and node.get("enabled") == "true":
                    b = box(node)
                    if b and 0 <= b[0] < b[2] <= SIZE[0] and tab_top - 205 <= b[1] < b[3] <= tab_top:
                        hits[node] = b
                    break
                node = parents.get(node)
        return hits

    entries = owners(title)
    if len(entries) != 1:  # Full accessible song title; a visually ellipsized line is allowed.
        return None
    opener, lead = next(iter(entries.items()))

    def same_row(b):
        return abs((b[1] + b[3]) - (lead[1] + lead[3])) <= 6

    toggles = {n: b for n, b in owners("Pause" if playing else "Play").items() if same_row(b)}
    if len(toggles) != 1 or any(map(same_row, owners("Play" if playing else "Pause").values())):
        return None
    toggle, control = next(iter(toggles.items()))
    if (lead[2] > control[0] or toggle in set(opener.iter()) or opener in set(toggle.iter())
            or any(min(r - l, b - t) < MIN_TOUCH for l, t, r, b in (lead, control))):
        return None
    return {"shortcut": lead, "transport": control, "tabs_top_px": tab_top}


def prove(out, title, next_title, held, *, adb, sh, layout, wait, click, capture, find, box, stage,
          parked, resumed_package, appearance_frame):
    if (sh("getprop", "ro.build.version.sdk").strip() != b"35"
            or sh("settings", "get", "global", "airplane_mode_on").strip() != b"1"
            or not any(sh("getprop", k).strip() == b"1" for k in ("ro.boot.qemu", "ro.kernel.qemu"))):
        raise RuntimeError("Expected an offline API 35 AVD")
    if held < 0:
        raise RuntimeError("A real paused playback baseline is required")
    dest = out / "mini-player"
    dest.mkdir()

    def frame(nodes, playing=False):
        if resumed_package() == "earhaven":
            return mini_targets(nodes, title, playing, box=box, find=find)

    def stable(playing=False, same=None):
        previous = None

        def ready(nodes):
            nonlocal previous
            current = frame(nodes, playing)
            settled = current is not None and current == previous and (same is None or same == current)
            previous = current
            return settled

        wait(ready, "Mini-player controls did not settle in Library")
        return previous

    def config(dpi, scale):
        if (not sh("wm", "size").strip().endswith(b"size: 540x1200")
                or not sh("wm", "density").strip().endswith(f"density: {dpi}".encode())
                or float(sh("settings", "get", "system", "font_scale").strip()) != scale):
            raise RuntimeError("Wrong mini-player AVD viewport")

    def real_tap(rect):
        l, t, r, b = rect
        sh("input", "tap", str((l + r) // 2), str((t + b) // 2))

    stage("mini-player-configure")
    config(160, 1.0)
    try:
        sh("wm", "density", "240")
        sh("settings", "put", "system", "font_scale", "2.0")
        bounds = stable()
        config(240, 2.0)
        stage("mini-player-capture")
        capture("mini-player/paused", lambda n: frame(n) == bounds)
        raw = (dest / "paused.png").read_bytes()
        rgb = appearance_frame(raw, dimensions=SIZE)
        stable(same=bounds)
        second = appearance_frame(adb("exec-out", "screencap", "-p"), dimensions=SIZE)
        _steady(rgb, second, (bounds["shortcut"], bounds["transport"]))
        ratios = {"title_patch": _contrast(rgb, bounds["shortcut"], "title"),
                  "transport_patch": _contrast(rgb, bounds["transport"], "favorite")}

        stage("mini-player-open-without-playing")
        real_tap(bounds["shortcut"])
        wait(lambda n: parked(n) and audio_clock(n) == held, "Opening changed paused media state")
        click("Minimize to library")
        stable(same=bounds)

        stage("mini-player-toggle-without-opening")
        start = time.monotonic()
        real_tap(bounds["transport"])
        stable(playing=True, same=bounds)
        real_tap(bounds["transport"])
        stop = time.monotonic()
        stable(same=bounds)
        config(240, 2.0)
        real_tap(bounds["shortcut"])
        _, nodes = wait(parked, "Mini-player did not reopen the same paused track")
        recovered = audio_clock(nodes)
        if not held < recovered <= held + stop - start + 2:
            raise RuntimeError("Play/pause restarted, jumped or did not advance the track")
    finally:
        layout(*SIZE, 1.0)
    config(160, 1.0)
    wait(lambda n: parked(n) and audio_clock(n) == recovered and find(n, "Up next: " + next_title),
         "Current track, next track or paused clock changed")
    click("Minimize to library")
    wait(lambda n: _tabs(n, "Library", box, *SIZE) and not find(n, "Minimize to library") and not find(n, "Pause"),
         "Fullscreen did not return to the Library")

    digest = hashlib.sha256(raw).hexdigest()
    (dest / "observations.json").write_text(json.dumps({
        "platform": "API 35, 540x1200 px, 240 dpi, 360x800 dp, font_scale=2.0",
        "apk_sha256": (out / "apk-sha256.txt").read_text().strip(),
        "bounds_px": bounds, "contrast_samples": ratios, "png_sha256": digest,
        "paused_seconds_before": held, "paused_seconds_after_toggle": recovered,
        "scope": "Full accessibility title, disjoint native tap regions and sampled contrast. Opening does not "
                 "play; playing or pausing does not open. Same next track. Not TalkBack, hardware or audible output.",
    }, indent=2) + "\n", encoding="utf-8")
    (dest / "screenshots.sha256").write_text(f"{digest}  paused.png\n", encoding="ascii")
