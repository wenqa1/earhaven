#!/usr/bin/env python3
"""Read-only UI observation of the real folder picker, only on a disposable CI AVD."""
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import time

ROOT = Path(__file__).resolve().parents[3]
BASE = ROOT / ".github/qa/android-queue-large/probe.py"
PROBE_SHA = "bbafb7d96ec92637f73bc2d6fd2d31fccef3b4ea"
OUTPUT = "eh-tree-observer"
OFFSETS = (0, 1, 6, 20)
LABELS = {
    "open_from": ("Open from",),
    "show_roots": ("Show roots",),
    "hide_roots": ("Hide roots",),
    "more": ("More options",),
    "documents": ("Documents",),
    "use_folder": ("Use this folder", "USE THIS FOLDER"),
}
STAGES = frozenset({
    "isolated-target", "offline-target", "preinstall-locale", "preinstall-font-2x", "preinstall-font-1x",
    "install", "fixtures", "launch", "grant-before", "library", "add-menu", "tree-chooser", "tree-foreground",
    "device-name", "observe", "close-picker", "session-unchanged", "observed",
} | {"installed-" + token for token in (
    "system-locale", "locale-setting", "locale-property", "app-locale", "host-apk", "package-path", "installed-apk",
)})


def require(ok):
    if not ok:
        raise RuntimeError("Folder observer gate did not match")


def load_probe():
    require(subprocess.check_output(["git", "hash-object", str(BASE)]).strip() == PROBE_SHA.encode())
    spec = importlib.util.spec_from_file_location("reviewed_queue_probe", BASE)
    require(spec is not None and spec.loader is not None)
    probe = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(probe)
    return probe


def name_class(raw):
    """Return classification and a lookup key held only in memory."""
    if len(raw) > 256:
        return "out-of-bounds", None
    try:
        value = raw.decode("utf-8").strip()
    except UnicodeDecodeError:
        return "invalid-utf8", None
    if value in ("", "null"):
        return "fallback", "Internal storage"
    if re.fullmatch(r"[A-Za-z0-9 ._()+-]{1,70}", value):
        return "accepted", value
    if len(value) > 70 or any(ord(c) < 32 or ord(c) == 127 for c in value):
        return "out-of-bounds", None
    return "rejected-ascii" if value.isascii() else "nonascii", value


def observed_nodes(nodes, package, storage, probe):
    """Classify only known controls; neither return nor retain arbitrary strings."""
    allowed = {**LABELS, "storage_name": (storage,) if storage is not None else ()}
    # Same semantics queried by the failing readiness expression (including offscreen
    # nodes), plus visible-text and visible-content-desc counts for actual selectors.
    provider = [n for n in nodes if n.get("package") == package]
    result = {}
    for key, variants in allowed.items():
        all_matches = [n for n in provider if
                       (n.get("text") in variants or n.get("content-desc") in variants)]
        visible = [n for n in all_matches if probe.box(n)]
        result[key] = {
            "total": min(3, len(all_matches)),
            "text": min(3, sum(n.get("text") in variants for n in visible)),
            "description": min(3, sum(n.get("content-desc") in variants for n in visible)),
        }
    # Observe whether the old exact matcher had shown a usable button or just its text.
    result["target"] = {
        label: int(probe.ui_target(nodes, package, word) is not None)
        for label, word in (("show_roots", "Show roots"), ("documents", "Documents"),
                            ("use_folder", "Use this folder"), ("storage_name", storage))
        if word is not None
    }
    result["target"].setdefault("storage_name", 0)
    return result


def summarize(device_name, samples):
    seen = [bool(row["open_from"]["total"] or row["show_roots"]["total"]) for row in samples]
    if device_name == "command-error":
        cause = "name-query-failed"
    elif device_name not in ("accepted", "fallback"):
        cause = "old-name-gate-would-fail"
    elif not any(seen):
        cause = "old-navigation-labels-not-seen"
    elif not seen[0] and any(seen[1:]):
        cause = "old-navigation-labels-appeared-later"
    else:
        cause = "old-gates-present-in-observer"
    return {"classification": cause, "old_navigation_labels_seen": seen,
            "last_two_agree": samples[-1] == samples[-2]}


def main(out, mark, probe):
    mark("isolated-target")
    receipt = probe.receipt_identity(os.environ)
    run, attempt = receipt["run"], receipt["attempt"]
    require(subprocess.check_output(["git", "rev-parse", "HEAD"]).strip() == receipt["commit"].encode())
    require(probe.adb("emu", "avd", "name").splitlines()[0].strip() == f"eh-tree35-{run}-{attempt}".encode())
    for key, value in (("ro.build.version.sdk", b"35"), ("ro.product.cpu.abi", b"x86_64"),
                       ("sys.boot_completed", b"1")):
        require(probe.sh("getprop", key).strip() == value)
    require(any(probe.sh("getprop", key).strip() == b"1" for key in ("ro.boot.qemu", "ro.kernel.qemu")))
    require(not probe.sh("pm", "list", "packages", probe.APP).strip())
    initial_locale = probe.locale()
    mark("offline-target")
    probe.sh("cmd", "connectivity", "airplane-mode", "enable")
    probe.sh("svc", "wifi", "disable")
    probe.sh("svc", "data", "disable")
    probe.sh("input", "keyevent", "82")
    probe.sh("settings", "put", "system", "screen_off_timeout", "600000")
    baseline, initialized = probe.calibrated_locale(mark, initial_locale)
    mark("install")
    probe.config(*probe.FIRST)
    digest = probe.sha(probe.APK.read_bytes())
    require(b"Success" in probe.adb("install", "-t", str(probe.APK), timeout=90))
    probe.verify_install(mark, "installed", baseline, digest)
    folder = f"EH-Queue-{run}-{attempt}"
    path = "/sdcard/Documents/" + folder
    mark("fixtures")
    media = probe.write_samples(path)
    probe.verify_samples(path, media)
    mark("launch")
    pid = probe.launch()
    mark("grant-before")
    require(probe.sh("am", "get-current-user").strip() == b"0")
    probe.tree_permission(folder, "absent")
    mark("library")
    probe.tap(probe.read(lambda n: "Library" in probe.labels(n)), "Library", bottom=True)
    mark("add-menu")
    probe.click(probe.stable_tap(probe.APP, "Add audio", lambda n: not probe.labels(n) & probe.NO_AUTOPLAY
                                and "No audio added yet" in probe.labels(n)))
    mark("tree-chooser")
    probe.click(probe.stable_tap(probe.APP, "Choose folder"))

    def active(package):
        return probe.rooted_tree_invocation(probe.sh("dumpsys", "activity", "activities"), package)

    mark("tree-foreground")
    first = probe.read(lambda n: sum(bool(probe.labels(n, p)) for p in probe.DOCS) == 1)
    package, = [p for p in probe.DOCS if probe.labels(first, p)]
    require(active(package))
    mark("device-name")
    try:
        name_state, storage = name_class(probe.sh("settings", "get", "global", "device_name"))
    except (OSError, subprocess.SubprocessError):
        name_state, storage = "command-error", None
    mark("observe")
    samples, elapsed = [], []
    start = time.monotonic()
    for offset in OFFSETS:
        time.sleep(max(0, start + offset - time.monotonic()))
        require(active(package))
        nodes = probe.read(lambda n: bool(probe.labels(n, package)) and
                           not any(probe.labels(n, p) for p in probe.DOCS - {package}), seconds=7)
        require(active(package))
        samples.append(observed_nodes(nodes, package, storage, probe))
        elapsed.append(round(1000 * (time.monotonic() - start)))
    require(all(0 <= stamp <= 120_000 for stamp in elapsed) and elapsed == sorted(elapsed))
    del first, nodes, storage
    # Do not tap roots, folders, the system confirmation or media. Back once
    # only after identifying the test-owned still-active picker. Host cleanup
    # deletes the disposable AVD even if any check above failed.
    mark("close-picker")
    require(active(package))
    probe.sh("input", "keyevent", "4")
    probe.read(lambda n: not any(probe.labels(n, p) for p in probe.DOCS)
               and {"No audio added yet", "Add audio"} <= probe.labels(n)
               and not probe.labels(n) & (probe.NO_AUTOPLAY | {"Import results", "Review folder import"}))
    mark("session-unchanged")
    probe.foreground(probe.APP)
    require(probe.process_pid(lambda *args: probe.adb("shell", *args, timeout=3)) == pid)
    probe.tree_permission(folder, "absent")
    probe.verify_samples(path, media)
    probe.config(*probe.FIRST)
    require(probe.locale() == baseline and probe.sha(probe.APK.read_bytes()) == digest)
    probe.check_override(probe.sh, "")
    receipt.update({"api": 35, "abi": "x86_64", "px": [540, 1200], "density": 160, "font_scale": 1.0,
                    "picker": "google" if package == "com.google.android.documentsui" else "aosp",
                    "scope": "observe-only/OPEN_DOCUMENT_TREE/synthetic-fixtures/no-grant",
                    "device_name_class": name_state, "requested_offsets_seconds": OFFSETS, "read_elapsed_ms": elapsed,
                    "locale_materialized_before_install": initialized, "frames": samples,
                    "analysis": summarize(name_state, samples), "picker_closed_with_back": True,
                    "source_hashes_unchanged": True, "grant_unchanged": True})
    encoded = json.dumps(receipt, sort_keys=True, separators=(",", ":")) + "\n"
    require(len(encoded) <= 4096)
    (out / "observation.json").write_text(encoded, encoding="ascii")
    mark("observed")


if __name__ == "__main__":
    out = Path(os.environ["RUNNER_TEMP"]) / OUTPUT

    def stamp(stage):
        require(stage in STAGES)
        (out / "stage.txt").write_text(stage + "\n", encoding="ascii")

    try:
        main(out, stamp, load_probe())
    except Exception:
        raise SystemExit("Folder picker observation incomplete; fixed stage only") from None
