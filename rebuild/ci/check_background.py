"""Check packaged declarations only, not playback, notifications or lock-screen behavior."""
from pathlib import Path
import plistlib
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

BUNDLE = "com.earhaven.rebuild"
ANDROID = "{http://schemas.android.com/apk/res/android}"
PERMISSION_TAGS = {"uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m"}


def check_android(xml):
    root = ET.fromstring(xml)
    if root.tag != "manifest" or root.get("package") != BUNDLE:
        raise SystemExit("Unexpected APK package")
    offline_forbidden = {
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_LOCAL_NETWORK",
    }
    network_permissions = {
        tag.get(ANDROID + "name") for tag in root
        if tag.tag in PERMISSION_TAGS
    } & offline_forbidden
    if network_permissions:
        raise SystemExit("Offline rebuild APK unexpectedly requests network access: " + ", ".join(sorted(network_permissions)))
    private_scope_forbidden = {
        "android.permission.RECORD_AUDIO", "android.permission.CAMERA",
        "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION", "android.permission.READ_CONTACTS",
        "android.permission.MANAGE_EXTERNAL_STORAGE", "android.permission.READ_MEDIA_AUDIO",
    }
    requested = {tag.get(ANDROID + "name") for tag in root if tag.tag in PERMISSION_TAGS}
    unexpected = requested & private_scope_forbidden
    if unexpected:
        raise SystemExit("File-picker-only app requests sensitive permissions: " + ", ".join(sorted(unexpected)))
    permissions = [
        tag for tag in root if tag.tag in PERMISSION_TAGS
        and tag.get(ANDROID + "name", "").startswith("android.permission.FOREGROUND_SERVICE")
    ]
    expected = {"android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"}
    if {tag.get(ANDROID + "name") for tag in permissions} != expected or any(
        ANDROID + "maxSdkVersion" in tag.attrib for tag in permissions
    ):
        raise SystemExit("Expected only the two unrestricted foreground-service permissions")

    services = [
        service for service in root.findall("./application/service")
        if service.get(ANDROID + "name") in (".BackgroundPlaybackService", BUNDLE + ".BackgroundPlaybackService")
    ]
    if len(services) != 1 or services[0].get(ANDROID + "exported") != "false":
        raise SystemExit("Expected exactly one explicitly private BackgroundPlaybackService")
    # SDK versions can display the flag by name or its integer value (ServiceInfo: 0x2).
    kind = services[0].get(ANDROID + "foregroundServiceType", "")
    if kind != "mediaPlayback":
        try:
            is_audio = int(kind, 0) == 2
        except ValueError:
            is_audio = False
        if not is_audio:
            raise SystemExit(f"Expected exactly mediaPlayback, got {kind!r}")
    print("APK: private mediaPlayback service, both foreground-service permissions and offline network policy verified.")


def check_ios(path):
    with path.open("rb") as file:
        info = plistlib.load(file)
    if info.get("CFBundleIdentifier") != BUNDLE or info.get("UIBackgroundModes") != ["audio"]:
        raise SystemExit("Expected the EarHaven app with exactly UIBackgroundModes = [audio]")
    with (path.parent / "PrivacyInfo.xcprivacy").open("rb") as file:
        privacy = plistlib.load(file)
    expected = {
        "NSPrivacyTracking": False,
        "NSPrivacyTrackingDomains": [],
        "NSPrivacyCollectedDataTypes": [],
        "NSPrivacyAccessedAPITypes": [{
            "NSPrivacyAccessedAPIType": "NSPrivacyAccessedAPICategoryUserDefaults",
            "NSPrivacyAccessedAPITypeReasons": ["CA92.1"],
        }],
    }
    if privacy.get("NSPrivacyTracking") is not False or privacy != expected:
        raise SystemExit("Unexpected bundled privacy declarations; review the exact app before updating the baseline.")
    print("Simulator app: audio background mode and expected bundled offline privacy declarations verified.")


if __name__ == "__main__":
    platform, artifact = sys.argv[1:]
    if platform == "ios":
        check_ios(Path(artifact))
    elif platform == "android":
        # apkanalyzer ships alongside sdkmanager in the existing SDK command-line tools.
        analyzer = shutil.which("apkanalyzer")
        if not analyzer and (manager := shutil.which("sdkmanager")):
            analyzer = str(Path(manager).resolve().with_name("apkanalyzer"))
        if not analyzer:
            raise SystemExit("Android SDK command-line tools not found")
        check_android(subprocess.check_output([analyzer, "manifest", "print", artifact]))
    else:
        raise SystemExit("Choose android <APK> or ios <Info.plist>")
    print("Configuration only. Background audio and system controls still require device tests.")
