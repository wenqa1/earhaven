"""Assert the offline permission policy against a decoded Android manifest."""
import contextlib
import io
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
from check_background import check_android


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
