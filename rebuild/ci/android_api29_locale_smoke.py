"""Real UI only: pre-33 local language choice on a clean API 29 AVD. Never open media."""
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import time

from android_locale_smoke import APP, EXPECTED, radio_group

CHOICES = ("zh-Hans", "zh-Hant", "en-GB", "en-US", "ja", "ko", "")
NORMAL = (540, 1440)
LARGE = (420, 1200)
PID = rb"[1-9][0-9]{0,9}"
PACKAGE = re.escape(APP.encode("ascii"))
PID_WINDOW = 8.0
PID_INTERVAL = 0.35
FONT_CALIBRATION_WINDOW = 8.0
PREINSTALL_PHASES = {"preinstall-locale-check", "preinstall-font-2x", "preinstall-font-1x"}
NO_CRASH = "no-app-crash-observed"
UNAVAILABLE = "diagnostic-unavailable"
PHASES = PREINSTALL_PHASES | {"initial-empty-state", "large-system", "large-en-GB", "restore-system"} | {
    f"{operation}-{tag or 'system'}" for operation in ("select", "cold") for tag in CHOICES
}
FAILURES = {
    "process-probe-error", "invalid-process-response", "unexpected-process-before-launch",
    "stale-process-after-launch", "force-stop-timeout", "process-missing",
    "launcher-command-error", "launcher-not-confirmed", "force-stop-command-error",
    "crash-buffer-unavailable", "crash-check", "ui-or-evidence-failed",
    "locale-effective-not-en-us", "locale-system-setting-invalid", "locale-property-invalid",
    "locale-system-setting-changed", "locale-property-changed", "locale-both-stores-changed",
    "preinstall-app-present", "preinstall-font-unrecognized", "preinstall-font-start-not-1x",
    "preinstall-font-not-settled", "preinstall-locale-setting-not-materialized", "preinstall-probe-error",
}
SHORT_CLASSES = {
    b"java.lang." + name: name.decode("ascii") for name in (
        b"IllegalStateException", b"IllegalArgumentException", b"SecurityException",
        b"NullPointerException", b"RuntimeException", b"ClassNotFoundException",
        b"NoClassDefFoundError", b"NoSuchMethodError", b"NoSuchFieldError", b"VerifyError",
        b"ExceptionInInitializerError", b"IncompatibleClassChangeError", b"LinkageError",
        b"UnsatisfiedLinkError", b"OutOfMemoryError",
    )
} | {
    b"android.content.res.Resources$NotFoundException": "ResourcesNotFoundException",
    b"android.view.InflateException": "InflateException",
}
BRIEF = re.compile(rb"([VDIWEFS])/([^()\r\n]{1,128})\(\s*(" + PID + rb")\): (.*)")
JAVA_HEADER = re.compile(rb"Process: ([\w.:]+), PID: (" + PID + rb")")
JAVA_CLASS = re.compile(rb"\s*(?:Caused by: )?([\w.$]{1,128})(?::|$)")
NATIVE_HEADER = re.compile(rb"pid: " + PID + rb", tid: " + PID +
                           rb", name: [^\r\n]{1,192}  >>> " + PACKAGE + rb" <<<")
CRASH_CODES = {NO_CRASH, UNAVAILABLE, "app-java-crash", "app-native-crash"}


class ProbeFailure(RuntimeError):
    def __init__(self, code, crash=None):
        self.code = code if code in FAILURES else "ui-or-evidence-failed"
        self.crash = crash
        super().__init__(self.code)


def process_pid(probe):
    try:
        raw = probe("pidof", APP)
    except subprocess.CalledProcessError as exc:
        if exc.returncode == 1 and exc.output == b"":
            return None  # Android toybox: no matching process; not a transport error.
        raise ProbeFailure("process-probe-error") from None
    except (OSError, subprocess.TimeoutExpired):
        raise ProbeFailure("process-probe-error") from None
    pid = raw.strip()
    if not re.fullmatch(PID, pid):
        raise ProbeFailure("invalid-process-response")
    return pid


def wait_pid(probe, previous, *, stopped=False):
    # The short per-ADB-call timeout and monotonic polling window are independent.
    end = time.monotonic() + PID_WINDOW
    delayed = False
    while True:
        current = process_pid(probe)
        if stopped:
            if current is None:
                return None, delayed
            if current != previous:
                raise ProbeFailure("unexpected-process-before-launch")
        elif current is not None:
            if current == previous:
                raise ProbeFailure("stale-process-after-launch")
            return current, delayed
        else:
            delayed = True
        remaining = end - time.monotonic()
        if remaining <= 0:
            raise ProbeFailure("force-stop-timeout" if stopped else "process-missing")
        time.sleep(min(PID_INTERVAL, remaining))


def crash_summary(probe):
    """Confine receipt data to exact app crash headers and fixed class names."""
    try:
        raw = probe("logcat", "-b", "crash", "-d", "-t", "96", "-v", "brief")
    except (OSError, subprocess.SubprocessError):
        return UNAVAILABLE, None
    if len(raw) > 128 * 1024:
        return UNAVAILABLE, None
    lines = raw.splitlines()
    own_pids = set()
    java = native = malformed = False
    java_class = None
    for line in lines:
        if line in (b"", b"--------- beginning of crash", b"--------- switch to crash"):
            continue
        row = BRIEF.fullmatch(line)
        if row is None:
            malformed = True
            continue
        level, tag, pid, payload = row.groups()
        if level == b"E" and tag == b"AndroidRuntime":
            header = JAVA_HEADER.fullmatch(payload)
            if header:
                own_pids.discard(pid)
                if header[1] == APP.encode("ascii"):
                    if header[2] != pid:
                        malformed = True
                    else:
                        java = True
                        own_pids.add(pid)
            elif payload.startswith(b"FATAL EXCEPTION:"):
                own_pids.discard(pid)
            elif pid in own_pids:
                match = JAVA_CLASS.match(payload)
                if match and match[1] in SHORT_CLASSES:
                    java_class = SHORT_CLASSES[match[1]]
        elif level in (b"E", b"F") and tag.strip() == b"DEBUG":
            native |= bool(NATIVE_HEADER.fullmatch(payload) or payload == b"Cmdline: " + APP.encode("ascii"))
    if native:
        return "app-native-crash", None
    if java:
        return "app-java-crash", java_class
    # A saturated tail may have discarded the package/PID header; it is not proof of no crash.
    return (UNAVAILABLE if malformed or len(lines) >= 96 else NO_CRASH), None


def failure_status(phase, code, crash):
    stage = phase if phase in PHASES else "unknown-phase"
    safe_code = code if code in FAILURES else "ui-or-evidence-failed"
    marker, java_class = crash
    safe_marker = marker if marker in CRASH_CODES else UNAVAILABLE
    result = f"{stage}\nfailure={safe_code}\ncrash={safe_marker}\n"
    if safe_marker == "app-java-crash" and java_class in SHORT_CLASSES.values():
        result += f"exception={java_class}\n"
    return result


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
    if len(lines) != 1 or not re.fullmatch(rb"(?:mcc\d+-)?(?:mnc\d+-)?en-rUS-ldltr-.+-v29", lines[0]):
        raise ProbeFailure("locale-effective-not-en-us")
    pref = sh("settings", "get", "system", "system_locales").strip()
    prop = sh("getprop", "persist.sys.locale").strip()
    if pref not in (b"null", b"en-US"):
        raise ProbeFailure("locale-system-setting-invalid")
    if prop not in (b"", b"en-US"):
        raise ProbeFailure("locale-property-invalid")
    return pref, prop


def check_locale_unchanged(expected, observed):
    if expected[0] != observed[0]:
        raise ProbeFailure("locale-system-setting-changed" if expected[1] == observed[1]
                           else "locale-both-stores-changed")
    if expected[1] != observed[1]:
        raise ProbeFailure("locale-property-changed")


def effective_font_scale(probe):
    # API 29 ActivityTaskManager dumps its actual system-wide Configuration here,
    # not in "dumpsys activity settings" (AMS constants only) or am get-config.
    raw = probe("dumpsys", "activity", "processes")
    matches = re.findall(rb"(?m)^[ \t]*mGlobalConfiguration:[ \t]+\{([0-9]+\.[0-9]+)(?=[ \t}])", raw)
    if len(matches) != 1 or matches[0] not in (b"1.0", b"2.0"):
        raise ProbeFailure("preinstall-font-unrecognized")
    return matches[0]


def wait_calibrated_font(probe, expected):
    end = time.monotonic() + FONT_CALIBRATION_WINDOW
    previous = None
    while True:
        actual = system_locale(probe)
        live_font = effective_font_scale(probe)
        saved_font = probe("settings", "get", "system", "font_scale").strip()
        ready = actual[0] == b"en-US" and live_font == saved_font == expected
        # Two consecutive matching samples cover the asynchronous framework write.
        if ready and previous == actual:
            return actual
        previous = actual if ready else None
        remaining = end - time.monotonic()
        if remaining <= 0:
            raise ProbeFailure("preinstall-locale-setting-not-materialized" if actual[0] != b"en-US"
                               else "preinstall-font-not-settled")
        time.sleep(min(PID_INTERVAL, remaining))


def calibrate_locale_before_install(out, probe):
    """Initialize normal AOSP persistence without writing either locale key."""
    status = Path(out) / "api29-status.txt"
    phase = "preinstall-locale-check"

    def require_absent():
        if probe("pm", "list", "packages", APP).strip() or process_pid(probe) is not None:
            raise ProbeFailure("preinstall-app-present")

    try:
        status.write_text(phase + "\n", encoding="ascii")
        require_absent()
        original = system_locale(probe)
        if effective_font_scale(probe) != b"1.0":
            raise ProbeFailure("preinstall-font-start-not-1x")
        # Android 10's FONT_SCALE observer calls updatePersistentConfiguration,
        # which asynchronously persists the current locale tags as well as font.
        # Exercise it with the app ABSENT; never accommodate any later changes.
        phase = "preinstall-font-2x"
        status.write_text(phase + "\n", encoding="ascii")
        probe("settings", "put", "system", "font_scale", "2.0")
        two_x = wait_calibrated_font(probe, b"2.0")
        require_absent()
        if original[1] == b"en-US" and two_x[1] != b"en-US":
            raise ProbeFailure("locale-property-changed")
        phase = "preinstall-font-1x"
        status.write_text(phase + "\n", encoding="ascii")
        probe("settings", "put", "system", "font_scale", "1.0")
        one_x = wait_calibrated_font(probe, b"1.0")
        check_locale_unchanged(two_x, one_x)
        require_absent()
        status.write_text("preinstall-locale-ready\n", encoding="ascii")
        return original, one_x
    except (OSError, subprocess.SubprocessError, ProbeFailure) as error:
        code = error.code if isinstance(error, ProbeFailure) else "preinstall-probe-error"
        message = f"{phase}\nfailure={code}\n"
        status.write_text(message, encoding="ascii")
        raise RuntimeError("API 29 proof: " + "; ".join(message.splitlines())) from None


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


def prove_locales(out, *, calibration, sh, probe, layout, wait, click, capture, find, box, snapshot,
                  resumed_package, appearance_frame):
    out = Path(out)
    status = out / "api29-status.txt"
    phase = "initial-empty-state"

    def mark(value):
        nonlocal phase
        require(value in PHASES, "Unknown API 29 phase")
        phase = value
        status.write_text(phase + "\n", encoding="ascii")

    ready = False
    mark(phase)
    try:
        # Shared driver already proved this exact AVD, API, ABI, and clean app install.
        # Neither the physical device nor the normal API 35 suite enters this lane.
        try:
            cleared = probe("logcat", "-b", "crash", "-c")
        except (OSError, subprocess.SubprocessError):
            raise ProbeFailure("crash-buffer-unavailable") from None
        if cleared.strip():
            raise ProbeFailure("crash-buffer-unavailable")
        ready = True
        _prove_locales(out, calibration=calibration, sh=sh, probe=probe, layout=layout, wait=wait, click=click,
                       capture=capture, find=find, box=box, snapshot=snapshot, resumed_package=resumed_package,
                       appearance_frame=appearance_frame, mark=mark)
    except Exception as error:
        code = error.code if isinstance(error, ProbeFailure) else "ui-or-evidence-failed"
        cached = error.crash if isinstance(error, ProbeFailure) else None
        crash = cached if cached else (crash_summary(probe) if ready else (UNAVAILABLE, None))
        diagnostic = failure_status(phase, code, crash)
        status.write_text(diagnostic, encoding="ascii")
        if isinstance(error, ProbeFailure) or crash[0] != NO_CRASH:
            raise RuntimeError("API 29 proof: " + "; ".join(diagnostic.splitlines())) from None
        raise


def _prove_locales(out, *, calibration, sh, probe, layout, wait, click, capture, find, box, snapshot,
                   resumed_package, appearance_frame, mark):
    checked = {}
    delayed_phases = []
    pid = None

    def crash_free():
        summary = crash_summary(probe)
        if summary[0] != NO_CRASH:
            raise ProbeFailure("crash-check", summary)

    def viewport(size, scale):
        layout(*size, scale)
        require_viewport(sh("wm", "size"), size)
        density = dict(re.findall(rb"(?m)^(Physical|Override) density: (\d+)[ \r]*$", sh("wm", "density")))
        require(density.get(b"Override", density.get(b"Physical")) == b"160", "Unexpected test density")
        require(float(sh("settings", "get", "system", "font_scale")) == scale, "Unexpected font scale")

    original, baseline = calibration

    def unchanged():
        check_locale_unchanged(baseline, system_locale(sh))

    unchanged()  # Compare to the pre-install baseline, not a new post-install read.
    sh("settings", "put", "system", "screen_off_timeout", "600000")
    viewport(NORMAL, 1.0)
    unchanged()

    def settings(tag, large=False):
        nonlocal pid
        crash_free()
        if pid is not None:
            try:
                sh("am", "force-stop", APP)
            except (OSError, subprocess.SubprocessError):
                raise ProbeFailure("force-stop-command-error") from None
            wait_pid(probe, pid, stopped=True)
        elif process_pid(probe) is not None:
            raise ProbeFailure("unexpected-process-before-launch")
        try:
            launch = sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                        "android.intent.category.LAUNCHER", "-n", APP + "/.MainActivity")
        except (OSError, subprocess.SubprocessError):
            raise ProbeFailure("launcher-command-error") from None
        if re.findall(rb"(?m)^Status: ([^\r\n]+)\r?$", launch) != [b"ok"] or re.search(
                rb"Error:|Exception", launch):
            raise ProbeFailure("launcher-not-confirmed")
        # Status only reflects WaitResult.timeout; still require a separate new, live process.
        current, delayed = wait_pid(probe, pid)
        if delayed:
            delayed_phases.append("large-system" if large else "initial-empty-state" if pid is None
                                  else "cold-" + (tag or "system"))
        crash_free()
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
        require(matches(snapshot()[1]) and resumed_package() == "earhaven" and process_pid(probe) == pid,
                "State or process changed during capture")
        crash_free()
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
    unchanged()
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

    crash_free()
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
               "media_opened": False, "png_sha256": checked, "release_decision": "NO-GO",
               "cold_launch_pid_delayed": delayed_phases,
               "preinstall_font_cycle": [2, 1],
               "preinstall_setting_materialized": original[0] == b"null" and baseline[0] == b"en-US",
               "preinstall_property_materialized": original[1] == b"" and baseline[1] == b"en-US"}
    (verified / "api29-locales.json").write_text(json.dumps(receipt, sort_keys=True) + "\n")
    (out / "api29-status.txt").write_text(
        "pass: API 29 emulator, empty-state six language choices plus System, cold persistence, "
        "unchanged system locale and 2x font bounds. Not playback, upgrade, TalkBack or hardware.\n",
        encoding="ascii",
    )
