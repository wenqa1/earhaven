"""Opt-in layout evidence for the isolated adaptive AVD. No preference injection."""

import hashlib
from pathlib import Path
import re
import tempfile
import time

APP = "com.earhaven.rebuild"
IMMERSIVE, COMPACT, LYRICS = "Immersive cover", "Compact controls", "Lyrics first"
SEEK, OPTIONS = "Playback position", "Player options"
WAV_CLOCK = re.compile(r"(\d+):([0-5]\d)")
LYRIC = "QA Night tide fixture"
LYRIC_FILE = "QA-layout-cue.txt"
VOLUME = "App volume"


def audio_clock(nodes):
    labels = [m for node in nodes if node.get("package") == APP
              and (m := WAV_CLOCK.fullmatch(node.get("text", "")))]
    return int(labels[0][1]) * 60 + int(labels[0][2]) if len(labels) == 1 else -1


def slider_bounds(nodes, *, box):
    sliders = [box(node) for node in nodes if node.get("package") == APP
               and node.get("class") in ("android.widget.SeekBar", "android.widget.ProgressBar")
               and any(desc.get("content-desc") == VOLUME for desc in node.iter("node"))]
    return sliders[0] if len(sliders) == 1 else None


def player_layout_proof(
    title, upcoming, out, *, adb, sh, layout, wait, click, capture, find, box,
    choose, tag_checked, video_seconds, appearance_frame, thumb_fraction, fixture_folder,
):
    """Run after adaptive layout 06. Stage QA-Film.mp4 using the existing helper first.

    Run alone rather than after locale, playback mode, or timer experiments.
    All assertions are normal app UI, public synthetic fixtures, and screenshot/geometry.
    """
    layout(1280, 900, 1.0)
    click("Open player", area=lambda b: b[0] > 640)
    layout(540, 1200, 1.0)
    next_label = f"Up next: {upcoming}.wav"

    def top(n, label):
        bounds = find(n, label)
        return min((b[1] for b in bounds), default=-1)

    def has(n, *labels):
        return all(find(n, label) for label in labels)

    def audio(n, playing, preset=None, clock=None):
        action = "Pause" if playing else "Play"
        if not has(n, OPTIONS, "Minimize to library", title, next_label, SEEK, action):
            return False
        if find(n, "Play" if playing else "Pause") or find(n, "Apply layout"):
            return False
        now = audio_clock(n)
        if now < 0 or (clock is not None and now != clock):
            return False
        if preset == IMMERSIVE:
            return 0 <= top(n, SEEK) < top(n, action) and not find(n, "Open lyrics")
        if preset == COMPACT:
            return 0 <= top(n, action) < top(n, SEEK) and not find(n, "Open lyrics")
        if preset == LYRICS:
            return 0 <= top(n, "Open lyrics") < top(n, SEEK) and find(n, LYRIC)
        return True

    def picker(preset, *, video=False, restore=False):
        if not video:
            click(OPTIONS)
        click("Player layout")
        wait(lambda n: has(n, IMMERSIVE, COMPACT, LYRICS), "Layout options did not open")
        if restore:
            click("Preview default layout")
        else:
            click(preset)
            wait(lambda n: tag_checked(n, preset) is True, "Draft radio choice not selected")
            click("Preview layout")
        wait(lambda n: has(n, f"Previewing: {preset}", "Apply layout", "Cancel"), "Layout preview not visible")

    def settings(prepare=False):
        click(OPTIONS)
        click("Settings")
        wait(lambda n: has(n, "Theme style", "Record Room", "Graphite"), "Appearance settings not visible")
        if prepare:
            click("Record Room")
            click("Graphite")
        wait(lambda n: tag_checked(n, "Record Room") is True and tag_checked(n, "Graphite") is True,
             "Layout operations changed the selected style or palette")
        click("Listen", last=True)

    def volume(prepare=False):
        click(VOLUME)
        _, nodes = wait(lambda n: slider_bounds(n, box=box) and find(n, "Done"), "App volume dialog not visible")
        if prepare:
            left, top_edge, right, bottom = slider_bounds(nodes, box=box)
            sh("input", "tap", str(left + (right-left)*4//10), str((top_edge+bottom)//2))
            time.sleep(.5)
            _, nodes = wait(lambda n: slider_bounds(n, box=box) and find(n, "Done"), "App volume slider disappeared")
        fraction = thumb_fraction(appearance_frame(adb("exec-out", "screencap", "-p")), slider_bounds(nodes, box=box))
        click("Done")
        return fraction

    def attach_lyrics():
        raw = ("[00:00.00]" + LYRIC + "\n[01:55.00] QA closing cue\n").encode()
        destination = f"/sdcard/Download/{fixture_folder}/{LYRIC_FILE}"
        with tempfile.TemporaryDirectory() as tmp:
            local = Path(tmp)/LYRIC_FILE
            local.write_bytes(raw)
            adb("push", str(local), destination)
        # Use txt so DocumentsUI can offer text/plain; the content is timed LRC.
        sh("am", "broadcast", "--user", "current", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
           "-d", f"file:///storage/emulated/0/Download/{fixture_folder}/{LYRIC_FILE}")

        def documents(n):
            return next((node.get("package") for node in n
                         if "documentsui" in node.get("package", "").lower()), None)

        click("Lyrics")
        click("Add local lyrics")
        _, nodes = wait(documents, "Lyrics system document picker did not appear")
        pkg = documents(nodes)
        def root(label):
            _, tree = wait(documents, "DocumentsUI did not stay open")
            if not find(tree, "Open from", pkg):
                click("Show roots", pkg)
            _, drawer = wait(lambda n: find(n, "Open from", pkg), "Document roots are not visible")
            area = lambda b: b[0] < 330 and b[3] > 105
            if not find(drawer, label, pkg, area):
                raise RuntimeError("The requested storage root was not offered")
            click(label, pkg, area=area)

        if not (find(nodes, fixture_folder, pkg) or find(nodes, LYRIC_FILE, pkg)):
            try:
                root("Downloads")
                _, nodes = wait(lambda n: find(n, fixture_folder, pkg) or find(n, LYRIC_FILE, pkg),
                                "Downloads did not expose the synthetic lyric fixture", seconds=8)
            except RuntimeError:
                device = sh("getprop", "ro.product.model").decode().strip()
                if not device:
                    raise RuntimeError("DocumentsUI has no usable storage root") from None
                root(device)
                click("Download", pkg)
                _, nodes = wait(lambda n: find(n, fixture_folder, pkg),
                                "Device storage did not expose the lyric fixture")
        if not find(nodes, LYRIC_FILE, pkg):
            click(fixture_folder, pkg)
        click(LYRIC_FILE, pkg)
        _, nodes = wait(lambda n: not documents(n) or find(n, "Open", pkg),
                        "Lyric selection did not finish")
        if documents(nodes):
            click("Open", pkg)
        wait(lambda n: has(n, "Synced lyrics", "Close lyrics"), "Timed lyric fixture did not attach")
        click("Close lyrics")
        if sh("sha256sum", destination).decode().split()[0] != hashlib.sha256(raw).hexdigest():
            raise RuntimeError("Lyric fixture source changed")

    def cold_launch(expected):
        sh("input", "keyevent", "KEYCODE_HOME")
        time.sleep(1)
        sh("am", "force-stop", APP)
        launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                    "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        if b"Status: ok" not in launch:
            raise RuntimeError("Cold-launch activity did not start")
        _, nodes = wait(lambda n: has(n, "Restore queue") and not find(n, OPTIONS) and not find(n, "Pause"),
                        "Cold launch opened or played the previous queue")
        positions = [int(match[1])*60+int(match[2]) for node in nodes if node.get("package") == APP
                     and (match := re.fullmatch(r"Last position: (\d+):([0-5]\d)", node.get("text", "")))]
        if len(positions) != 1 or abs(positions[0]-expected) > 2:
            raise RuntimeError("Cold queue offer did not keep the latest paused position")
        click("Restore queue")
        wait(lambda n: has(n, "Queue restored. Playback is paused.", "Play", "Tracks: 2")
                       and not find(n, OPTIONS) and not find(n, "Pause"),
             "State-only cold queue staging lost an item or started playback")
        click("Play")  # only this explicitly starts the restored queue after cold launch

    _, n = wait(lambda n: audio(n, True) or audio(n, False), "Initial synthetic audio queue not open")
    if find(n, "Pause"):
        click("Pause")
    wait(lambda n: audio(n, False), "Initial track did not pause")
    settings(prepare=True)
    original_volume = volume(prepare=True)
    if not .24 < original_volume < .62:
        raise RuntimeError("Did not observe a nondefault in-app volume for continuity")
    _, n = wait(lambda n: audio(n, False), "Settings round trip changed the active queue")
    paused_at = audio_clock(n)

    picker(IMMERSIVE)
    click("Apply layout")
    capture("layout-01-immersive-applied", lambda n: audio(n, False, IMMERSIVE, paused_at))

    click("Play")
    _, n = wait(lambda n: audio(n, True, IMMERSIVE) and audio_clock(n) >= 4,
                "Explicit Play did not advance the audio clock")
    before = audio_clock(n)
    sampled_at = time.monotonic()
    picker(COMPACT)
    _, n = wait(lambda n: has(n, title, next_label, "Pause", "Apply layout") and audio_clock(n) >= before,
                "Live preview lost the playing track, next item or progress")
    preview_clock = audio_clock(n)
    click("Apply layout")
    n = capture("layout-02-compact-applied", lambda n: audio(n, True, COMPACT) and audio_clock(n) >= preview_clock)
    observed = audio_clock(n)
    if observed > before + time.monotonic() - sampled_at + 5:
        raise RuntimeError("Live layout application jumped the audio clock forward")
    if observed >= 113:
        raise RuntimeError("Continuity sample is too close to the synthetic track ending")
    click("Pause")
    _, n = wait(lambda n: audio(n, False, COMPACT), "Compact player did not pause")
    paused_at = audio_clock(n)
    attach_lyrics()
    wait(lambda n: audio(n, False, COMPACT, paused_at), "Lyrics operation changed the paused clock")

    picker(LYRICS)
    click("Cancel")
    wait(lambda n: audio(n, False, COMPACT, paused_at), "Cancelling the draft did not restore the compact layout")
    picker(LYRICS)
    click("Apply layout")
    capture("layout-03-lyrics-applied", lambda n: audio(n, False, LYRICS, paused_at))
    time.sleep(2.0)
    wait(lambda n: audio(n, False, LYRICS, paused_at), "Applied layout resumed or sought paused audio")

    click("Queue")
    wait(lambda n: has(n, "Current track", title + ".wav", upcoming + ".wav", "Close queue"),
         "Queue sheet did not retain the current and next synthetic identities")
    click("Close queue")

    click("Minimize to library")
    choose("QA-Film.mp4", video=True)
    wait(lambda n: has(n, "Close video", "Play", SEEK) and video_seconds(n) == 0 and not find(n, "Pause"),
         "MP4 did not hold paused at zero before explicit Play")
    click("Play")
    wait(lambda n: has(n, "Close video", "Pause", SEEK) and 2 <= video_seconds(n) < 30,
         "Explicit MP4 play did not advance")
    click("Pause")
    _, n = wait(lambda n: has(n, "Close video", "Play", SEEK) and video_seconds(n) >= 2 and not find(n, "Pause"),
                "MP4 did not pause at a usable nonzero offset")
    video_at = video_seconds(n)
    picker(COMPACT, video=True)
    click("Apply layout")

    def parked_video(n):
        return (has(n, "Close video", "Play", SEEK) and not find(n, "Pause") and not find(n, "Apply layout")
                and video_seconds(n) == video_at and not find(n, "Save the video to attach local lyrics."))

    capture("layout-04-mp4-paused", parked_video)
    time.sleep(2.0)
    wait(parked_video, "Video layout restarted, resumed, or lost the position of the paused clip")
    click("Close video")
    click("Listen", last=True)
    wait(lambda n: audio(n, False, COMPACT, paused_at), "Video close/layout switch altered the preserved audio queue")

    cold_launch(paused_at)
    n = capture("layout-05-cold-preset", lambda n: audio(n, True, COMPACT) and audio_clock(n) >= max(0, paused_at - 2))
    click("Pause")
    _, n = wait(lambda n: audio(n, False, COMPACT), "Cold-resumed audio did not pause")
    cold_at = audio_clock(n)
    picker(IMMERSIVE, restore=True)
    click("Apply layout")
    capture("layout-06-reset-default", lambda n: audio(n, False, IMMERSIVE, cold_at))
    settings()
    reset_volume = volume()
    if abs(reset_volume - original_volume) > .035:
        raise RuntimeError("Layout reset changed the independently set in-app volume")
    wait(lambda n: audio(n, False, IMMERSIVE, cold_at), "Appearance and gain checks changed playback state")

    # Reset persists too; restoring a queue stays state-only until explicitly started.
    cold_launch(cold_at)
    capture("layout-07-cold-default", lambda n: audio(n, True, IMMERSIVE) and audio_clock(n) >= max(0, cold_at - 2))
    click("Pause")
    wait(lambda n: audio(n, False, IMMERSIVE), "Final fixture playback did not pause")
    (out/"PLAYER-LAYOUT-PASS.txt").write_text(
        "Three applied native phone layouts, actual SAF timed lyrics, preview/cancel, layout-only reset, "
        "two cold launches and state-only queue staging. "
        f"Observed app volume {original_volume:.3f} -> {reset_volume:.3f} and styles preserved. "
        f"MP4 stayed paused at {video_at}s; music identity, queue and paused clock preserved. "
        "No real audio-route, sound, split-screen, or physical device assertion.\n"
    )
