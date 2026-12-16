"""Large-type immersive player on the clean, offline editorial AVD; no app hooks."""
import hashlib
import json

from android_home_glass_smoke import APP, _clickable
from android_home_large import MIN_TOUCH, SIZE, _contrast
from android_player_layout_smoke import audio_clock

EXIT, MENU, SEEK = "Minimize to library", "Player options", "Playback position"
STATUS = ("Paused", "Ready to play")


def _window(nodes, title, paused, status, normal_height, *, find, box, favorite=False):
    """A header and/or a transport viewport; neither needs the whole page on screen."""
    def single(label):
        hits = find(nodes, label)
        return hits[0] if len(hits) == 1 else None

    def target(label):
        item = _clickable(nodes, label, box, *SIZE)
        if single(label) and item:
            l, t, r, b = item[1]
            if t >= 36 and b <= SIZE[1] - 36 and min(r - l, b - t) >= MIN_TOUCH:
                return item[1]
        return None

    if any(find(nodes, t) for t in ("Listen", "Library", "Settings", "Pause", "Now playing")):
        return None
    bar, exit_box, menu = single(status), target(EXIT), target(MENU)
    if (not bar or not exit_box or not menu or normal_height <= 0 or bar[3] - bar[1] < 2 * normal_height
            or not exit_box[2] <= bar[0] < bar[2] <= menu[0] or bar[1] < 36):
        return None  # Don't accept a stale 1x layout while the Activity is being recreated.
    top = max(bar[3], exit_box[3], menu[3])
    heading, seek = single(title), single(SEEK)
    if not heading or not (0 <= heading[0] < heading[2] <= SIZE[0] and top <= heading[1] < heading[3] <= SIZE[1]):
        return None
    if find(nodes, SEEK) and (not seek or heading[3] > seek[1]):
        return None
    elapsed = audio_clock(nodes)
    if paused < 0 or (elapsed >= 0 and elapsed != paused):
        return None
    frame = {"title": heading, "status": bar, "minimize": exit_box, "options": menu}
    add, remove = f"Add {title} to Favorites", f"Remove {title} from Favorites"
    heart = target(remove if favorite else add)
    sources = [box(n) for n in nodes if n.get("package") == APP
               and " ".join(n.get("text", "").split()) == "Local audio · WAV" and box(n)]
    if heart and len(sources) == 1 and not find(nodes, add if favorite else remove):
        source = sources[0]
        if (0 <= source[0] < source[2] <= heart[0] and top <= min(source[1], heart[1])
                and max(source[1], heart[1]) < min(source[3], heart[3])
                and max(source[3], heart[3]) <= heading[1]):
            frame.update(source=source, favorite=heart)
    play = target("Play")
    if (seek and play and elapsed == paused and seek[3] <= play[1]
            and seek[0] >= 0 and seek[2] <= SIZE[0] and seek[3] - seek[1] >= 66):
        frame.update(seek=seek, play=play)
    return frame


def _steady(first, second, bounds):
    # Exclude the OS clock, edges and navigation area from comparison only.
    # Both inputs are full native captures; the original one is kept untouched.
    for l, t, r, b in bounds:
        for y in range(t + 2, b - 2, 4):
            for x in range(l + 2, r - 2, 4):
                if any(abs(a - z) > 3 for a, z in zip(first(x, y), second(x, y))):
                    raise RuntimeError("Player changed during capture")


def _lamplight(rgb, frame):
    # This 540×1200, 2× WAV fixture has no embedded cover. Sample the cabin and
    # its reflection separately; neither the header nor amber controls may count.
    def warm(left, top, right, bottom):
        pixels = (rgb(x, y) for y in range(top, bottom) for x in range(left, right))
        return sum(r >= 78 and r - g >= 20 and g - b >= 10 for r, g, b in pixels)

    return (max(frame[key][3] for key in ("status", "minimize", "options")) <= 155
            and min(frame[key][1] for key in ("source", "favorite")) >= 242
            and warm(375, 155, 425, 197) >= 32 and warm(383, 200, 416, 242) >= 64)


def prove_large_player(out, title, paused, baseline, *, adb, sh, layout, wait, click, capture,
                       find, box, stage, resumed_package, appearance_frame):
    if (sh("getprop", "ro.build.version.sdk").strip() != b"35"
            or sh("settings", "get", "global", "airplane_mode_on").strip() != b"1"
            or not any(sh("getprop", k).strip() == b"1" for k in ("ro.boot.qemu", "ro.kernel.qemu"))):
        raise RuntimeError("Requires the offline editorial API 35 emulator")
    headers = [(s, b) for s in STATUS for b in find(baseline, s)]
    if len(headers) != 1 or audio_clock(baseline) != paused or paused < 0:
        raise RuntimeError("Missing unique paused player baseline")
    status, rect = headers[0]
    normal_height = rect[3] - rect[1]
    dest = out / "large-player"
    dest.mkdir()
    frames = {}

    def config(dpi, scale):
        if (not sh("wm", "size").strip().endswith(b"size: 540x1200")
                or not sh("wm", "density").strip().endswith(f"density: {dpi}".encode())
                or float(sh("settings", "get", "system", "font_scale").strip()) != scale):
            raise RuntimeError("Wrong player viewport or font scale")

    def viewport(nodes, favorite=False):
        if resumed_package() == "earhaven":
            return _window(nodes, title, paused, status, normal_height, find=find, box=box, favorite=favorite)
        return None

    def read(required, favorite=False):
        previous = None

        def settled(nodes):
            nonlocal previous
            current = viewport(nodes, favorite)
            stable = required in (current or {}) and current == previous
            previous = current
            return stable

        wait(settled, "Missing stable large player " + required)
        return previous

    def shot(name, frame):
        stage("large-player-" + name)
        config(240, 2.0)
        capture("large-player/" + name, lambda n: viewport(n) == frame)
        raw = (dest / (name + ".png")).read_bytes()
        rgb = appearance_frame(raw, dimensions=SIZE)
        wait(lambda n: viewport(n) == frame, "Geometry changed after large player capture")
        other = appearance_frame(adb("exec-out", "screencap", "-p"), dimensions=SIZE)
        _steady(rgb, other, frame.values())
        if name == "heading" and not all(_lamplight(image, frame) for image in (rgb, other)):
            raise RuntimeError("The large player obscured the dusk light or reflection")
        config(240, 2.0)
        roles = ("title", "favorite", "play") if name == "heading" else ("play",)
        frames[name] = {"sha256": hashlib.sha256(raw).hexdigest(), "bounds_px": frame,
                        "contrast_samples": {k: _contrast(rgb, frame[k], k) for k in roles if k in frame}}

    stage("large-player-configure")
    config(160, 1.0)
    try:
        sh("wm", "density", "240")
        sh("settings", "put", "system", "font_scale", "2.0")
        first = read("favorite")
        shot("heading", first)
        stage("large-player-favorite-roundtrip")
        for label, selected in ((f"Add {title} to Favorites", True), (f"Remove {title} from Favorites", False)):
            click(label)
            if read("favorite", selected) != first:
                raise RuntimeError("Changing favorite moved the title or controls")

        # Start inside the passive title, never on the scrubber or a button.
        # Keep the title as an overlapping witness between the two views.
        stage("large-player-find-transport")
        current = first
        for _ in range(6):
            if "play" in current:
                break
            l, t, r, b = current["title"]
            x = str((l + r) // 2)
            start = min(b - 12, SIZE[1] - 90)
            end = max(start - 180, max(current[k][3] for k in ("minimize", "options", "status")) + 24)
            if start - end < 40 or start <= t:
                raise RuntimeError("No safe title drag region")
            wait(lambda n: viewport(n) == current, "Player moved before an intended scroll")
            sh("input", "swipe", x, str(start), x, str(end), "720")
            current = read("title")
        if "play" not in current:
            raise RuntimeError("Could not reach the large player transport")
        if "play" not in first:
            shot("transport", current)
    finally:
        layout(*SIZE, 1.0)
    config(160, 1.0)
    (dest / "observations.json").write_text(json.dumps({
        "device": "API 35, 540x1200 px, 240 dpi, 360x800 dp, system font_scale 2.0",
        "apk_sha256": (out / "apk-sha256.txt").read_text().strip(),
        "paused_seconds": paused, "status_height_at_1x_px": normal_height, "frames": frames,
        "scope": "Native paused WAV, favorite added/removed, 48dp controls and contrast samples. "
                 "Review original pixels for clipping. Not TalkBack, physical hardware or audible output.",
    }, indent=2) + "\n", encoding="utf-8")
    (dest / "screenshots.sha256").write_text("".join(
        f"{data['sha256']}  {name}.png\n" for name, data in frames.items()), encoding="ascii")
