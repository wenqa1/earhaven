"""Read-only evidence for existing EarHaven development artifacts. Never a release GO."""
import argparse
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import plistlib
import re
import shutil
import stat
import struct
import subprocess
import xml.etree.ElementTree as ET
from xml.parsers.expat import ExpatError
import zipfile
import zlib

from check_background import ANDROID, BUNDLE, check_android

ANDROID_GRADLE = "rebuild/android/app/build.gradle.kts"
IOS_PROJECT = "rebuild/ios/EarHaven.xcodeproj/project.pbxproj"
IOS_PRIVACY = "rebuild/ios/EarHaven/PrivacyInfo.xcprivacy"
SOURCE_INPUTS = (
    ("product_license", "LICENSE"),
    ("license_scope_statement", "README.md"),
    ("android_declared_dependencies_and_version", ANDROID_GRADLE),
    ("android_gradle_wrapper", "rebuild/android/gradle/wrapper/gradle-wrapper.properties"),
    ("android_toolchain", "rebuild/android/build.gradle.kts"),
    ("android_repositories", "rebuild/android/settings.gradle.kts"),
    ("ios_project_and_version", IOS_PROJECT),
    ("ios_privacy_source", IOS_PRIVACY),
    ("android_icon", "rebuild/android/app/src/main/res/drawable/earhaven.xml"),
    ("ios_icon", "rebuild/ios/EarHaven/Assets.xcassets/AppIcon.appiconset/AppIcon.png"),
    ("documentation_icon", "rebuild/docs/earhaven-icon.svg"),
)
IOS_INFO_MEMBER = "EarHaven.app/Info.plist"
IOS_PRIVACY_MEMBER = "EarHaven.app/PrivacyInfo.xcprivacy"
OUTPUT_NAME = "release-evidence.json"
MAX_ARTIFACT = 256 * 1024 * 1024
MAX_METADATA = 1024 * 1024
MAX_ENTRIES = 40_000
REVISION = re.compile(r"[0-9a-f]{40}")
VERSION = re.compile(r"[0-9]{1,9}(?:\.[0-9]{1,9}){2}")
BUILD = re.compile(r"[1-9][0-9]{0,8}")


class EvidenceError(Exception):
    """Messages intentionally omit local paths, unrecognized values and tool diagnostics."""


def command(args, env=None):
    try:
        return subprocess.run(
            args, env=env, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True, timeout=30
        ).stdout
    except (OSError, subprocess.SubprocessError):
        raise EvidenceError("A required local command failed; check the repository or SDK installation.") from None


def git(repo, *args):
    # Do not fetch missing blobs from a promisor remote or refresh the on-disk index.
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    env.update(GIT_OPTIONAL_LOCKS="0", GIT_NO_LAZY_FETCH="1", GIT_NO_REPLACE_OBJECTS="1",
               GIT_TERMINAL_PROMPT="0", GIT_ALLOW_PROTOCOL="", GIT_CONFIG_NOSYSTEM="1",
               GIT_CONFIG_GLOBAL=os.devnull)
    return command(["git", "-c", "core.fsmonitor=false", "-C", str(repo), *args], env)


def check_checkout(repo, expected):
    if REVISION.fullmatch(expected) is None:
        raise EvidenceError("Supply the full lowercase Git SHA recorded at build time.")
    if git(repo, "rev-parse", "--show-prefix").strip():
        raise EvidenceError("Point --repo at the repository root.")
    if git(repo, "rev-parse", "--verify", "HEAD^{commit}").strip() != expected.encode("ascii"):
        raise EvidenceError("The current checkout is not the recorded build commit.")
    if git(repo, "status", "--porcelain=v1", "--untracked-files=all"):
        raise EvidenceError("The checkout is not clean; keep evidence output outside the source checkout.")


def source_inputs(repo, revision):
    evidence, raw = [], {}
    for role, path in SOURCE_INPUTS:
        data = git(repo, "cat-file", "blob", f"{revision}:{path}")
        if not 0 < len(data) <= MAX_METADATA:
            raise EvidenceError("A required public source input is empty or too large.")
        raw[path] = data
        evidence.append({"role": role, "repo_path": path, "sha256": hashlib.sha256(data).hexdigest()})
    return evidence, raw


def single(text, pattern):
    values = set(re.findall(pattern, text, re.MULTILINE))
    if len(values) != 1:
        raise EvidenceError("Expected one unambiguous public project version.")
    return values.pop()


def version_metadata(app_id, version, build):
    if app_id != BUNDLE or type(version) is not str or type(build) is not str:
        raise EvidenceError("Unexpected app identifier or version metadata.")
    if not VERSION.fullmatch(version) or not BUILD.fullmatch(build):
        raise EvidenceError("Unexpected version/build format; verify project versioning before updating the policy.")
    return {"application_id": app_id, "version": version, "build": build}


def declared_version(kind, raw):
    if kind == "android-debug":
        text = raw[ANDROID_GRADLE].decode("utf-8")
        return version_metadata(
            single(text, r'^\s*applicationId\s*=\s*"([^"]+)"\s*$'),
            single(text, r'^\s*versionName\s*=\s*"([^"]+)"\s*$'),
            single(text, r"^\s*versionCode\s*=\s*([0-9]+)\s*$"),
        )
    text = raw[IOS_PROJECT].decode("utf-8")
    return version_metadata(
        single(text, r"^\s*PRODUCT_BUNDLE_IDENTIFIER\s*=\s*([^;\s]+);"),
        single(text, r"^\s*MARKETING_VERSION\s*=\s*([^;\s]+);"),
        single(text, r"^\s*CURRENT_PROJECT_VERSION\s*=\s*([^;\s]+);"),
    )


def inspect_apk_manifest(xml):
    if not 0 < len(xml) <= MAX_METADATA:
        raise EvidenceError("Unexpected size for the decoded APK manifest.")
    root = ET.fromstring(xml)
    app = root.find("application")
    if app is None or app.get(ANDROID + "debuggable") != "true":
        raise EvidenceError("This collector only accepts a debuggable APK; no release package inspection or signing.")
    try:
        with contextlib.redirect_stdout(io.StringIO()):
            check_android(xml)
    except SystemExit:
        raise EvidenceError("The APK did not match the existing offline permission policy.") from None
    return version_metadata(root.get("package"), root.get(ANDROID + "versionName"), root.get(ANDROID + "versionCode"))


def checked_zip(archive):
    infos = archive.infolist()
    if not 0 < len(infos) <= MAX_ENTRIES:
        raise EvidenceError("Unexpected number of archive entries.")
    entries = {}
    for item in infos:
        name = item.orig_filename
        normalized = name.rstrip("/")
        parts = PurePosixPath(normalized).parts
        mode = stat.S_IFMT(item.external_attr >> 16)
        if (not normalized or name != item.filename or len(name) > 1024 or name.startswith("/")
                or name not in (normalized, normalized + "/") or "\\" in name or ":" in name
                or normalized != "/".join(parts) or ".." in parts
                or any(ord(ch) < 32 for ch in name)
                or normalized in entries or item.flag_bits & 1
                or mode not in (0, stat.S_IFREG, stat.S_IFDIR)):
            raise EvidenceError("The archive has an unsafe, ambiguous or encrypted entry.")
        entries[normalized] = item
    return entries


def metadata_member(archive, entries, name):
    entry = entries.get(name)
    if entry is None or entry.is_dir() or not 0 < entry.file_size <= MAX_METADATA:
        raise EvidenceError("Required packaged metadata is missing or too large.")
    # Never extract. Only a fixed set of public configuration files is opened.
    with archive.open(entry) as data:
        result = data.read(MAX_METADATA + 1)
    if len(result) != entry.file_size:
        raise EvidenceError("Packaged metadata size did not match its directory entry.")
    return result


def ios_simulator_metadata(archive, entries, privacy_source):
    plist_bytes = metadata_member(archive, entries, IOS_INFO_MEMBER)
    privacy_bytes = metadata_member(archive, entries, IOS_PRIVACY_MEMBER)
    info, privacy = plistlib.loads(plist_bytes), plistlib.loads(privacy_bytes)
    if (not isinstance(info, dict) or info.get("CFBundlePackageType") != "APPL"
            or info.get("CFBundleSupportedPlatforms") != ["iPhoneSimulator"]
            or info.get("UIBackgroundModes") != ["audio"]
            or not isinstance(privacy, dict) or privacy != plistlib.loads(privacy_source)):
        raise EvidenceError("Expected the simulator platform, audio mode and matching bundled privacy metadata.")
    version = version_metadata(info.get("CFBundleIdentifier"), info.get("CFBundleShortVersionString"),
                               info.get("CFBundleVersion"))
    return version, {name: hashlib.sha256(data).hexdigest() for name, data in (
        (IOS_INFO_MEMBER, plist_bytes), (IOS_PRIVACY_MEMBER, privacy_bytes)
    )}


def artifact_bytes(stream):
    stream.seek(0)
    digest = hashlib.sha256()
    size = 0
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        size += len(block)
        if size > MAX_ARTIFACT:
            raise EvidenceError("Artifact exceeds the development evidence size limit.")
        digest.update(block)
    if not size:
        raise EvidenceError("Artifact is empty.")
    return {"sha256": digest.hexdigest(), "size": size}


def artifact_evidence(kind, path, raw):
    required_suffix = ".apk" if kind == "android-debug" else ".zip"
    if path.suffix != required_suffix or path.is_symlink() or not path.is_file():
        raise EvidenceError("Provide a regular existing debug APK or zipped simulator app, as selected.")
    with path.open("rb") as content:
        if not stat.S_ISREG(os.fstat(content.fileno()).st_mode):
            raise EvidenceError("Artifact is not a regular file.")
        digest = artifact_bytes(content)
        try:
            with zipfile.ZipFile(content) as archive:
                entries = checked_zip(archive)
                if kind == "android-debug":
                    required = ("AndroidManifest.xml", "classes.dex")
                    if any(name not in entries or entries[name].is_dir() for name in required):
                        raise EvidenceError("Required debug APK members are missing.")
                    if not 0 < entries["AndroidManifest.xml"].file_size <= MAX_METADATA:
                        raise EvidenceError("Unexpected size for the packaged APK manifest.")
                else:
                    if any(name != "EarHaven.app" and not name.startswith("EarHaven.app/") for name in entries):
                        raise EvidenceError("The simulator ZIP must contain only the EarHaven application bundle.")
                    actual, metadata = ios_simulator_metadata(archive, entries, raw[IOS_PRIVACY])
        except (OSError, ValueError, TypeError, zipfile.BadZipFile, plistlib.InvalidFileException,
                ExpatError, RuntimeError, EOFError, struct.error, zlib.error):
            raise EvidenceError("Unable to read expected packaged metadata.") from None
    if kind == "android-debug":
        analyzer = shutil.which("apkanalyzer")
        if analyzer is None and (manager := shutil.which("sdkmanager")):
            sibling = Path(manager).resolve().with_name("apkanalyzer")
            if sibling.is_file():
                analyzer = str(sibling)
        if analyzer is None:
            raise EvidenceError("Install the official Android SDK command-line tools to read compiled APK metadata.")
        xml = command([analyzer, "manifest", "print", str(path.resolve())])
        try:
            actual = inspect_apk_manifest(xml)
        except ET.ParseError:
            raise EvidenceError("Unable to read the decoded APK manifest.") from None
        metadata = {"decoded_APK_manifest_XML": hashlib.sha256(xml).hexdigest()}
    # Android's SDK tool reopens by path, and both formats require stable bytes around inspection.
    with path.open("rb") as current:
        if artifact_bytes(current) != digest:
            raise EvidenceError("Artifact bytes changed during inspection.")
    return actual, digest, metadata


def make_report(kind, revision, public_sources, actual, digest, metadata):
    return {
        "schema_version": 1,
        "decision": "NO-GO",
        "scope": "development evidence only",
        "evidence_files_allowed": [OUTPUT_NAME],
        "source": {"git_commit": revision, "checkout": "clean_at_inspection", "public_input_sha256": public_sources},
        "artifact": {"kind": kind, **actual, **digest, "inspected_metadata_sha256": metadata},
        "verification_limits": {
            "source_to_artifact_binding": "unverified",
            "reproducible_build": "unverified",
            "resolved_release_dependencies": "not_inspected",
            "packaged_components_and_licenses": "not_inspected",
            "signing_and_distribution": "not_inspected",
            "device_behavior": "not_inspected",
        },
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path.cwd())
    parser.add_argument("--built-from", required=True, help="Forty lowercase hex digits recorded at build time")
    parser.add_argument("kind", choices=("android-debug", "ios-simulator"))
    parser.add_argument("artifact", type=Path)
    args = parser.parse_args()
    try:
        check_checkout(args.repo, args.built_from)
        public_sources, raw = source_inputs(args.repo, args.built_from)
        expected = declared_version(args.kind, raw)
        actual, digest, metadata = artifact_evidence(args.kind, args.artifact, raw)
        if expected != actual:
            raise EvidenceError("Packaged application ID/version/build differs from the recorded source.")
        check_checkout(args.repo, args.built_from)
    except EvidenceError as error:
        parser.exit(1, f"Evidence not produced: {error}\n")
    except (OSError, UnicodeError):
        parser.exit(1, "Evidence not produced: unable to read a required local input.\n")
    print(json.dumps(make_report(args.kind, args.built_from, public_sources, actual, digest, metadata),
                     ensure_ascii=True, sort_keys=True, indent=2))


if __name__ == "__main__":
    main()
