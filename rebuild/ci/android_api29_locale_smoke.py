"""Real UI only: pre-33 local language choice on a clean API 29 AVD. Never open media."""
import hashlib
import json
import os
from pathlib import Path
import re
import struct

from android_locale_smoke import APP, EXPECTED, radio_group

CHOICES = ("zh-Hans", "zh-Hant", "en-GB", "en-US", "ja", "ko", "")
NORMAL = (540, 1440)
LARGE = (420, 1200)


def require(value, message):
    if not value:
        raise RuntimeError(message)


def check_target(serial, sh):
    """Called after checking the AVD name, before any device mutation."""
    require(serial == "emulator-5558", "Expected dedicated API 29 emulator serial")
    require(not any(name.startswith("EARHAVEN_ANDROID_") and name.endswith("_PROOF")
                    and name != "EARHAVEN_ANDROID_API29_LOCALE_PROOF" and flag == "true"
                    for name, flag in os.environ.items()), "Run the API 29 proof alone")
    for prop, expected in (("ro.build.version.sdk", b"29"), ("ro.product.cpu.abi", b"x86_64"),
                           ("ro.kernel.qemu", b"1")):
        require(sh("getprop", prop).strip() == expected, "Wrong API 29 runtime, ABI or emulator")
    require(set(EXPECTED) == set(CHOICES[:-1]), "Expected the six reviewed locale choices")


def system_locale(sh):
    # API 29 has no per-app OS locale service. Verify the effective global
    # configuration as well as the system's saved locale, never write either.
    lines = re.findall(rb"(?m)^config: ([^\r\n]+)", sh("am", "get-config"))
    require(len(lines) == 1 and re.fullmatch(rb"(?:mcc\d+-)?(?:mnc\d+-)?en-rUS-ldltr-.+-v29", lines[0]),
            "Expected an unambiguous en-US API 29 configuration")
    pref = sh("settings", "get", "system", "system_locales").strip()
    prop = sh("getprop", "persist.sys.locale").strip()
    require(pref in (b"null", b"en-US") and prop in (b"", b"en-US"), "Unexpected saved system locale")
    return pref, prop


def require_viewport(raw, expected):
    matches = re.findall(rb"(?m)^(Physical|Override) size: (\d{2,4})x(\d{2,4})[ \r]*$", raw)
    sizes = {kind: (int(width), int(height)) for kind, width, height in matches}
    require(len(matches) == len(sizes) and b"Physical" in sizes and sizes[b"Physical"] == NORMAL
            and sizes.get(b"Override", sizes[b"Physical"]) == expected,
            "API 29 physical panel or logical viewport differs from the pinned size")


def native_capture_size(raw, logical):
    require(len(raw) >= 33 and raw[:16] == b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR",
            "API 29 capture is missing a PNG header")
    width, height, depth, color, comp, filt, interlaced = struct.unpack_from(">IIBBBBB", raw, 16)
    # Android 10 surface capture may use its separately pinned physical
    # panel even when wm applies a logical override for the 2x-size proof.
    require((width, height) in (logical, NORMAL) and depth == 8 and color in (2, 6)
            and not (comp or filt or interlaced),
            f"API 29 PNG {width}x{height} depth={depth} color={color}; expected {logical} or {NORMAL}")
    return width, height


def prove_locales(out, *, sh, layout, wait, click, capture, find, box, snapshot, resumed_package, appearance_frame):
    out = Path(out)
    status = out / "api29-status.txt"
    checked = {}
    pid = None

    def mark(value):
        status.write_text(value + "\n", encoding="ascii")

    def viewport(size, scale):
        layout(*size, scale)
        require_viewport(sh("wm", "size"), size)
        density = dict(re.findall(rb"(?m)^(Physical|Override) density: (\d+)[ \r]*$", sh("wm", "density")))
        require(density.get(b"Override", density.get(b"Physical")) == b"160", "Unexpected test density")
        require(float(sh("settings", "get", "system", "font_scale")) == scale, "Unexpected font scale")

    mark("initial-empty-state")
    sh("settings", "put", "system", "screen_off_timeout", "600000")
    viewport(NORMAL, 1.0)
    before = system_locale(sh)

    def unchanged():
        require(system_locale(sh) == before, "System locale preference changed")

    def settings(tag, large=False):
        nonlocal pid
        if pid is not None:
            sh("am", "force-stop", APP)
        launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                    "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        require(b"Status: ok" in launch and b"Error:" not in launch and b"Exception" not in launch,
                "API 29 cold launch failed")
        current = sh("pidof", APP).strip()
        require(re.fullmatch(rb"[1-9]\d*", current) and current != pid, "Expected a new foreground process")
        if pid is None:
            wait(lambda n: find(n, "Open audio") and find(n, "Open MP4 video") and not find(n, "Open player"),
                 "Expected empty Listen screen without media")
        pid = current
        click(EXPECTED[tag or "en-US"][1], last=True, area=lambda b: b[1] > (900 if large else 1200))

    def visible(nodes, tag, large=False):
        _, tab, _, palette, _ = EXPECTED[tag or "en-US"]
        return (radio_group(nodes, box, tag, large) and (large or find(nodes, palette))
                and find(nodes, tab, area=lambda b: b[1] > (900 if large else 1200))
                and not any(find(nodes, row[4]) for row in EXPECTED.values()))

    def observe(name, tag, large=False):
        def matches(nodes):
            return visible(nodes, tag, large)
        unchanged()
        capture(name, matches)
        require(matches(snapshot()[1]) and resumed_package() == "earhaven" and sh("pidof", APP).strip() == pid,
                "State or process changed during capture")
        raw = (out / (name + ".png")).read_bytes()
        logical = LARGE if large else NORMAL
        require_viewport(sh("wm", "size"), logical)
        width, height = size = native_capture_size(raw, logical)
        pixel = appearance_frame(raw, dimensions=size)
        samples = [sum(pixel(x, y)) for y in range(50, height - 100, 6) for x in range(20, width - 20, 6)]
        require(max(samples) - min(samples) >= 90, "Blank settings capture")
        digest = hashlib.sha256(raw).hexdigest()
        require(digest not in checked.values(), "Repeated native settings capture")
        checked[name + ".png"] = digest
        unchanged()

    settings("")
    wait(lambda n: visible(n, ""), "Fresh system-default selection missing")
    current = ""
    for target in CHOICES:
        slug = target or "system"
        mark("select-" + slug)
        click(EXPECTED[target][0] if target else EXPECTED[current][2])
        wait(lambda n: visible(n, target), "Wrong active language before cold restart")
        unchanged()
        mark("cold-" + slug)
        settings(target)
        observe("cold-" + slug, target)
        current = target

    mark("large-system")
    viewport(LARGE, 2.0)
    settings("", large=True)
    for _ in range(12):
        _, nodes = wait(lambda n: find(n, "Settings", area=lambda b: b[1] > 900), "Large settings missing")
        if radio_group(nodes, box, "", True):
            break
        sh("input", "swipe", "16", "780", "16", "500", "650")
    else:
        raise RuntimeError("Could not expose all seven language rows at 2x")
    observe("large-system", "", True)
    mark("large-en-GB")
    click("English (UK)")
    observe("large-en-GB", "en-GB", True)
    mark("restore-system")
    click("System default")
    wait(lambda n: visible(n, "", True), "Could not restore system default at 2x")
    unchanged()

    apk = (out / "apk-sha256.txt").read_text().strip()
    require(re.fullmatch(r"[0-9a-f]{64}", apk), "APK checksum missing")
    require(len(checked) == len(CHOICES) + 2, "Incomplete native screenshot set")
    # Only finished, verified screenshots and a bounded receipt leave the runner.
    verified = out / "verified"
    verified.mkdir(exist_ok=False)
    for name, digest in checked.items():
        raw = (out / name).read_bytes()
        require(hashlib.sha256(raw).hexdigest() == digest, "Screenshot changed before handoff")
        (verified / name).write_bytes(raw)
    receipt = {"api": 29, "abi": "x86_64", "apk_sha256": apk, "cold_choices": list(CHOICES[:-1]) + ["system"],
               "system_locale": "en-US", "system_locale_unchanged": True, "large_font_scale": 2,
               "media_opened": False, "png_sha256": checked, "release_decision": "NO-GO"}
    (verified / "api29-locales.json").write_text(json.dumps(receipt, sort_keys=True) + "\n")
    mark("pass: API 29 emulator, empty-state six language choices plus System, cold persistence, "
         "unchanged system locale and 2x font bounds. Not playback, upgrade, TalkBack or hardware.")
