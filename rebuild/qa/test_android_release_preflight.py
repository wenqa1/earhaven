"""Offline negative tests; synthetic ZIPs and stubbed analyzer output are NOT real APK evidence."""
import hashlib
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
import warnings
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
import android_release_preflight as gate

VERSION = {"application_id": gate.BUNDLE, "version": "0.1.0", "build": "1"}
XML = f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="{gate.BUNDLE}" android:versionCode="1" android:versionName="0.1.0">
  <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="37"/>
  <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
  <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"/>
  <application android:allowBackup="false">
    <service android:name=".BackgroundPlaybackService" android:exported="false"
             android:foregroundServiceType="mediaPlayback"/>
  </application>
</manifest>'''
PAIR = f'''<permission android:name="{gate.PRIVATE_RECEIVER}" android:protectionLevel="signature"/>
<uses-permission android:name="{gate.PRIVATE_RECEIVER}"/>'''


def extra(node):
    return XML.replace("<application ", node + "<application ")


class ManifestPolicy(unittest.TestCase):
    def test_expected_media_and_androidx_signature_pair(self):
        self.assertFalse(gate.check_manifest(XML.encode(), VERSION))
        for protection in ("signature", "2", "0x00000002"):
            xml = extra(PAIR.replace('"signature"', f'"{protection}"'))
            self.assertTrue(gate.check_manifest(xml.encode(), VERSION))
        self.assertFalse(gate.check_manifest(XML.replace("android:", "a:").replace("xmlns:android=", "xmlns:a=").encode(), VERSION))

    def test_rejects_every_non_allowlisted_permission(self):
        for tag in ("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m", "uses-permission-extra"):
            for name in ("INTERNET", "ACCESS_NETWORK_STATE", "ACCESS_LOCAL_NETWORK", "READ_EXTERNAL_STORAGE",
                         "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE", "READ_MEDIA_AUDIO", "READ_MEDIA_VIDEO",
                         "READ_MEDIA_IMAGES", "READ_MEDIA_VISUAL_USER_SELECTED", "CAMERA", "RECORD_AUDIO",
                         "ACCESS_FINE_LOCATION", "FOREGROUND_SERVICE_LOCATION", "FOREGROUND_SERVICE_MEDIA_PLAYBACK_2"):
                xml = extra(f'<{tag} android:name="android.permission.{name}"/>')
                with self.subTest(tag=tag, name=name), self.assertRaises(gate.EvidenceError):
                    gate.check_manifest(xml.encode(), VERSION)

    def test_bad_permission_shapes_and_prefixes(self):
        for node in (PAIR.splitlines()[0], PAIR.splitlines()[1], PAIR * 2, PAIR.replace("signature", "normal"),
                     PAIR.replace(gate.BUNDLE, gate.BUNDLE + ".other"), PAIR.replace("signature", "signature|privileged"),
                     '<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>',
                     '<uses-permission android:name="com.earhaven.rebuild.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION_OTHER"/>',
                     '<android:uses-permission android:name="android.permission.INTERNET"/>',
                     '<permission-tree android:name="com.example"/>'):
            with self.subTest(node=node), self.assertRaises(gate.EvidenceError):
                gate.check_manifest(extra(node).encode(), VERSION)

    def test_fail_closed_identity_sdk_flags_and_service(self):
        for old, new in ((gate.BUNDLE, gate.BUNDLE + ".debug"), ('"0.1.0"', '"0.1.1"'), ('"1"', '"2"'),
                         ('"29"', '"30"'), ('"37"', '"36"'), ("<uses-sdk ", '<uses-sdk android:maxSdkVersion="36" '),
                         ('android:allowBackup="false"', ''), ('allowBackup="false"', 'allowBackup="true"'),
                         ("<application ", '<application android:debuggable="true" '),
                         ("<application ", '<application android:testOnly="true" '),
                         ("<application ", '<application debuggable="true" '),
                         ('exported="false"', 'exported="true"'), ("mediaPlayback", "dataSync"),
                         ("BackgroundPlaybackService", "DifferentService"), ("<service ", "<service/><service "),
                         ("<uses-permission ", '<uses-permission android:maxSdkVersion="32" '),
                         ("<uses-permission ", "<uses-permission-sdk-23 "),
                         ('</manifest>', '<application/></manifest>')):
            with self.subTest(old=old, new=new), self.assertRaises(gate.EvidenceError):
                gate.check_manifest(XML.replace(old, new).encode(), VERSION)

    def test_rejects_malformed_empty_or_oversize(self):
        for xml in (b"", b"<manifest", b"\xff", XML.encode() + b"\x00", b" " * (gate.MAX_METADATA + 1),
                    b"<!DOCTYPE manifest>" + XML.encode(), XML.replace("apk/res/android", "apk/res/bad").encode(),
                    XML.replace("<application ", '<application xmlns:x="urn:x" x:debuggable="true" ').encode()):
            with self.assertRaises(gate.EvidenceError):
                gate.check_manifest(xml, VERSION)


class ArchivePolicy(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.apk = self.root / gate.UNSIGNED
        self.standard = {"AndroidManifest.xml": b"\x03\x00\x08\x00\x0c\x00\x00\x00TEST",
                         "classes.dex": b"sample", "resources.arsc": b"resources"}
        self.write()
        for mock in (patch.object(gate.shutil, "which", return_value="apkanalyzer"),
                     patch.object(gate, "command", return_value=XML.encode())):
            mock.start()
            self.addCleanup(mock.stop)

    def write(self, more=(), omit=None):
        with warnings.catch_warnings(), zipfile.ZipFile(self.apk, "w") as archive:
            warnings.simplefilter("ignore", UserWarning)
            for name, value in self.standard.items():
                if name != omit:
                    archive.writestr(name, value)
            for name, value in more:
                archive.writestr(name, value)

    def reject(self):
        with self.assertRaises(gate.EvidenceError):
            gate.inspect(self.root, VERSION)

    def test_receipt_is_small_allowlisted_and_no_release_decision(self):
        sha = "a" * 40
        out = self.root / "out"
        with patch.object(gate, "RELEASE", self.root), patch.object(gate, "check_checkout"), \
                patch.object(gate, "source_version", return_value=VERSION):
            gate.main([sha, str(out)])
            with self.assertRaises(FileExistsError):
                gate.main([sha, str(out)])
        self.assertEqual([f.name for f in out.iterdir()], ["unsigned-release.json"])
        raw = (out / "unsigned-release.json").read_text()
        self.assertLess(len(raw), 2048)
        self.assertNotIn(str(self.root), raw)
        self.assertNotIn("<manifest", raw)
        result = json.loads(raw)
        self.assertEqual(set(result), {"commit", "variant", "release_decision", "runtime_tested",
                                      "application_id", "version", "build", "apk_sha256",
                                      "decoded_manifest_sha256", "min_sdk", "target_sdk", "debuggable",
                                      "allow_backup", "foreground_media_private", "offline_permissions_only",
                                      "private_signature_permission", "signature_markers"})
        self.assertEqual(result["apk_sha256"], hashlib.sha256(self.apk.read_bytes()).hexdigest())
        self.assertEqual(result["release_decision"], "NO-GO")
        self.assertIs(result["runtime_tested"], False)

    def test_missing_ambiguous_and_invalid_entries(self):
        for name in self.standard:
            self.write(omit=name)
            self.reject()
            self.write([(name, b"")], omit=name)
            self.reject()
        for name in ("../x", "/root", "a/../b", "a\\b", "AndroidManifest.xml", "META-INF/CERT.RSA",
                     "meta-inf/ear.sf", "META-INF/key.EC", "META-INF/SIG-ANDROID"):
            self.write([(name, b"data")])
            self.reject()
        self.write([("AndroidManifest.xml", b"not binary")], omit="AndroidManifest.xml")
        self.reject()
        for data in (b"", b"not an apk", self.apk.read_bytes()[:-1]):
            self.apk.write_bytes(data)
            self.reject()

    def test_signing_block_even_with_unsigned_filename(self):
        data = self.apk.read_bytes()
        offset = struct.unpack_from("<I", data, len(data) - 6)[0]
        blob = b"APK Sig Block 42"
        updated = bytearray(data[:offset] + blob + data[offset:])
        struct.pack_into("<I", updated, len(updated) - 6, offset + len(blob))
        self.apk.write_bytes(updated)
        with self.assertRaisesRegex(gate.EvidenceError, "signing block"):
            gate.inspect(self.root, VERSION)

    def test_symlinks_extra_packages_and_sidecars(self):
        for name in ("app-debug.apk", "app-release.apk", "app-release-unsigned.apk.idsig"):
            alternate = self.root / name
            alternate.write_bytes(b"x")
            self.reject()
            alternate.unlink()
        home = self.root / "payload"
        self.apk.rename(home)
        self.apk.symlink_to(home)
        self.reject()

    def test_analyzer_missing_failing_or_changed_input(self):
        with patch.object(gate.shutil, "which", return_value=None):
            self.reject()
        with patch.object(gate, "command", side_effect=gate.EvidenceError("no tool")):
            self.reject()
        def change(_):
            self.apk.write_bytes(b"changed")
            return XML.encode()
        with patch.object(gate, "command", side_effect=change):
            self.reject()

    def test_unsigned_source_guard(self):
        folder = self.root / "rebuild/android"
        (folder / "app").mkdir(parents=True)
        for name in ("settings.gradle.kts", "build.gradle.kts", "gradle.properties"):
            (folder / name).write_text("")
        app = self.root / gate.ANDROID_GRADLE
        default = f'applicationId = "{gate.BUNDLE}"\nminSdk = 29\ntargetSdk = 37\nversionCode = 1\nversionName = "0.1.0"\n'
        app.write_text(default)
        self.assertEqual(gate.source_version(self.root), VERSION)
        for bad in ("signingConfig = release", "android.injected.signing.store.file=other", "storeFile = other"):
            app.write_text(default + bad)
            with self.assertRaises(gate.EvidenceError):
                gate.source_version(self.root)


if __name__ == "__main__":
    unittest.main()
