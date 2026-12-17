"""Opt-in API 35 editorial smoke companion; normal Moonlit Cove, no app data export."""
import hashlib
import json
import re
import sys
from collections import Counter
from pathlib import Path

from android_player_layout_smoke import audio_clock

SIZE = (540, 1200)
DEVICE = {"api": 35, "size_px": list(SIZE), "density_dpi": 160, "font_scale": 1.0}
COLORS = {
    # Night mode, sheet, title, current label / sleeve, sleeve note.
    "light": ("no", (0xF1, 0xF7, 0xF7), (0x10, 0x2D, 0x37), (0x17, 0x65, 0x70), (0xFF, 0xFF, 0xFF)),
    "dark": ("yes", (0x0C, 0x20, 0x2A), (0xEB, 0xF7, 0xF7), (0x80, 0xD5, 0xD4), (0x08, 0x2B, 0x32)),
}
LABEL = "Current track"
ARTIFACTS = {"light.png", "dark.png", "observations.json", "screenshots.sha256"}


def measure(rgb, label, title, mode):
    """Local samples from native UI bounds, not a screenshot OCR or overall accessibility check."""
    x, y, r, b = label
    tx, ty, tr, tb = title
    _, bg, fg, accent, on_accent = COLORS[mode]
    if not (84 <= x == tx < r <= SIZE[0] - 67 and tx < tr <= SIZE[0] - 28
            and 40 < y < b <= ty < tb < SIZE[1] - 24
            and 2 <= ty - b <= 16 and r - x >= 45 and 12 <= b - y <= 28):
        raise RuntimeError("Current-label and track-title bounds do not isolate the same queue card")

    def near(p, expected):
        return max(abs(i - j) for i, j in zip(p, expected)) <= 6

    def pixels(rect):
        l, t, r, b = rect
        return [(i, j, rgb(i, j)) for j in range(t, b) for i in range(l, r)]

    card = pixels((r + 12, y + 4, r + 36, b - 4))  # Same card row, but outside the glyphs.
    if sum(near(p, bg) for _, _, p in card) < .99 * len(card):
        raise RuntimeError(f"Queue card is not settled normal Moonlit Cove {mode}")
    title_bg = pixels((tx - 8, ty, tx - 3, tb))  # Quiet gutter, not the sleeve or its rim.
    title_ink = [p for _, _, p in pixels(title) if near(p, fg)]
    if sum(near(p, bg) for _, _, p in title_bg) < .99 * len(title_bg) or len(title_ink) < 20:
        raise RuntimeError("Track-title reference ink is absent")
    glyphs = [(i, j, p) for i, j, p in pixels(label) if near(p, accent)]
    if (len(glyphs) < 12 or (max(i for i, _, _ in glyphs) - min(i for i, _, _ in glyphs)) * 2 < r - x
            or max(j for _, j, _ in glyphs) - min(j for _, j, _ in glyphs) < 4):
        raise RuntimeError("Current-track label does not have visible glyphs across its bounds")
    # At 160 dpi the noninteractive 48 dp sleeve is centred next to the
    # label/title pair with a 12 dp gap. Exclude its rounded outer corners.
    cx, cy = x - 36, (y + tb) // 2
    sleeve = pixels((cx - 20, cy - 20, cx + 20, cy + 20))
    note = [p for _, _, p in pixels((cx - 10, cy - 10, cx + 10, cy + 10)) if near(p, on_accent)]
    if sum(near(p, accent) for _, _, p in sleeve) < .55 * len(sleeve) or len(note) < 12:
        raise RuntimeError("Current-track sleeve or note is missing")

    def common(values):
        return Counter(values).most_common(1)[0][0]

    card_rgb = common(p for _, _, p in card)
    glyph_rgb = common(p for _, _, p in glyphs)

    def luminance(rgb):
        def linear(v):
            s = v / 255
            return s / 12.92 if s <= .04045 else ((s + .055) / 1.055) ** 2.4
        return sum(w * linear(v) for w, v in zip((.2126, .7152, .0722), rgb))

    def ratio(paper, ink):
        a, z = sorted(map(luminance, (paper, ink)))
        contrast = (z + .05) / (a + .05)
        if contrast < 4.5:
            raise RuntimeError("Measured queue foreground/background contrast is below 4.5:1")
        return round(contrast, 2)

    return {"card_rgb": list(card_rgb), "glyph_rgb": list(glyph_rgb),
            "contrast": ratio(card_rgb, glyph_rgb), "glyph_pixels": len(glyphs),
            "title_contrast": ratio(common(p for _, _, p in title_bg), common(title_ink)),
            "sleeve_contrast": ratio(common(p for _, _, p in sleeve), common(note))}


def frame_receipt(png, label, title, mode, appearance_frame):
    return {"label_bounds": list(label), "title_bounds": list(title), "system_night": COLORS[mode][0],
            "sha256": hashlib.sha256(png).hexdigest(),
            **measure(appearance_frame(png, dimensions=SIZE), label, title, mode)}


def prove(out, title, upcoming, paused, *, parked, adb, sh, wait, click, find, appearance_frame, stage):
    """Run after the normal editorial receipts are sealed; preserve the live paused audio queue."""
    def visible(b):
        return 45 <= b[1] < b[3] <= SIZE[1] - 35 and b[3] - b[1] >= 12

    def reveal(label):
        for _ in range(4):
            try:
                wait(lambda n: find(n, label, area=visible), "Control below the fold", seconds=3)
                break
            except RuntimeError:
                sh("input", "swipe", "500", "930", "500", "360", "460")
        click(label, area=visible)

    def player(n):
        return parked(n) and find(n, "Up next: " + upcoming)

    def unchanged(n):
        return player(n) and audio_clock(n) == paused

    def theme(action):
        click("Player options")
        click("Settings")
        reveal("Built-in extensions")
        reveal("Moonlit Cove")
        reveal(action)
        wait(lambda n: find(n, "Moonlit Cove") and find(n, "Close extensions")
             and not find(n, "Back to extensions"), "Theme action did not finish in Gallery")
        click("Close extensions")
        click("Listen", last=True)
        wait(unchanged, "Theme change altered current track, upcoming track or paused position")

    def system_mode():
        match = re.fullmatch(rb"Night mode: (no|yes|auto|custom_schedule|custom_bedtime)",
                             sh("cmd", "uimode", "night").strip())
        if not match:
            raise RuntimeError("Cannot read the isolated Android system night mode")
        return match[1].decode("ascii")

    def select_mode(value):
        sh("cmd", "uimode", "night", value)
        if system_mode() != value:
            raise RuntimeError("Android system night mode did not persist")

    stage("moonlit-queue-prepare")
    click("Listen", last=True)
    wait(unchanged, "Opening the player changed the original paused state")
    if paused < 2:
        click("Play")
        wait(lambda n: find(n, title) and find(n, "Pause") and audio_clock(n) >= 2,
             "Fixture did not advance to a nonzero clock")
        click("Pause")
        _, tree = wait(lambda n: player(n) and audio_clock(n) >= 2, "Fixture did not pause again")
        paused = audio_clock(tree)

    old_mode = system_mode()
    frames = {}
    try:
        theme("Apply theme")
        for mode, (night, *_) in COLORS.items():
            stage("moonlit-queue-" + mode)
            select_mode(night)
            wait(unchanged, "System appearance changed the paused playback state")
            reveal("Queue")

            def on_screen(n):
                labels = find(n, LABEL)
                if len(labels) != 1 or not find(n, upcoming) or not find(n, "Close queue"):
                    return None
                # These unique, untagged WAVs have no visible filename detail.
                if (find(n, title + ".wav") or find(n, upcoming + ".wav")
                        or not find(n, "Remove " + upcoming + ".wav from the queue")):
                    return None
                label, = labels
                titles = [b for b in find(n, title) if label[3] + 2 <= b[1] <= label[3] + 16]
                if len(titles) != 1:
                    return None
                png = adb("exec-out", "screencap", "-p")
                return png, frame_receipt(png, label, titles[0], mode, appearance_frame)

            # Retain only the settled original whose actual glyphs and card colors pass.
            def settled(n):
                sample = on_screen(n)
                if sample:
                    frames[mode] = sample
                return sample

            wait(settled, f"Native {mode} queue label, title or Moonlit Cove pixels did not pass")
            click("Close queue")
            wait(unchanged, "Closing the queue altered current track, upcoming track or paused position")
        stage("moonlit-queue-restore")
        theme("Return to my appearance")
    finally:
        select_mode(old_mode)
    wait(unchanged, "Restoring the system appearance changed the paused playback state")

    payload = out / "moonlit-queue"
    payload.mkdir()
    for mode, (png, _) in frames.items():
        (payload / f"{mode}.png").write_bytes(png)
    receipt = {"device": DEVICE, "apk_sha256": apk_digest(out), "paused_seconds": paused,
               "frames": {mode: receipt for mode, (_, receipt) in frames.items()}}
    (payload / "observations.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="ascii")
    (payload / "screenshots.sha256").write_text(manifest(receipt["frames"]), encoding="ascii")
    stage("pass")


def apk_digest(out):
    digest = (out / "apk-sha256.txt").read_text(encoding="ascii").strip()
    if not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise RuntimeError("Invalid debug APK receipt")
    return digest


def manifest(frames):
    return "".join(f"{frames[mode]['sha256']}  {mode}.png\n" for mode in COLORS)


def verify(out, appearance_frame):
    """Independently remeasure the exact success-only artifact and reject extra files."""
    payload = out / "moonlit-queue"
    if payload.is_symlink() or {p.name for p in payload.iterdir()} != ARTIFACTS or any(
            p.is_symlink() or not p.is_file() for p in payload.iterdir()):
        raise RuntimeError("Unexpected Moonlit queue evidence payload")
    info = json.loads((payload / "observations.json").read_text(encoding="ascii"))
    if (set(info) != {"device", "apk_sha256", "paused_seconds", "frames"} or info["device"] != DEVICE
            or info["apk_sha256"] != apk_digest(out) or type(info["paused_seconds"]) is not int
            or not 2 <= info["paused_seconds"] <= 60 or set(info["frames"]) != set(COLORS)):
        raise RuntimeError("Moonlit queue evidence receipt is incomplete or mismatched")
    for mode, frame in info["frames"].items():
        png = (payload / f"{mode}.png").read_bytes()
        label, title = frame["label_bounds"], frame["title_bounds"]
        if not all(len(box) == 4 and all(type(v) is int for v in box) for box in (label, title)):
            raise RuntimeError("Invalid native label/title bounds in receipt")
        if frame_receipt(png, label, title, mode, appearance_frame) != frame:
            raise RuntimeError(f"Moonlit queue {mode} screenshot no longer matches the receipt")
    if (payload / "screenshots.sha256").read_text(encoding="ascii") != manifest(info["frames"]):
        raise RuntimeError("Moonlit queue screenshot manifest does not match")


if __name__ == "__main__":
    from android_adaptive_smoke import appearance_frame

    if len(sys.argv) != 2:
        raise SystemExit("usage: android_moonlit_queue.py android-editorial-out-dir")
    verify(Path(sys.argv[1]), appearance_frame)
