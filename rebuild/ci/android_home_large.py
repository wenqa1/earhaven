"""Opt-in proof on the already verified offline, content-backed API 35 editorial AVD."""
import hashlib
import json

from android_home_glass_smoke import _clickable, _tabs

SIZE = (540, 1200)  # At 240 dpi: 360 × 800 dp. The original evidence uses 160 dpi.
MIN_TOUCH = 72  # 48 dp
IMPORTS = ("Open audio", "Open MP4 video")


def _luma(pixel):
    def linear(c):
        c /= 255
        return c / 12.92 if c <= .04045 else ((c + .055) / 1.055) ** 2.4
    return sum(k * linear(c) for c, k in zip(pixel, (.2126, .7152, .0722)))


def _contrast(rgb, rect, role):
    """Interior glyph/control samples, not OCR, truncation or WCAG certification."""
    x, y, r, b = rect
    w, h = r - x, b - y
    # Exclude rounded outlines; use the text half of Play and the two import pills.
    left, right, inset = {"title": (0, 1, 0), "favorite": (.25, .75, .25)}.get(role, (.45, .80, .16))
    points = sorted(_luma(rgb(i, j)) for j in range(y + int(inset * h), b - int(inset * h))
                    for i in range(x + int(left * w), x + int(right * w)))
    tail = max(24, len(points) // 100)
    if len(points) < 4 * tail:
        raise RuntimeError("Insufficient interior pixels: " + role)
    fill = points[len(points) // 2]
    ink = points[tail - 1] if role == "play" else points[-tail]
    light, dark = (fill, ink) if role == "play" else (ink, fill)
    ratio = (light + .05) / (dark + .05)
    if ratio < (3 if role == "favorite" else 4.5):
        raise RuntimeError("Low sampled contrast: " + role)
    return round(ratio, 3)


def _bounds(nodes, title, *, box, find, imports=False, favorite=False):
    tabs = _tabs(nodes, "Listen", box, *SIZE)
    if not tabs:
        return None
    bottom = min(bounds[1] for _, bounds in tabs.values()) - 12
    if any(min(r - l, b - t) < MIN_TOUCH for _, (l, t, r, b) in tabs.values()):
        return None

    def target(label):
        value = _clickable(nodes, label, box, *SIZE)
        if not value or len(find(nodes, label)) != 1:
            return None
        l, t, r, b = value[1]
        if 36 <= t < b <= bottom and min(r - l, b - t) >= MIN_TOUCH:
            return value[1]
        return None

    if imports:
        audio, video = map(target, IMPORTS)
        if audio and video and audio[3] <= video[1]:
            return {"audio": audio, "video": video}
        return None

    titles = find(nodes, title)
    play = target("Play")
    add, remove = f"Add {title} to Favorites", f"Remove {title} from Favorites"
    heart = target(remove if favorite else add)
    if len(titles) != 1 or not play or not heart or find(nodes, add if favorite else remove):
        return None
    l, t, r, b = titles[0]
    # A full line above and the action row below bracket the title, even after
    # scrolling. The complete semantics label alone cannot rule out ellipsis.
    if not (0 <= l < r <= SIZE[0] and 36 <= t < b <= min(play[1], heart[1])
            and any(36 <= credit[1] < credit[3] <= t for credit in find(nodes, "Local audio"))
            and play[2] <= heart[0] and max(play[1], heart[1]) < min(play[3], heart[3])):
        return None
    return {"title": titles[0], "play": play, "favorite": heart}


def prove_large_home(out, title, *, sh, layout, wait, click, capture, find, box, idle, stage, appearance_frame):
    if (sh("getprop", "ro.build.version.sdk").strip() != b"35"
            or sh("settings", "get", "global", "airplane_mode_on").strip() != b"1"):
        raise RuntimeError("Expected an offline API 35 AVD")
    dest = out / "large-home"
    dest.mkdir()
    evidence = {}

    def configuration(dpi, scale):
        if (not sh("wm", "size").strip().endswith(b"size: 540x1200")
                or not sh("wm", "density").strip().endswith(f"density: {dpi}".encode())
                or float(sh("settings", "get", "system", "font_scale").strip()) != scale):
            raise RuntimeError("AVD did not retain the expected viewport and font settings")

    def page(nodes):
        return idle(nodes) and _tabs(nodes, "Listen", box, *SIZE) and not find(nodes, "See results")

    def targets(nodes, **kwargs):
        return page(nodes) and _bounds(nodes, title, box=box, find=find, **kwargs)

    def scroll(top=False):
        sh("input", "swipe", "38", "410" if top else "740", "38", "740" if top else "410", "600")

    def shot(name, **kwargs):
        stage("large-home-" + name)
        for i in range(6):
            _, nodes = wait(page, "Lost the idle Listen page at 2×")
            if targets(nodes, **kwargs):
                break
            if i == 5:
                raise RuntimeError("Could not expose the 2× Home targets: " + name)
            scroll()
        nodes = capture("large-home/" + name, lambda n: targets(n, **kwargs))
        bounds = targets(nodes, **kwargs)
        if not bounds:
            raise RuntimeError("Lost the requested 2× Home frame")
        wait(lambda n: targets(n, **kwargs) == bounds, "Home controls moved during capture")
        configuration(240, 2.0)
        raw = (dest / (name + ".png")).read_bytes()
        rgb = appearance_frame(raw, dimensions=SIZE)
        evidence[name] = {
            "sha256": hashlib.sha256(raw).hexdigest(), "bounds_px": bounds,
            "contrast_samples": {key: _contrast(rgb, rect, key) for key, rect in bounds.items()},
        }
        return bounds

    stage("large-home-configure")
    configuration(160, 1.0)
    try:
        sh("wm", "density", "240")
        sh("settings", "put", "system", "font_scale", "2.0")
        configuration(240, 2.0)
        hero = shot("hero")
        stage("large-home-toggle-favorite")
        click(f"Add {title} to Favorites")
        wait(lambda n: targets(n, favorite=True) == hero, "Favorite did not switch to Remove")
        click(f"Remove {title} from Favorites")
        wait(lambda n: targets(n) == hero, "Favorite did not switch back to Add")
        shot("imports", imports=True)
        stage("large-home-return")
        for _ in range(6):
            _, nodes = wait(page, "Lost Listen on the way back to the top")
            if _clickable(nodes, "Choose folder", box, *SIZE):
                break
            scroll(top=True)
    finally:
        layout(*SIZE, 1.0)
    configuration(160, 1.0)
    (dest / "observations.json").write_text(json.dumps({
        "device": "API 35, 540x1200 px, 240 dpi, 360x800 dp, system font_scale 2.0",
        "scope": "Full semantic title, 48dp enabled targets, favorite added and removed, sampled contrast. "
                 "Play and import not tapped at 2x. Review original pixels for clipping. Not TalkBack or a device.",
        "frames": evidence,
    }, indent=2) + "\n", encoding="utf-8")
    (dest / "screenshots.sha256").write_text("".join(
        f"{record['sha256']}  {name}.png\n" for name, record in evidence.items()), encoding="ascii")
