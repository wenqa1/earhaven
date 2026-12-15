"""Offline, unsigned EarHaven release-variant preflight. Never produces a signed APK or a GO."""
import contextlib
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import sys
import xml.etree.ElementTree as ET
import zipfile
import zlib

from check_background import ANDROID as A, BUNDLE, check_android
from release_candidate_evidence import (
    ANDROID_GRADLE, MAX_ARTIFACT, MAX_METADATA, EvidenceError, artifact_bytes, check_checkout,
    checked_zip, command, metadata_member, single, version_metadata,
)

RELEASE = Path("rebuild/android/app/build/outputs/apk/release")
UNSIGNED = "app-release-unsigned.apk"
PRIVATE_RECEIVER = BUNDLE + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
FOREGROUND = {"android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"}


def require(condition, message):
    if not condition:
        raise EvidenceError(message)


def source_version(repo):
    # Stop before Gradle if this unsigned-only project acquires local signing configuration.
    # This is a review tripwire, not a substitute for an isolated runner without secrets.
    for name in ("settings.gradle.kts", "build.gradle.kts", "gradle.properties", "app/build.gradle.kts"):
        text = (repo / "rebuild/android" / name).read_text(encoding="utf-8")
        require(not re.search(r"signingConfig|injected\.signing|storeFile|keyAlias", text, re.I),
                "Review signing configuration before building a disposable variant.")
    defaults = (repo / ANDROID_GRADLE).read_text(encoding="utf-8")
    require(single(defaults, r"^\s*minSdk\s*=\s*(\d+)\s*$") == "29" and
            single(defaults, r"^\s*targetSdk\s*=\s*(\d+)\s*$") == "37", "Review changed SDK defaults.")
    return version_metadata(
        single(defaults, r'^\s*applicationId\s*=\s*"([^"]+)"\s*$'),
        single(defaults, r'^\s*versionName\s*=\s*"([^"]+)"\s*$'),
        single(defaults, r"^\s*versionCode\s*=\s*([0-9]+)\s*$"),
    )


def check_manifest(xml, expected):
    require(0 < len(xml) <= MAX_METADATA and b"<!" not in xml and b"\x00" not in xml,
            "Missing or unexpected decoded manifest.")
    try:
        root = ET.fromstring(xml.decode("utf-8"))
    except (UnicodeError, ET.ParseError, ValueError):
        raise EvidenceError("Malformed decoded manifest.") from None
    require(root.tag == "manifest" and A + "sharedUserId" not in root.attrib and
            all("}" not in node.tag and all("}" not in attr or attr.startswith(A) for attr in node.attrib)
                for node in root.iter()), "Unexpected manifest structure.")
    version = version_metadata(root.get("package"), root.get(A + "versionName"), root.get(A + "versionCode"))
    require(version == expected, "Packaged app identity or version differs from source.")
    require(len(root.findall("uses-sdk")) == len(root.findall("application")) == 1,
            "Expected one app and one SDK declaration.")
    sdk, app = root.find("uses-sdk"), root.find("application")
    require(sdk.get(A + "minSdkVersion") == "29" and sdk.get(A + "targetSdkVersion") == "37"
            and A + "maxSdkVersion" not in sdk.attrib, "Expected minSdk 29 and targetSdk 37.")
    require(app.get(A + "allowBackup") == "false" and
            not any(flag in app.attrib for flag in ("debuggable", "testOnly", "allowBackup")) and
            all(app.get(A + flag, "false") == "false" for flag in ("debuggable", "testOnly")),
            "Expected backup disabled and a non-debug, non-test app.")

    # No SDK-gated, prefix-matched or implicitly added permission is accepted.
    # AndroidX Core's optional app-scoped permission must be a signature-protected pair.
    permissions = []
    declared = []
    for node in root.iter():
        if node.tag.startswith(("uses-permission", "permission")):
            require(node in root and not len(node), "Unexpected nested permission declaration.")
            if node.tag == "uses-permission":
                require(set(node.attrib) == {A + "name"}, "Conditional or ambiguous permission.")
                permissions.append(node.get(A + "name"))
            elif node.tag == "permission":
                require(set(node.attrib) == {A + "name", A + "protectionLevel"} and
                        re.fullmatch(r"signature|2|0x0*2", node.get(A + "protectionLevel", "")),
                        "Unexpected app-defined permission protection.")
                declared.append(node.get(A + "name"))
            else:
                raise EvidenceError("Review nonstandard permission declaration.")
    require(declared in ([], [PRIVATE_RECEIVER]) and len(permissions) == len(set(permissions))
            and set(permissions) == FOREGROUND.union(declared), "Review merged offline permission set.")
    require(len(app.findall("service")) == 1 and app.find("service/intent-filter") is None,
            "Unexpected service or public service intent.")
    try:
        with contextlib.redirect_stdout(io.StringIO()):
            check_android(xml)
    except SystemExit:
        raise EvidenceError("Private media service or offline policy check failed.") from None
    return bool(declared)


def unsigned_archive(apk):
    # Reject JAR signing metadata, the APK signing block immediately before the
    # central directory, and v4 sidecars. This is not a certificate verifier.
    with apk.open("rb") as stream:
        digest = artifact_bytes(stream)
        with zipfile.ZipFile(stream) as archive:
            entries = checked_zip(archive)
            require(16 <= archive.start_dir < digest["size"] and min(i.header_offset for i in entries.values()) == 0,
                    "Unexpected APK container.")
            stream.seek(archive.start_dir - 16)
            require(stream.read(16) != b"APK Sig Block 42", "Unexpected APK signing block.")
            require(not any(re.fullmatch(r"META-INF/(?:[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)", name, re.I)
                            for name in entries), "Unexpected JAR signature metadata.")
            require(sum(i.file_size for i in entries.values()) <= 2 * MAX_ARTIFACT,
                    "Unexpected APK member sizes.")
            for name in ("AndroidManifest.xml", "classes.dex", "resources.arsc"):
                entry = entries.get(name)
                require(entry is not None and not entry.is_dir() and 0 < entry.file_size <= MAX_ARTIFACT,
                        "APK missing required manifest, code or resources.")
            binary = metadata_member(archive, entries, "AndroidManifest.xml")
            require(binary.startswith(b"\x03\x00\x08\x00") and int.from_bytes(binary[4:8], "little") == len(binary)
                    and len(binary) > 8 and archive.testzip() is None, "Invalid binary XML or APK checksum.")
    return digest


def inspect(directory, expected):
    apk = directory / UNSIGNED
    require(not directory.is_symlink() and not apk.is_symlink() and apk.is_file()
            and [p for p in directory.rglob("*") if p.suffix.lower() in (".apk", ".idsig")] == [apk],
            "Expected exactly one unsigned release APK and no sidecar.")
    try:
        digest = unsigned_archive(apk)
    except (zipfile.BadZipFile, OSError, RuntimeError, ValueError, EOFError, zlib.error):
        raise EvidenceError("Unable to inspect the unsigned APK container.") from None
    analyzer = shutil.which("apkanalyzer")
    if not analyzer and (manager := shutil.which("sdkmanager")):
        analyzer = str(Path(manager).resolve().with_name("apkanalyzer"))
    require(analyzer, "Android SDK apkanalyzer is required.")
    xml = command([analyzer, "manifest", "print", str(apk.resolve())])
    private_receiver = check_manifest(xml, expected)
    with apk.open("rb") as stream:
        require(artifact_bytes(stream) == digest, "APK changed during analysis.")
    return {
        "apk_sha256": digest["sha256"], "decoded_manifest_sha256": hashlib.sha256(xml).hexdigest(),
        "min_sdk": 29, "target_sdk": 37, "debuggable": False, "allow_backup": False,
        "foreground_media_private": True, "offline_permissions_only": True,
        "private_signature_permission": private_receiver, "signature_markers": "absent",
    }


def main(argv):
    require(len(argv) in (1, 2), "Expected commit and optional fresh evidence directory.")
    check_checkout(Path.cwd(), argv[0])
    expected = source_version(Path.cwd())
    if len(argv) == 1:
        require(not RELEASE.exists(), "Expected a clean release output directory before the build.")
        return
    result = inspect(RELEASE, expected)
    report = {"commit": argv[0], "variant": "android-release-unsigned", "release_decision": "NO-GO",
              "runtime_tested": False, **expected, **result}
    directory = Path(argv[1])
    directory.mkdir(exist_ok=False)
    with (directory / "unsigned-release.json").open("x", encoding="utf-8") as fp:
        json.dump(report, fp, sort_keys=True)
        fp.write("\n")


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except EvidenceError as exc:
        raise SystemExit(str(exc)) from None
    except OSError:
        raise SystemExit("Local unsigned-release input or output unavailable.") from None
