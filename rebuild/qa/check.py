#!/usr/bin/env python3
"""Read-only static QA for EarHaven. Python 3.9+, no network, no SDK."""
import argparse
from collections import Counter
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
ANDROID = Path("android/app/src/main")
IOS = Path("ios/EarHaven")
PROJECT = Path("ios/EarHaven.xcodeproj")
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
STRINGS = re.compile(
    r'\s+|//[^\n]*|/\*.*?\*/|'
    r'"(?P<key>(?:\\.|[^"\\\n])*)"\s*=\s*"(?P<value>(?:\\.|[^"\\\n])*)"\s*;',
    re.S,
)
# A deliberately small common subset of Android Formatter and Apple printf.
# Compare argument indices as well as types; allow positional reordering.
ARG = re.compile(
    r'%%|%(?:(\d+)\$)?[-+#0,(]*\d*(?:\.\d+)?((?:ll|l|hh|h|z|t|j)?[@diuoxXfeEgGcCsSbB])'
)
MERGE_MARKER = re.compile(r'^(?:<{7} |={7}$|>{7} )', re.M)


def signature(value):
    args, number = [], 1
    for match in ARG.finditer(value):
        index, kind = match.groups()
        if kind:
            args.append((int(index) if index else number, kind))
            if not index:
                number += 1
    return Counter(args)


def put(catalog, key, value):
    if not key or not key.strip():
        raise ValueError("empty key")
    if key in catalog:
        raise ValueError(f"duplicate key: {key}")
    if not value.strip():
        raise ValueError(f"blank translation: {key}")
    catalog[key] = value


def android_strings(text):
    root = ET.fromstring(text)
    if root.tag != "resources":
        raise ValueError("expected <resources>")
    values, excluded = {}, set()
    for entry in root.findall("string"):
        key = entry.get("name")
        put(values, key, "".join(entry.itertext()))
        if entry.get("translatable") == "false":
            excluded.add(key)
    if not values:
        raise ValueError("empty string catalog")
    return values, excluded


def ios_strings(text):
    values = {}
    pos = 0
    while pos < len(text):
        match = STRINGS.match(text, pos)
        if not match:
            line = text.count("\n", 0, pos) + 1
            raise ValueError(f"invalid .strings syntax at line {line}")
        if match["key"] is not None:
            value = re.sub(r'\\([tnr]|[Uu][\da-fA-F]{4})',
                           lambda m: " " if len(m[1]) == 1 else chr(int(m[1][1:], 16)),
                           match["value"])
            put(values, match["key"], value)
        pos = match.end()
    if not values:
        raise ValueError("empty string catalog")
    return values


def parity(base, zh, exempt=()):
    problems = []
    for key in sorted(base.keys() - zh.keys() - set(exempt)):
        problems.append(f"missing Chinese key: {key}")
    for key in sorted(zh.keys() - base.keys()):
        problems.append(f"missing English key: {key}")
    for key in sorted(zh.keys() & base.keys()):
        if signature(base[key]) != signature(zh[key]):
            problems.append(f"format argument mismatch: {key}")
    return problems


class Audit:
    def __init__(self, root):
        self.root = root
        self.failed = []
        self.pending = []
        self.counts = []

    def read(self, path, parser=None):
        p = self.root / path
        if not p.is_file():
            self.pending.append(f"missing: {path}")
            return None
        try:
            data = p.read_bytes()
            enc = "utf-16" if data.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig"
            text = data.decode(enc).replace("\r\n", "\n")
            if not text.strip() or "\0" in text or MERGE_MARKER.search(text):
                raise ValueError("empty, contains NUL or unresolved merge conflict")
            return parser(text) if parser else text
        except (OSError, ValueError, ET.ParseError) as exc:
            self.failed.append(f"{path}: {exc}")
            return None

    def compare(self, title, base, zh, exempt=()):
        if base is None or zh is None:
            return
        self.counts.append(f"{title}: EN {len(base)}, zh {len(zh)}")
        self.failed.extend(f"{title}: {p}" for p in parity(base, zh, exempt))

    def android(self):
        for name in ("settings.gradle", "build.gradle", "app/build.gradle"):
            path = Path("android") / name
            self.read(path if (self.root / path).is_file() else Path(str(path) + ".kts"))
        manifest = self.read(ANDROID / "AndroidManifest.xml", ET.fromstring)
        if manifest is not None:
            filters = manifest.findall("application/activity/intent-filter")
            if manifest.tag != "manifest" or not any(
                f.find(f"action[@{ANDROID_NS}name='android.intent.action.MAIN']") is not None
                and f.find(f"category[@{ANDROID_NS}name='android.intent.category.LAUNCHER']") is not None
                for f in filters
            ):
                self.failed.append("Android: missing launcher activity with MAIN and LAUNCHER")
            for node in list(manifest.findall("uses-permission")) + manifest.findall("uses-permission-sdk-23"):
                permission = node.get(ANDROID_NS + "name", "")
                if permission.rsplit(".", 1)[-1] in {
                    "INTERNET", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE",
                    "MANAGE_EXTERNAL_STORAGE", "READ_MEDIA_AUDIO",
                }:
                    self.failed.append(f"Android: unexpected broad permission: {permission}")
        base = self.read(ANDROID / "res/values/strings.xml", android_strings)
        zh = self.read(ANDROID / "res/values-zh/strings.xml", android_strings)
        if base and zh:
            self.compare("Android strings", base[0], zh[0], base[1])
        entry = ANDROID / "java/com/earhaven/rebuild/MainActivity.kt"
        files = set((self.root / ANDROID).rglob("*.kt")) | {self.root / entry}
        has_screen = False
        for file in sorted(files):
            source = self.read(file.relative_to(self.root))
            if source and re.search(r'\bfun\s+EarHaven\s*\(', source):
                has_screen = True
            if source and base:
                refs = set(re.findall(r'(?<!\.)\bR\.string\.(\w+)', source))
                for key in sorted(refs - base[0].keys()):
                    self.failed.append(f"{file.name}: undefined R.string.{key}")

        if not has_screen:
            self.pending.append("Android: EarHaven() Compose entry not found")

    def ios(self):
        project = self.read(PROJECT / "project.pbxproj")
        if project:
            for marker in ("PBXNativeTarget", "Localizable.strings", "InfoPlist.strings"):
                if marker not in project:
                    self.failed.append(f"iOS: {marker} not found in project")
        scheme = self.read(PROJECT / "xcshareddata/xcschemes/EarHaven.xcscheme", ET.fromstring)
        if scheme is not None and scheme.find(
            "./BuildAction//BuildableReference[@BuildableName='EarHaven.app']"
        ) is None:
            self.failed.append("iOS: shared scheme does not build EarHaven.app")
        self.read(IOS / "PrivacyInfo.xcprivacy", ET.fromstring)
        files = {file.relative_to(self.root) for file in (self.root / IOS).rglob("*.swift")}
        # The current app target uses a single flat PBX group.
        refs = set(re.findall(r'\bpath\s*=\s*"?([\w-]+\.swift)"?\s*;', project or ""))
        required = {IOS / ref for ref in refs} | {IOS / "EarHavenApp.swift"}
        keys = set()
        for path in sorted(files | required):
            code = self.read(path)
            if code:
                # Literal SwiftUI keys only. Dynamic lookups still need a device pass.
                keys.update(re.findall(
                    r'\b(?:Text|Label|Button|Picker|Toggle|Section|navigationTitle|accessibilityLabel)'
                    r'\(\s*"([a-zA-Z][\w]*(?:\.[\w]+)+)"', code))
            if code and path.name == "EarHavenApp.swift" and "@main" not in code:
                self.failed.append("iOS: no @main entry in EarHavenApp.swift")
            if project and path.name not in refs:
                self.failed.append(f"iOS: {path.name} not referenced by project")
        for name in ("Localizable.strings", "InfoPlist.strings"):
            base = self.read(IOS / "en.lproj" / name, ios_strings)
            zh = self.read(IOS / "zh-Hans.lproj" / name, ios_strings)
            self.compare(f"iOS {name}", base, zh)
            if name == "Localizable.strings" and base:
                for key in sorted(keys - base.keys()):
                    self.failed.append(f"iOS: undefined SwiftUI string key: {key}")
            if name == "InfoPlist.strings" and base and "CFBundleDisplayName" not in base:
                self.failed.append("iOS: localized CFBundleDisplayName missing")

    def run(self):
        self.android()
        self.ios()
        return 1 if self.failed else 2 if self.pending else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT, help="repository root")
    audit = Audit(parser.parse_args().root.resolve())
    status = audit.run()
    for line in audit.counts:
        print(line)
    for issue in audit.failed:
        print("FAIL:", issue)
    for missing in audit.pending:
        print("PENDING:", missing)
    print("Static checks:", ("PASS", "FAIL", "PENDING")[status])
    print("Native Android/iOS build and device testing: NOT RUN by this checker")
    return status


if __name__ == "__main__":
    sys.exit(main())
