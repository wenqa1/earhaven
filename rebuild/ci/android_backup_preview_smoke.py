"""[android-adaptive] [android-backup-preview]: only a freshly wiped, offline emulator."""
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import sys
import tempfile
import time


def prepare(serial, apk, sh, app, folder):
    # The adaptive entry already requires the named eh-adaptive AVD and an empty install.
    flags = {k for k, v in os.environ.items() if k.startswith("EARHAVEN_ANDROID_") and v == "true"}
    if (flags != {"EARHAVEN_ANDROID_ADAPTIVE_REQUESTED", "EARHAVEN_ANDROID_BACKUP_PREVIEW_PROOF"}
            or serial != "emulator-5556" or apk.name != "app-debug.apk"
            or sh("getprop", "ro.build.version.sdk").strip() != b"35"
            or not any(sh("getprop", key).strip() == b"1" for key in ("ro.boot.qemu", "ro.kernel.qemu"))
            or sh("pm", "list", "packages", app).strip()):
        raise RuntimeError("Backup preview requires a standalone clean API 35 debug AVD")
    sh("test", "!", "-e", "/sdcard/Download/" + folder)
    sh("svc", "wifi", "disable")
    sh("cmd", "connectivity", "airplane-mode", "enable")
    if sh("settings", "get", "global", "airplane_mode_on").strip() != b"1":
        raise RuntimeError("Offline mode was not confirmed")


DEVICE = {"api": 35, "size_px": [540, 1200], "density_dpi": 160, "font_scale": 1.0}
DIALOGS = {
    "counts": ("Full backup · v11", "Custom playlists: 0", "Offline playlists: 1",
               "Favorite tracks: 1", "Your library is unchanged.", "Close"),
    "invalid": ("This file is not a valid EarHaven backup or playlist JSON.", "Close"),
}
PACKAGES = ("com.android.documentsui", "com.google.android.documentsui")
PHASES = ("before", "after_counts", "after_invalid", "back_in_library")
HEX = re.compile(r"[a-f0-9]{64}")


def samples():
    ref = "pending-local:00000000-0000-4000-8000-000000000001"
    secret = "QA_NOT_FOR_DISPLAY"
    valid = json.dumps(dict(type="earhaven-backup", schemaVersion=11, createdAt=0,
                            appVersion="fixture", prefs={}, playlists=[], localOffline={"library": {
                                "likedUrls": [ref], "playlists": [{"id": "p", "name": secret, "trackUrls": [ref]}],
                            }})).encode()
    fixtures = (("QA-C05-A.txt", valid), ("QA-C05-B.txt", b"Not JSON: QA_NOT_FOR_DISPLAY"))
    return fixtures, (secret, ref, "content://", *(f[0] for f in fixtures))


def sha(data):
    return hashlib.sha256(data).hexdigest()


def frame_receipt(kind, png, labels, package, appearance_frame):
    """Recheck actual PNG integrity and in-bounds ink under the exact UIAutomator labels, not OCR."""
    if package not in PACKAGES or [r["label"] for r in labels] != list(DIALOGS[kind]):
        raise RuntimeError("Unexpected picker or result labels")
    rgb = appearance_frame(png)
    ranges, bottom = [], 45
    for row in labels:
        x, y, r, b = row["bounds"]
        if (set(row) != {"label", "bounds"} or any(type(i) is not int for i in (x, y, r, b))
                or not (20 <= x < r <= 520 and bottom <= y < b <= 1155
                        and r - x >= 25 and 11 <= b - y <= 140)):
            raise RuntimeError("Invalid, overlapping or clipped dialog row")
        pixels = [sum(rgb(i, j)) // 3 for j in range(y, b) for i in range(x, r)]
        if max(pixels) - min(pixels) < 32:
            raise RuntimeError("Missing visible ink in a result row")
        ranges.append(max(pixels) - min(pixels))
        bottom = b
    return {"sha256": sha(png), "labels": labels, "row_ranges": ranges,
            "picker": package, "media_store_mime": "text/plain"}


def encode(info):
    return (json.dumps(info, sort_keys=True, indent=2, allow_nan=False) + "\n").encode("ascii")


def manifest(files):
    return "".join(f"{sha(data)}  {name}\n" for name, data in sorted(files.items())).encode("ascii")


def prove(wav_hashes, out, *, app, fixture, adb, sh, wait, click, find, snapshot, choose, resumed_package,
          appearance_frame):
    if (sh("wm", "size").split()[-1] != b"540x1200" or sh("wm", "density").split()[-1] != b"160"
            or float(sh("settings", "get", "system", "font_scale")) != 1.0):
        raise RuntimeError("Unexpected display configuration")
    fixtures, markers = samples()
    hashes = dict(wav_hashes)
    folder = "Download/" + fixture + "/"
    with tempfile.TemporaryDirectory() as tmp:
        for name, data in fixtures:
            local = Path(tmp) / name
            local.write_bytes(data)
            remote = "/sdcard/" + folder + name
            adb("push", str(local), remote)
            hashes[remote] = hashlib.sha256(data).hexdigest()
            sh("am", "broadcast", "--user", "current", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
               "-d", "file:///storage/emulated/0/" + folder + name)
            # Verify the indexed type for this exact public file only; don't infer it from the suffix.
            where = shlex.quote(f"_display_name='{name}' AND relative_path='{folder}'")
            for _ in range(12):
                row = sh("content", "query", "--uri", "content://media/external/file",
                         "--projection", "mime_type", "--where", where)
                if re.fullmatch(rb"Row:\s*0\s+mime_type=text/plain", row.strip()):
                    break
                time.sleep(.5)
            else:
                raise RuntimeError("Synthetic text/plain index entry not confirmed")

    def signature():
        # Only the dedicated test install. No XML, filenames, URIs, timestamps or audio are exported.
        stats = []
        for path, digest in hashes.items():
            if sh("sha256sum", path).decode().split()[0] != digest:
                raise RuntimeError("Preview input or original WAV changed")
            stats.append(sh("stat", "-c", "%i:%s:%Y", path).strip())
        catalog = "shared_prefs/local-library.xml"
        digest = sh("run-as", app, "sha256sum", catalog).split()[0].decode("ascii")
        stats.append(sh("run-as", app, "stat", "-c", "%i:%s:%Y", catalog).strip())
        if (not HEX.fullmatch(digest) or any(not re.fullmatch(rb"\d+:[1-9]\d*:\d+", s) for s in stats)
                or b"local-playlists.xml" in sh("run-as", app, "ls", "shared_prefs").split()):
            raise RuntimeError("Expected intact test files and no playlist store")
        return {"sources": list(hashes.values()), "catalog": digest, "stat_digest": sha(b"\n".join(stats))}

    def library(n):
        return (all(find(n, t) for t in ("Search library", "QA-Tide-A", "QA-Tide-B"))
                and not any(find(n, t) for t in ("Pause", "Open player", "Minimize to library")))

    wait(library, "Two idle tracks required before backup preview")
    states = {"before": signature()}
    click("Settings", last=True)
    wait(lambda n: find(n, "Theme style"), "Settings did not open")
    for _ in range(10):
        if find(snapshot()[1], "Choose JSON file", area=lambda b: b[3] < 1090):
            break
        sh("input", "swipe", "35", "970", "35", "170", "480")
        time.sleep(.45)
    else:
        raise RuntimeError("Backup preview not reachable through Settings")

    files, frames = {}, {}
    for kind, (name, _) in zip(DIALOGS, fixtures, strict=True):
        package = choose(name, preview=True)

        def result(nodes):
            return (all(len(find(nodes, s)) == 1 for s in DIALOGS[kind])
                    and not any(find(nodes, s) for other in DIALOGS if other != kind for s in DIALOGS[other][:-1])
                    and resumed_package() == "earhaven")

        raw, nodes = wait(result, "Wrong or stale backup preview result")
        if any(token.encode() in raw for token in markers):
            raise RuntimeError("Anonymous preview exposed a fixture field")
        labels = [{"label": s, "bounds": list(find(nodes, s)[0])} for s in DIALOGS[kind]]
        png = adb("exec-out", "screencap", "-p")
        frames[kind] = frame_receipt(kind, png, labels, package, appearance_frame)
        files[kind + ".png"] = png
        click("Close")
        wait(lambda n: find(n, "Choose JSON file") and not find(n, "Close"), "Preview did not close")
        states["after_" + kind] = signature()
        if states["after_" + kind] != states["before"]:
            raise RuntimeError("Catalog or source file changed after preview")
    click("Library", last=True)
    wait(library, "Preview did not preserve the idle library")
    states["back_in_library"] = signature()
    if states["back_in_library"] != states["before"]:
        raise RuntimeError("Catalog or source file changed on return")
    apk = (out / "apk-sha256.txt").read_text(encoding="ascii").strip()
    files["observations.json"] = encode({"device": DEVICE, "apk_sha256": apk, "frames": frames, "states": states})
    payload = out / "backup-preview"
    payload.mkdir()
    for name, data in files.items():
        (payload / name).write_bytes(data)
    (payload / "proof.sha256").write_bytes(manifest(files))


def verify(payload, apk, appearance_frame):
    """Success-only evidence: no raw tree, log, app state, media or document-picker capture."""
    limits = {"counts.png": 6 << 20, "invalid.png": 6 << 20, "observations.json": 32768, "proof.sha256": 512}
    if (not HEX.fullmatch(apk) or payload.is_symlink() or {p.name for p in payload.iterdir()} != set(limits)
            or any(p.is_symlink() or not p.is_file() or not 0 < p.stat().st_size <= limits[p.name]
                   for p in payload.iterdir())):
        raise RuntimeError("Unexpected backup preview payload or APK hash")
    files = {p.name: p.read_bytes() for p in payload.iterdir()}
    proof = files.pop("proof.sha256")
    if proof != manifest(files) or files["counts.png"] == files["invalid.png"]:
        raise RuntimeError("Mismatched backup proof hashes or duplicate frames")
    info = json.loads(files["observations.json"].decode("ascii"))
    baseline = info["states"]["before"]
    digests = baseline["sources"]
    if (set(baseline) != {"catalog", "stat_digest", "sources"} or len(digests) != 4 or len(set(digests)) != 4
            or not all(HEX.fullmatch(s) for s in (baseline["catalog"], baseline["stat_digest"], *digests))
            or digests[2:] != [sha(data) for _, data in samples()[0]]):
        raise RuntimeError("Missing source or catalog digest")
    frames = {}
    for kind in DIALOGS:
        record = info["frames"][kind]
        frames[kind] = frame_receipt(kind, files[kind + ".png"], record["labels"], record["picker"], appearance_frame)
    expected = {"device": DEVICE, "apk_sha256": apk, "frames": frames, "states": {p: baseline for p in PHASES}}
    if files["observations.json"] != encode(expected):
        raise RuntimeError("Unexpected evidence fields, file state change or inconsistent result receipt")


if __name__ == "__main__":
    from android_adaptive_smoke import appearance_frame

    if len(sys.argv) != 3:
        raise SystemExit("usage: android_backup_preview_smoke.py payload-dir expected-apk-sha256")
    verify(Path(sys.argv[1]), sys.argv[2], appearance_frame)
