"""Assert the offline permission policy against a decoded packaged manifests and synthetic negative cases."""
import contextlib
import io
import plistlib
import tempfile
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
from check_background import check_android, check_ios


def manifest(extra=""):
    return f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.earhaven.rebuild">
      <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
      <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"/>
      {extra}
      <application>
        <service android:name=".BackgroundPlaybackService" android:exported="false" android:foregroundServiceType="mediaPlayback"/>
      </application>
    </manifest>'''


class PackagedNetworkPolicyTest(unittest.TestCase):
    def test_allows_disconnected_declared_audio_service(self):
        with contextlib.redirect_stdout(io.StringIO()) as output:
            check_android(manifest())
        self.assertIn("offline network policy verified", output.getvalue())

    def test_fails_network_permission_even_when_sdk_conditional(self):
        for tag in ("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m"):
            for name in ("INTERNET", "ACCESS_NETWORK_STATE", "ACCESS_LOCAL_NETWORK"):
                with self.subTest(tag=tag, name=name):
                    with self.assertRaisesRegex(SystemExit, name):
                        check_android(manifest(f'<{tag} android:name="android.permission.{name}"/>'))

    def test_fails_sensitive_and_extra_foreground_permissions_for_every_tag(self):
        for tag in ("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m"):
            for name in ("RECORD_AUDIO", "READ_MEDIA_AUDIO", "FOREGROUND_SERVICE_LOCATION"):
                with self.subTest(tag=tag, name=name), self.assertRaises(SystemExit):
                    check_android(manifest(f'<{tag} android:name="android.permission.{name}"/>'))

    def test_bundled_ios_privacy_declarations_fail_closed(self):
        expected = {
            "NSPrivacyTracking": False, "NSPrivacyTrackingDomains": [],
            "NSPrivacyCollectedDataTypes": [],
            "NSPrivacyAccessedAPITypes": [{
                "NSPrivacyAccessedAPIType": "NSPrivacyAccessedAPICategoryUserDefaults",
                "NSPrivacyAccessedAPITypeReasons": ["CA92.1"],
            }],
        }
        with tempfile.TemporaryDirectory() as directory, contextlib.redirect_stdout(io.StringIO()):
            info = Path(directory) / "Info.plist"
            privacy = info.with_name("PrivacyInfo.xcprivacy")
            info.write_bytes(plistlib.dumps({"CFBundleIdentifier": "com.earhaven.rebuild",
                                             "UIBackgroundModes": ["audio"]}))
            with self.assertRaises(FileNotFoundError):
                check_ios(info)
            privacy.write_bytes(plistlib.dumps(expected))
            check_ios(info)
            for key, value in (("NSPrivacyTracking", 0), ("NSPrivacyCollectedDataTypes", ["example"]),
                               ("NSPrivacyTrackingDomains", ["example.invalid"]), ("NSPrivacyAccessedAPITypes", [])):
                with self.subTest(key=key), self.assertRaises(SystemExit):
                    privacy.write_bytes(plistlib.dumps({**expected, key: value}))
                    check_ios(info)
