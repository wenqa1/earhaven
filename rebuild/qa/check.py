#!/usr/bin/env python3
"""Read-only static QA for EarHaven. Python 3.9+, no network, no SDK."""
import argparse
from collections import Counter
from pathlib import Path
import plistlib
import re
import sys
import xml.etree.ElementTree as ET
from xml.parsers.expat import ExpatError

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


def media_manifest_issues(manifest):
    """The app source may only request the two media foreground permissions."""
    required = {
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
    }
    declared = set()
    for node in manifest:
        if not node.tag.startswith("uses-permission"):
            continue
        name = node.get(ANDROID_NS + "name", "")
        if name not in required:
            yield f"Android: unexpected permission: {name}"
        elif node.tag == "uses-permission" and ANDROID_NS + "maxSdkVersion" not in node.attrib:
            declared.add(name)
    for name in sorted(required - declared):
        yield f"Android: missing unrestricted declaration: {name}"
    services = manifest.findall("application/service")
    if len(services) != 1:
        yield "Android: expected only the private playback service"
    else:
        service = services[0]
        if (not service.get(ANDROID_NS + "name")
                or service.get(ANDROID_NS + "enabled", "true") != "true"
                or service.get(ANDROID_NS + "exported") != "false"
                or service.get(ANDROID_NS + "foregroundServiceType") != "mediaPlayback"
                or service.find("intent-filter") is not None):
            yield "Android: mediaPlayback service must be private and explicit-only"
    for action in manifest.findall("application/*/intent-filter/action"):
        if action.get(ANDROID_NS + "name") in {
            "android.intent.action.VIEW", "android.intent.action.SEND",
            "android.intent.action.SEND_MULTIPLE", "android.intent.action.BOOT_COMPLETED",
        }:
            yield "Android: unexpected external media or boot action"


def audio_plist(text):
    try:
        info = plistlib.loads(text.encode("utf-8"))
    except (plistlib.InvalidFileException, ExpatError) as err:
        raise ValueError("invalid Info.plist") from err
    if not isinstance(info, dict) or info.get("UIBackgroundModes") != ["audio"]:
        raise ValueError("expected only audio in UIBackgroundModes")


def audio_plist_links(project):
    # Only this project's flat app buildSettings, not arbitrary filename mentions.
    targets = set()
    for settings, name in re.findall(
        r'\bbuildSettings\s*=\s*\{([^{}]*)\}\s*;\s*name\s*=\s*"?([a-zA-Z]+)"?\s*;', project
    ):
        if not re.search(r'\bPRODUCT_BUNDLE_IDENTIFIER\s*=\s*"?com\.earhaven\.rebuild"?\s*;', settings):
            continue
        links = re.findall(r'\bINFOPLIST_FILE\s*=\s*"?([^";\s]+)"?\s*;', settings)
        if links == ["EarHaven/Info.plist"]:
            targets.add(name)
    return targets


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


def android_strings(text, *, allow_empty=False):
    root = ET.fromstring(text)
    if root.tag != "resources":
        raise ValueError("expected <resources>")
    values, excluded = {}, set()
    for entry in root.findall("string"):
        key = entry.get("name")
        put(values, key, "".join(entry.itertext()))
        if entry.get("translatable") == "false":
            excluded.add(key)
    if not values and not allow_empty:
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

    def android_catalog(self, values_dir):
        directory = ANDROID / "res" / values_dir
        result = self.read(directory / "strings.xml", android_strings)
        if not result:
            return None
        strings, excluded = result
        for path in sorted((self.root / directory).glob("*.xml")):
            if path.name == "strings.xml":
                continue
            extra = self.read(path.relative_to(self.root), lambda text: android_strings(text, allow_empty=True))
            if not extra:
                continue
            for key, value in extra[0].items():
                try:
                    put(strings, key, value)
                except ValueError as error:
                    self.failed.append(f"{path.relative_to(self.root)}: {error}")
            excluded.update(extra[1])
        return result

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
            self.failed.extend(media_manifest_issues(manifest))
        base = self.android_catalog("values")
        zh = self.android_catalog("values-zh")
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
            for name in sorted({"Debug", "Release"} - audio_plist_links(project)):
                self.failed.append(f"iOS: {name} target must use EarHaven/Info.plist")
        self.read(IOS / "Info.plist", audio_plist)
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
