"""Opt-in [android-player-eq] on the disposable API 35 AVD. UI evidence, not acoustics."""
import hashlib
import json
import re
import subprocess
import time
from xml.etree import ElementTree as ET

from android_app_volume_smoke import APP, HIGHER, LOWER, _parse_app_percent, _parse_stream, _volume_controls
from android_player_layout_smoke import audio_clock

DURATION = 300  # Leave ample room for repeated real UIAutomator captures before natural EOF.
ORIGINAL = "Original sound"
PRESETS = {
    "asmr": "ASMR Near-ear Detail",
    "soft": "Soft Sibilance",
    "warm": "Late-night Warm Bass",
    "voice": "Vocal Clarity",
}
CHOICES = (ORIGINAL, *PRESETS.values(), "Manual")
MESSAGES = {
    "bypassed": "Original sound. Equalizer bypassed.",
    "waiting": "The selected equalizer will be checked when this audio plays.",
    "applied": "Equalizer applied to this audio.",
    "unavailable": "Equalizer unavailable for this playback. No filter is applied.",
}
LIVE = ("applied", "unavailable")
APPLY = "Apply equalizer"


def music(sh):
    try:
        return _parse_stream(sh("cmd", "media_session", "volume", "--stream", "3", "--get"))
    except (RuntimeError, subprocess.CalledProcessError):
        return _parse_stream(sh("media", "volume", "--stream", "3", "--get"))


def _app_percent(sh, *, allow_default):
    try:
        # Read only one integer from this disposable fixture's preferences; don't export the XML.
        raw = sh("run-as", APP, "cat", "shared_prefs/listening.xml")
    except subprocess.CalledProcessError as exc:
        if b"No such file" in (exc.output or b""):
            return (100, "default") if allow_default else (None, "missing")
        return None, "read-error"
    except (OSError, subprocess.TimeoutExpired):
        return None, "read-error"
    try:
        return _parse_app_percent(raw), "saved"
    except (RuntimeError, ET.ParseError):
        if allow_default:
            try:
                return _parse_app_percent(raw, allow_default=True), "default"
            except (RuntimeError, ET.ParseError):
                pass
        return None, "invalid-or-unset"


def await_app_percent(sh, expected, previous=None):
    # SharedPreferences.apply updates memory synchronously but writes to disk later.
    # Allow the previous value (or an unreadable snapshot) to settle, not a wrong new step.
    for attempt in range(1, 13):
        saved, state = _app_percent(sh, allow_default=100 in (expected, previous))
        if saved == expected or state == "read-error" or (saved is not None and saved != previous):
            break
        if attempt < 12:
            time.sleep(.2)
    return saved, state, attempt


def prepare(serial, apk, sh):
    # The shared runner already checked the AVD name and will install from a clean, wiped image.
    if (serial != "emulator-5556" or apk.name != "app-debug.apk"
            or sh("getprop", "ro.build.version.sdk").strip() != b"35"
            or not any(sh("getprop", key).strip() == b"1" for key in ("ro.boot.qemu", "ro.kernel.qemu"))
            or sh("pm", "list", "packages", APP).strip()):
        raise RuntimeError("Player EQ requires a clean disposable API 35 debug AVD")
    sh("svc", "wifi", "disable")
    sh("cmd", "connectivity", "airplane-mode", "enable")
    if sh("settings", "get", "global", "airplane_mode_on").strip() != b"1":
        raise RuntimeError("Player EQ could not confirm offline mode")
    return music(sh)


def reading(nodes, current, draft, find, checked):
    # The selected radio button is only a draft; require the committed name and status separately.
    if not all(find(nodes, t) for t in ("Equalizer", APPLY, "Cancel", *CHOICES)):
        return None
    names = [t for t in CHOICES if find(nodes, "Selected for playback: " + t)]
    if names != [current] or not all(checked(nodes, t) is (t == draft) for t in CHOICES):
        return None
    states = [k for k, message in MESSAGES.items() if find(nodes, message)]
    return states[0] if len(states) == 1 else None


def position(nodes, title, upcoming, playing, find):
    labels = ("Now playing", "Pause") if playing else ("Paused", "Play")
    if (not all(find(nodes, t) for t in (*labels, title, "Up next: " + upcoming + ".wav", "Equalizer",
                                         "App volume", "Playback position", "Minimize to library"))
            or any(find(nodes, t) for t in (APPLY, "Done", "Play" if playing else "Pause"))):
        return -1
    elapsed = audio_clock(nodes)
    left = [60 * int(m[1]) + int(m[2]) for n in nodes if n.get("package") == APP
            and (m := re.fullmatch(r"−(\d+):([0-5]\d)", n.get("text", "")))]
    if len(left) != 1 or not 0 < elapsed < DURATION or not DURATION - 1 <= elapsed + left[0] <= DURATION:
        return -1
    return elapsed


def check_advance(before, after, seconds):
    if after <= before or abs(after - before - seconds) > 4:
        raise RuntimeError("Audio clock stalled, restarted or jumped during a live player adjustment")


def volume_thumb(rgb, slider, decrease, increase, thumb_center):
    # At 160 dpi, the equal-width +/- buttons independently span the actual
    # slider. The scrolling dialog can clip Material3's 10dp TalkBack padding.
    left, top, right, bottom = slider
    start, y1, mid1, end1 = decrease
    mid2, y2, end, end2 = increase
    if (start - left != right - end or start - left not in (0, 10)
            or end - start < 180 or bottom - top != 44
            or mid2 - mid1 != 8 or abs((mid1 - start) - (end - mid2)) > 1
            or (y1, end1) != (y2, end2) or y1 - bottom != 2 or end1 - y1 < 48):
        raise RuntimeError("Unexpected volume rail or fine-step geometry")
    # Pixel index i represents i + 0.5 in the layout. Slider.kt positions the
    # 4px handle over a continuous range [start + 2, end - 2]. Do not clamp.
    center = thumb_center(rgb, (start, top, end, bottom)) + .5
    if not start + 2 <= center <= end - 2:
        raise RuntimeError("Handle outside the volume rail")
    # Verify one complete handle, not a decorative edge, track or second peak.
    # These scanlines straddle the 16px track but stay inside the 44px handle.
    for dy in (-17, -11, 11, 17):
        y = (top + bottom) // 2 + dy
        edges = [x for x in range(start, end + 1)
                 if sum(abs(a - b) for a, b in zip(rgb(x - 1, y), rgb(x, y))) >= 20]
        if edges != [center - 2, center + 2]:
            raise RuntimeError("No unique full-width volume handle")
    return center, (center - start - 2) / (end - start - 4)


def prove(title, upcoming, out, baseline, wav_hashes, *, sh, layout, wait, click, capture, find, box,
          checked, resumed_package, appearance_frame, thumb_center):
    """After adaptive 03: real WAVs selected through DocumentsUI, first track explicitly started."""
    started = time.monotonic()
    observations, frames, results = [], {}, {}

    def record(name, **values):
        if time.monotonic() - started > 420:
            raise RuntimeError("Player EQ observation budget exceeded")
        if resumed_package() != "earhaven" or music(sh) != baseline:
            raise RuntimeError(name + ": lost foreground or STREAM_MUSIC changed")
        observations.append({"step": name, "seconds": round(time.monotonic() - started, 2), **values})

    def shot(name, expected):
        key = "eq-" + name
        nodes = capture(key, expected)
        raw = (out / (key + ".png")).read_bytes()
        pixels = appearance_frame(raw)
        sample = (pixels(x, y) for y in range(210, 990, 15) for x in range(90, 450, 15))
        digest = hashlib.sha256(raw).hexdigest()
        if max(max(c) - min(c) for c in zip(*sample)) < 18 or (name in PRESETS and digest in frames.values()):
            raise RuntimeError(key + ": blank content or stale preset capture")
        frames[key + ".png"] = digest
        return nodes, pixels

    def player(name, playing, held=None, live=None):
        def visible(n):
            p = position(n, title, upcoming, playing, find)
            return p > 0 and (held is None or p == held) and (live is None or p > live[0])
        _, nodes = wait(visible, name + ": expected the same track, next item and playback state")
        point = position(nodes, title, upcoming, playing, find), time.monotonic()
        if live is not None:
            check_advance(live[0], point[0], point[1] - live[1])
        record(name, playing=playing, elapsed=point[0])
        return point

    def panel(name, current, allowed, draft=None):
        draft = current if draft is None else draft
        nodes, _ = shot(name, lambda n: reading(n, current, draft, find, checked) in allowed)
        status = reading(nodes, current, draft, find, checked)
        record(name, selected=current, draft=draft, status=status)
        if name in PRESETS:
            print(f"Native player EQ {name}: {status}", flush=True)
        return status

    def volume(name, expected, button=None, previous=None):
        if button is not None:
            click(button)

        def visible(n):
            controls = _volume_controls(n, box)
            return (find(n, "Done") and controls is not None
                    and controls[1].get("enabled") == "true"
                    and (controls[2].get("enabled") == "true") == (expected < 100))

        nodes, pixels = shot(name, visible)
        bounds, lower, higher = map(box, _volume_controls(nodes, box))
        try:
            center, fraction = volume_thumb(pixels, bounds, lower, higher, thumb_center)
        except RuntimeError:
            center = fraction = None
        saved, state, attempts = await_app_percent(sh, expected, previous)
        # Independent of the observed thumb: the expected pixel offset rounds
        # to the nearest integer on Material3's continuous (steps = 0) track.
        target = lower[0] + 2 + ((higher[2] - lower[0] - 4) * expected + 50) // 100
        if saved != expected or fraction is None or abs(fraction - expected / 100) > .024 or center != target:
            rendered = "unreadable" if fraction is None else f"{fraction:.4f}"
            raise RuntimeError(f"{name}: expected={expected}% stored={saved} storage={state} "
                               f"reads={attempts} native_thumb={rendered} center={center} "
                               f"slider_bounds={bounds} buttons={lower},{higher}")
        record(name, app_percent=saved, storage=state, reads=attempts, thumb=round(fraction, 4),
               center_px=center, pointer_x=[lower[0], higher[2]], semantics_x=[bounds[0], bounds[2]])
        return fraction

    player("first-play", True)
    click("Pause")
    held = player("paused", False)[0]
    layout(540, 1200, 1.0)
    shot("player", lambda n: position(n, title, upcoming, False, find) == held)
    click("Equalizer")
    panel("original", ORIGINAL, ("bypassed",))
    near = PRESETS["asmr"]
    click(near)
    panel("draft", ORIGINAL, ("bypassed",), near)
    click(APPLY)
    player("paused-apply", False, held)
    click("Equalizer")
    panel("waiting", near, ("waiting",))
    click(PRESETS["soft"])
    panel("cancel-draft", near, ("waiting",), PRESETS["soft"])
    click("Cancel")
    player("paused-cancel", False, held)
    click("Equalizer")
    panel("cancelled", near, ("waiting",))
    click("Cancel")
    player("still-paused", False, held)

    click("Play")
    point = player("resume", True, live=(held, time.monotonic()))
    click("Equalizer")
    results["asmr"] = panel("asmr", near, LIVE)
    click("Cancel")
    point = player("before-volume", True, live=point)
    click("App volume")
    v100 = volume("volume-default", 100)
    v99 = volume("volume-99", 99, LOWER, previous=100)
    v98 = volume("volume-98", 98, LOWER, previous=99)
    again = volume("volume-up", 99, HIGHER, previous=98)
    if min(v100 - v99, v99 - v98, again - v98) < .003 or abs(v99 - again) > .005:
        raise RuntimeError("Live slider did not follow the exact reversible one-point steps")
    click("Done")
    point = player("after-volume", True, live=point)
    shot("live-player", lambda n: position(n, title, upcoming, True, find) > point[0])
    click("Equalizer")
    panel("after-volume", near, (results["asmr"],))

    for key, preset in list(PRESETS.items())[1:]:
        click(preset)
        click(APPLY)
        point = player("playing-" + key, True, live=point)
        click("Equalizer")
        results[key] = panel(key, preset, LIVE)
    click(ORIGINAL)
    click(APPLY)
    point = player("playing-original", True, live=point)
    click("Equalizer")
    panel("bypass", ORIGINAL, ("bypassed",))

    # Start again with a non-default choice, so a cold restart cannot pass by retaining it.
    click(near)
    click(APPLY)
    player("non-default-before-stop", True, live=point)
    click("Pause")
    last = player("parked", False)[0]
    click("Equalizer")
    panel("before-stop", near, ("waiting",))
    click("Cancel")
    click("App volume")
    volume("volume-final", 99)
    click("Done")
    player("parked-before-restart", False, last)
    pid = sh("pidof", APP).strip()
    sh("input", "keyevent", "KEYCODE_HOME")
    time.sleep(1)
    sh("am", "force-stop", APP)
    launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
    new_pid = sh("pidof", APP).strip()
    if (not pid.isdigit() or not new_pid.isdigit() or new_pid == pid or b"Status: ok" not in launch
            or b"Exception" in launch or b"Error:" in launch):
        raise RuntimeError("Cold player reopen did not replace the app process")

    def idle(n):
        return (find(n, title) and find(n, "Tracks: 2") and not find(n, "Pause")
                and not find(n, "Player options"))
    wait(lambda n: idle(n) and find(n, "Restore queue"), "Cold launch did not offer the paused queue")
    click("Restore queue")
    wait(lambda n: idle(n) and find(n, "Queue restored. Playback is paused.") and find(n, "Play"),
         "Queue staging unexpectedly played or lost one item")
    resume = time.monotonic()
    click("Play")
    cold = player("cold-resume", True)[0]
    if not last - 2 <= cold <= last + (time.monotonic() - resume) + 4:
        raise RuntimeError("Restored playback was not near the saved position")
    click("Pause")
    held = player("cold-paused", False)[0]
    click("Equalizer")
    panel("cold", ORIGINAL, ("bypassed",))
    click("Cancel")
    click("App volume")
    volume("volume-cold", 99)
    click("Done")
    player("cold-finished", False, held)
    if len(wav_hashes) != 2 or any(sh("sha256sum", path).decode().split()[0] != digest
                                   for path, digest in wav_hashes.items()):
        raise RuntimeError("Synthetic WAV sources changed")

    scope = ("API 35 native player UI and clock only. 'applied' is the app's session readback status. "
             "'unavailable' is fallback only; neither proves an audible effect, gain or hardware output.")
    (out / "eq-observations.json").write_text(json.dumps({
        "api": 35, "apk_sha256": (out / "apk-sha256.txt").read_text().strip(),
        "wav_sha256": sorted(wav_hashes.values()), "duration": DURATION, "scope": scope,
        "stream_music_index_min_max": baseline, "stream_unchanged_at_checks": True,
        "live_status": results, "observations": observations,
    }, indent=2) + "\n")
    (out / "eq-screenshots.sha256").write_text("".join(f"{v}  {k}\n" for k, v in frames.items()))
    report = ", ".join(f"{key}: {value}" for key, value in results.items())
    print("Android player EQ UI: " + report)
    (out / "EQ-RESULT.txt").write_text(report + "\n" + scope + "\n")
