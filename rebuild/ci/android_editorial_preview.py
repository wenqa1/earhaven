"""Independent editorial preview on the existing clean, offline API 35 adaptive AVD."""
import hashlib
import json
import os
import shlex
import tempfile
import time
import wave
from pathlib import Path
from urllib.parse import quote

from android_home_glass_smoke import _clickable, _tabs
from android_player_layout_smoke import audio_clock

APP = "com.earhaven.rebuild"
TITLES = ("Night Rain over Cedar Woods and an Open Window", "Warm Room Tone under Rain in the Quiet Pines")
BASE = (540, 1200)
PREVIEWS = ("editorial-01-home", "editorial-02-immersive")


def native_pixels(path, appearance_frame):
    """Reject broken/blank frames and compare content, ignoring system chrome."""
    png = path.read_bytes()
    rgb = appearance_frame(png, dimensions=BASE)
    sample = [rgb(x, y) for y in range(70, 1110, 18) for x in range(22, 522, 18)]
    colors = {tuple(channel // 12 for channel in pixel) for pixel in sample}
    tones = [sum(pixel) / 3 for pixel in sample]
    if len(colors) < 18 or max(tones) - min(tones) < 52:
        raise RuntimeError("Editorial screenshot looks blank or lacks local app content")
    return png, sample


def distinct_home_and_player(home, player):
    return sum(max(abs(a - b) for a, b in zip(p, q)) >= 18 for p, q in zip(home, player)) >= .08 * len(home)


def prove_editorial(out, *, adb, sh, layout, wait, click, capture, find, box, choose,
                    resumed_package, appearance_frame, folder):
    out = Path(out)
    if sh("getprop", "ro.build.version.sdk").strip() != b"35":
        raise RuntimeError("Editorial screenshots require API 35 on the dedicated adaptive AVD")
    sh("svc", "wifi", "disable")
    sh("cmd", "connectivity", "airplane-mode", "enable")
    if sh("settings", "get", "global", "airplane_mode_on").strip() != b"1":
        raise RuntimeError("Editorial AVD is not confirmed offline")
    width, height = BASE
    layout(width, height, 1.0)
    status = out / "editorial-stage.txt"

    def stage(value):
        status.write_text(value + "\n", encoding="ascii")

    stage("stage-two-silent-fixtures")
    remote_root = "/sdcard/Download/" + folder + "/"
    sh("mkdir", "-p", remote_root)
    hashes = {}
    with tempfile.TemporaryDirectory(prefix="earhaven-editorial-wav-") as tmp:
        for index, title in enumerate(TITLES):
            filename = title + ".wav"
            sample = Path(tmp) / filename
            with wave.open(str(sample), "wb") as writer:
                writer.setparams((1, 2, 22050, 0, "NONE", "not compressed"))
                writer.writeframes(bytes(22050 * (60 + index) * 2))
            target = remote_root + filename
            adb("push", str(sample), target)
            digest = hashlib.sha256(sample.read_bytes()).hexdigest()
            if sh("sha256sum", shlex.quote(target)).decode().split()[0] != digest:
                raise RuntimeError("Could not verify staged synthetic PCM bytes")
            hashes[target] = digest
            sh("am", "broadcast", "--user", "current", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
               "-d", "file://" + quote("/storage/emulated/0/Download/" + folder + "/" + filename))

    stage("launch-clean-home")
    launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
    if b"Status: ok" not in launch or b"Error:" in launch or b"Exception" in launch:
        raise RuntimeError("Dedicated editorial app did not launch")

    def has(nodes, *labels):
        return all(find(nodes, label) for label in labels)

    def idle(nodes):
        return resumed_package() == "earhaven" and not any(find(nodes, label) for label in
            ("Pause", "Minimize to library", "Player options", "Open player", "Restore queue"))

    def tabs(nodes, active):
        return _tabs(nodes, active, box, width, height)

    wait(lambda n: idle(n) and tabs(n, "Listen"), "Clean Listen did not open without playback")
    click("Library", last=True)
    stage("real-multiple-document-import")
    choose(TITLES[0] + ".wav", batch_companion=TITLES[1] + ".wav")
    wait(lambda n: idle(n) and has(n, "Added: 2 · Already in library: 0 · Failed: 0", "Done"),
         "Real two-item batch did not complete in an idle library")
    click("Done")
    click("Listen", last=True)

    def touch(nodes, label):
        value = _clickable(nodes, label, box, width, height)
        return value[1] if value else None

    def featured(nodes):
        items = [(b, title) for title in TITLES for b in find(nodes, title)
                 if 0 <= b[0] < b[2] <= width and 0 <= b[1] < b[3] <= height - 58]
        return min(items, key=lambda x: x[0][1]) if items else None

    def home(nodes):
        return (idle(nodes) and tabs(nodes, "Listen") and has(nodes, "EarHaven", "Choose folder", "Open audio")
                and featured(nodes) and touch(nodes, "Play") and touch(nodes, "Choose folder")
                and not any(find(nodes, label) for label in ("Audio import finished.", "See results")))

    # Keep both the genuine import and the native dismissal animation. Wait for
    # the notice to clear, rather than capturing a faint frame during its fade.
    stage("wait-for-import-notice-to-clear")
    wait(home, "Content-backed Listen did not settle after the import notice")
    stage("capture-idle-real-content-home")
    home_nodes = capture(PREVIEWS[0], home)
    first_title = featured(home_nodes)[1]
    play_bounds = touch(home_nodes, "Play")
    home_png, first_pixels = native_pixels(out / (PREVIEWS[0] + ".png"), appearance_frame)
    wait(home, "Listen content changed before explicit Play")

    if os.environ.get("EARHAVEN_ANDROID_HOME_LARGE") == "true":
        from android_home_large import prove_large_home
        prove_large_home(out, first_title, sh=sh, layout=layout, wait=wait, click=click, capture=capture,
                         find=find, box=box, idle=idle, stage=stage, appearance_frame=appearance_frame)
        wait(lambda n: home(n) and featured(n)[1] == first_title and touch(n, "Play") == play_bounds,
             "Home did not restore the original title and Play position at 1×")

    def inside_play(b):
        return play_bounds[0] <= b[0] < b[2] <= play_bounds[2] and play_bounds[1] <= b[1] < b[3] <= play_bounds[3]

    def matches_player(nodes):
        return (resumed_package() == "earhaven" and has(nodes, first_title, "Playback position",
                    "Minimize to library", "Player options") and
                not any(find(nodes, tab) for tab in ("Listen", "Library", "Settings")))

    stage("explicit-hero-play-then-pause")
    click("Play", area=inside_play)
    wait(lambda n: matches_player(n) and has(n, "Pause"), "Real hero Play did not open the chosen track")
    click("Pause")

    def parked(nodes):
        return (matches_player(nodes) and has(nodes, "Play") and not find(nodes, "Pause") and
                any(find(nodes, label) for label in ("Paused", "Ready to play")) and audio_clock(nodes) >= 0 and
                touch(nodes, "Play") and touch(nodes, "Minimize to library") and touch(nodes, "Player options"))

    _, player_nodes = wait(parked, "The real immersive player did not pause")
    paused = audio_clock(player_nodes)
    stage("capture-paused-immersive-player")
    player_nodes = capture(PREVIEWS[1], lambda n: parked(n) and audio_clock(n) == paused)
    player_png, second_pixels = native_pixels(out / (PREVIEWS[1] + ".png"), appearance_frame)
    if not distinct_home_and_player(first_pixels, second_pixels):
        raise RuntimeError("Home and immersive PNGs are blank/stale near-duplicates")
    time.sleep(1)
    wait(lambda n: parked(n) and audio_clock(n) == paused, "Decoder clock moved during paused player capture")
    if os.environ.get("EARHAVEN_ANDROID_PLAYER_LARGE") == "true":
        from android_player_large import prove_large_player
        prove_large_player(out, first_title, paused, player_nodes, adb=adb, sh=sh, layout=layout, wait=wait,
                           click=click, capture=capture, find=find, box=box, stage=stage,
                           resumed_package=resumed_package, appearance_frame=appearance_frame)
        wait(lambda n: parked(n) and audio_clock(n) == paused and
             touch(n, "Play") == touch(player_nodes, "Play"), "Player did not restore its original 1× state")
    click("Minimize to library")
    wait(lambda n: tabs(n, "Library") and not find(n, "Pause") and not find(n, "Minimize to library"),
         "Player did not return to the paused library route")

    if os.environ.get("EARHAVEN_ANDROID_MINI_PLAYER") == "true":
        from android_mini_player_smoke import prove
        prove(out, first_title, next(t for t in TITLES if t != first_title), paused,
              adb=adb, sh=sh, layout=layout, wait=wait, click=click, capture=capture,
              find=find, box=box, stage=stage, parked=parked, resumed_package=resumed_package,
              appearance_frame=appearance_frame)

    if os.environ.get("EARHAVEN_ANDROID_LIBRARY_FILTERS") == "true":
        from android_library_filters_smoke import prove
        prove(out, first_title, adb=adb, sh=sh, layout=layout, wait=wait, click=click, capture=capture,
              find=find, box=box, stage=stage, resumed_package=resumed_package, appearance_frame=appearance_frame)

    if os.environ.get("EARHAVEN_ANDROID_GALLERY_LAYOUTS") == "true":
        from android_builtin_gallery import prove
        prove(out, first_title, next(t for t in TITLES if t != first_title), paused,
              adb=adb, sh=sh, wait=wait, click=click, find=find, box=box, stage=stage,
              parked=parked, resumed_package=resumed_package, appearance_frame=appearance_frame)

    stage("verify-original-fixtures")
    if any(sh("sha256sum", shlex.quote(p)).decode().split()[0] != h for p, h in hashes.items()):
        raise RuntimeError("Original synthetic WAV bytes changed")
    observations = {
        "device": "API 35, dedicated offline AVD, 540x1200, 160dpi, font scale 1.0",
        "home": "Real two-file DocumentsUI batch, verified idle at capture; exactly one explicit hero Play afterward",
        "player": f"Real paused immersive route, agreed at {paused}s across native capture and a later UI read",
        "scope": "Scripted native taps, UI-tree labels and hit bounds, original PNG pixels. No audible output, "
                 "physical devices, OCR/clipping guarantee, or hardware/VoiceOver equivalent claim.",
        "samples": {name: hashlib.sha256(png).hexdigest() for name, png in zip(PREVIEWS, (home_png, player_png))},
        "checks": {"play_dp_on_home": play_bounds, "play_dp_on_player": touch(player_nodes, "Play"),
                   "exit_dp_on_player": touch(player_nodes, "Minimize to library")},
    }
    (out / "editorial-visual-observations.json").write_text(json.dumps(observations, indent=2) + "\n", encoding="utf-8")
    (out / "editorial-screenshots.sha256").write_text("".join(
        f"{sha}  {name}.png\n" for name, sha in observations["samples"].items()), encoding="ascii")
    if os.environ.get("EARHAVEN_ANDROID_EDITORIAL_WATCH") == "true":
        from android_editorial_watch import prove_watch
        prove_watch(out, adb=adb, sh=sh, wait=wait, click=click, capture=capture, find=find, box=box,
                    choose=choose, resumed_package=resumed_package, appearance_frame=appearance_frame, folder=folder)
    stage("pass")
    (out / "EDITORIAL-PASS.txt").write_text(
        "Native idle content-backed Listen and actual paused immersive player; original PNG pair and WAV bytes verified.\n",
        encoding="ascii")
    if os.environ.get("EARHAVEN_ANDROID_MOONLIT_QUEUE") == "true":
        from android_moonlit_queue import prove
        prove(out, first_title, next(t for t in TITLES if t != first_title), paused, parked=parked,
              adb=adb, sh=sh, wait=wait, click=click, find=find, appearance_frame=appearance_frame, stage=stage)
