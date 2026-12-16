"""Optional native specimen proof; preserve the established 18.5 and 26.5 theme lanes."""
import hashlib
import json
import os
from pathlib import Path
import re

import run_theme_test_18 as legacy
from run_theme_test import CASE, SUITE, require

QA = Path(__file__).resolve().parent
TREE = "0b33a8ed71e365cdaceddec2640ac5ad9a576d94"
MARKER = "[ios-theme-swatch-18]"
LEGACY_SHA = "dab46a170c0506bd252fc2f508e3cc87499ce8d1f07fabefeff04e48408e8426"
STATES = (
    ("swatch-regular", 'try await page.checkGlass("after-grid", on: true, frost: "60%", edge: "45%")'),
    ("swatch-clear", 'try await page.checkGlass("after-frost", on: true, frost: "0%", edge: "45%")'),
    ("swatch-rim", 'try await page.checkGlass("after-edge", on: true, frost: "0%", edge: "100%")'),
    ("swatch-solid", 'try await page.checkGlass("after-off", on: false, frost: "0%", edge: "100%")'),
)
TRACE = "aa72f8e063a33d60f9a24387d6497b6f4d8b5703a7584bbb1b4ccbafe326cc16"
BASE_TRACE = legacy.TRACED_HASH
LEGACY_TRACE = legacy.trace_test
LEGACY_VERIFY = legacy.verify_result
RECEIPT = {}
IMAGES = {}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def unique_pairs(pairs):
    require(len(pairs) == len(dict(pairs)))
    return dict(pairs)


def file_bytes(path, limit):
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= limit)
    return path.read_bytes()


def instrument(work):
    # The historical runner verifies its template plus the traced test first.
    current = legacy.TRACED_HASH
    try:
        legacy.TRACED_HASH = BASE_TRACE
        LEGACY_TRACE(work)
    finally:
        legacy.TRACED_HASH = current
    path = work / "QA" / legacy.theme.SOURCE
    test = path.read_text(encoding="utf-8")
    for name, anchor in STATES:
        require(test.count(anchor) == 1)
        test = test.replace(anchor, anchor + f'\n        try attachSwatch("{name}", page: page, test: self)')
    from_test = (test + "\n").encode() + file_bytes(QA / "SwatchAttachment.swift", 4096)
    require(sha(from_test) == TRACE)
    path.write_bytes(from_test)


def do_export(bundle, device):
    counts = LEGACY_VERIFY(bundle, device)

    def node_name(node):
        if node["nodeType"] == "Test Case":
            yield node["nodeIdentifier"]
        for child in node.get("children", ()):
            yield from node_name(child)

    raw = legacy.intel.output("xcrun", "xcresulttool", "get", "test-results", "tests", "--path",
                              str(bundle), timeout=20).encode()
    require(len(raw) <= 128 * 1024)
    nodes = json.loads(raw, object_pairs_hook=unique_pairs)["testNodes"]
    identifier, = [n for node in nodes for n in node_name(node)]
    case_spellings = (CASE, SUITE + "/" + CASE, SUITE + "." + CASE)
    require(identifier.removesuffix("()") in case_spellings)
    export = bundle.parent / "swatch-attachments"
    export.mkdir()
    legacy.intel.output("xcrun", "xcresulttool", "export", "attachments", "--test-id", identifier,
                        "--path", str(bundle), "--output-path", str(export), timeout=45)
    manifest, = json.loads(file_bytes(export / "manifest.json", 256 * 1024), object_pairs_hook=unique_pairs)
    manifest_case = manifest["testIdentifier"].removesuffix("()")
    require(manifest_case in case_spellings)
    entries = manifest["attachments"]
    require(len(entries) == 2 * len(STATES) and len({a["exportedFileName"] for a in entries}) == len(entries))
    for name, _ in STATES:
        def select(stem, ext):
            tail = r"(?:_\d+_" + legacy.intel.UUID + r")?"
            pattern = re.escape(stem) + tail + fr"(?:\.{ext})?"
            row, = [a for a in entries if re.fullmatch(pattern, a.get("suggestedHumanReadableName", ""))]
            filename = row["exportedFileName"]
            require(row["isAssociatedWithFailure"] is False and
                    (not row.get("deviceId") or row["deviceId"].upper() == device) and
                    re.fullmatch(fr"[a-zA-Z0-9_.-]{{1,160}}\.{ext}", filename))
            return export / filename

        file = select(name, "png")
        raw = file_bytes(file, 6 * 1024 * 1024)
        png, _ = legacy.intel.allowed_png(export, manifest_case, name, device)
        require(file == png)
        roi = json.loads(file_bytes(select(name + "-anchor", "json"), 128))
        require(isinstance(roi, list) and len(roi) == 4 and all(type(v) is int for v in roi))
        x, y, w, h = roi
        require(90 <= x < x+w <= 1230 and 300 <= y < y+h <= 2510 and w >= 420 and h == 54)
        IMAGES[name + ".png"] = raw
        RECEIPT[name + ".png"] = {"sha256": sha(raw), "interior": roi}
    require(len({v["sha256"] for v in RECEIPT.values()}) == len(STATES))
    return counts


def main():
    require(sha((QA / "run_theme_test_18.py").read_bytes()) == LEGACY_SHA)
    legacy.APP_TREE, legacy.MARKER, legacy.TRACED_HASH = TREE, MARKER, TRACE
    legacy.trace_test, legacy.verify_result = instrument, do_export
    directory = legacy.hosted() / "earhaven-theme-taps-18"
    code = legacy.main()
    if code:
        return code
    stage = json.loads(file_bytes(directory / "stage.json", 2048), object_pairs_hook=unique_pairs)
    require(stage["stage"] == "complete" and stage["result"] == "passed" and stage["cleanup"] == "deleted"
            and stage["appTree"] == TREE and stage["testSHA256"] == TRACE and stage["head"] == os.environ["GITHUB_SHA"]
            and set(IMAGES) == set(RECEIPT) == {n + ".png" for n, _ in STATES})
    for image, raw in IMAGES.items():
        (directory / image).write_bytes(raw)
    receipt = {"head": stage["head"], "run": int(os.environ["GITHUB_RUN_ID"]),
               "attempt": int(os.environ["GITHUB_RUN_ATTEMPT"]), "app_tree": TREE, "test_sha256": TRACE,
               "device": "iPhone 16 Pro Max", "runtime": "18.5", "frames": RECEIPT}
    (directory / "swatch.json").write_text(json.dumps(receipt, sort_keys=True) + "\n", encoding="ascii")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
