"""Regression tests for the QA tooling, not for Android or iOS runtimes."""
from pathlib import Path
import plistlib
import tempfile
import unittest
import wave

from check import ANDROID, IOS, PROJECT, Audit, android_strings, ios_strings, parity
from make_fixtures import make


class LocaleTests(unittest.TestCase):
    def test_comments_escaped_quotes_semicolons_and_urls(self):
        catalog = ios_strings(r'''/* note */ "a" = "https://test.invalid";
        // second line
        "b" = "echo \"quoted;\"";''')
        self.assertEqual(set(catalog), {"a", "b"})
        self.assertEqual(catalog["a"], "https://test.invalid")

    def test_malformed_duplicate_or_empty_ios(self):
        for value in ('"a" = "x"', '"a" = "x"; "a" = "y";', '"x" = " ";',
                      r'"x" = "\n\t";', '/* no entries */'):
            with self.subTest(value=value), self.assertRaises(ValueError):
                ios_strings(value)

    def test_malformed_duplicate_or_empty_android(self):
        for xml in ('', '<string name="abc">   </string>',
                    '<string name="x">OK</string>' * 2):
            with self.subTest(xml=xml), self.assertRaises(ValueError):
                android_strings(f"<resources>{xml}</resources>")

    def test_markup_and_nontranslatable_android(self):
        catalog, skipped = android_strings(
            '<resources><string name="a" translatable="false">OK</string>'
            '<string name="b"><b>Hello</b> &amp; you</string></resources>')
        self.assertEqual(catalog["b"], "Hello & you")
        self.assertEqual(parity(catalog, {"b": "你好"}, skipped), [])

    def test_missing_in_each_language(self):
        self.assertEqual(parity({"a": "x"}, {"b": "y"}),
                         ["missing Chinese key: a", "missing English key: b"])

    def test_positional_reordering_and_escaped_percent(self):
        a = {"n": "%1$d: %2$s at 50%%", "t": "%lld minutes, %@"}
        b = {"n": "%2$s：%1$d（50%%）", "t": "%2$@，%1$lld 分钟"}
        self.assertEqual(parity(a, b), [])
        b["n"] = "%1$d"
        b["t"] = "%@，%d 分钟"
        self.assertEqual(len(parity(a, b)), 2)


class ProjectTests(unittest.TestCase):
    manifest = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
      <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
      <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"/>
      <application>
      <service android:name=".BackgroundPlaybackService" android:exported="false"
               android:foregroundServiceType="mediaPlayback"/>
      <activity><intent-filter>
        <action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/>
      </intent-filter></activity></application>
    </manifest>"""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def write(self, name, text):
        p = self.root / name
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8")

    def seed(self):
        # Synthetic parse fixtures only, not compilable app sources.
        for name in ("settings.gradle.kts", "build.gradle.kts", "app/build.gradle.kts"):
            self.write("android/" + name, "// fixture")
        self.write(ANDROID / "AndroidManifest.xml",
                   self.manifest)
        self.write(ANDROID / "java/com/earhaven/rebuild/MainActivity.kt", "fun EarHaven() = R.string.title")
        for language, value in (("values", "Title"), ("values-zh", "标题")):
            self.write(ANDROID / f"res/{language}/strings.xml",
                       f'<resources><string name="title">{value}</string></resources>')
        settings = "".join(
            'buildSettings = { PRODUCT_BUNDLE_IDENTIFIER = com.earhaven.rebuild; '
            'INFOPLIST_FILE = "EarHaven/Info.plist"; }; name = ' + name + ';\n'
            for name in ("Debug", "Release")
        )
        self.write(PROJECT / "project.pbxproj",
                   "PBXNativeTarget Localizable.strings InfoPlist.strings path = EarHavenApp.swift; " + settings)
        self.write(IOS / "Info.plist", plistlib.dumps({"UIBackgroundModes": ["audio"]}).decode())
        self.write(PROJECT / "xcshareddata/xcschemes/EarHaven.xcscheme", '<Scheme><BuildAction><BuildableReference BuildableName="EarHaven.app"/></BuildAction></Scheme>')
        self.write(IOS / "EarHavenApp.swift", "@main struct EarHavenApp {}")
        self.write(IOS / "PrivacyInfo.xcprivacy", "<plist/>")
        for language, title in (("en", "EarHaven"), ("zh-Hans", "静听")):
            self.write(IOS / f"{language}.lproj/Localizable.strings", f'"title" = "{title}";')
            self.write(IOS / f"{language}.lproj/InfoPlist.strings",
                       f'"CFBundleDisplayName" = "{title}";')

    def test_android_checks_strings_in_additional_catalogs(self):
        self.seed()
        self.write(ANDROID / "java/Extra.kt", "R.string.layout_choice")
        for directory, title in (("values", "Layout"), ("values-zh", "布局")):
            self.write(ANDROID / f"res/{directory}/layout.xml",
                       f'<resources><string name="layout_choice">{title}</string></resources>')
        self.write(ANDROID / "res/values/style.xml", '<resources><style name="sample"/></resources>')
        audit = Audit(self.root)
        audit.android()
        self.assertEqual(audit.failed, [])

    def test_android_reports_duplicate_across_catalogs(self):
        self.seed()
        self.write(ANDROID / "res/values/layout.xml", '<resources><string name="title">Duplicate</string></resources>')
        audit = Audit(self.root)
        audit.android()
        self.assertTrue(any("duplicate" in problem for problem in audit.failed))

    def test_pending_is_distinct_and_failures_take_priority(self):
        self.assertEqual(Audit(self.root).run(), 2)
        self.write(ANDROID / "AndroidManifest.xml", "<malformed")
        self.assertEqual(Audit(self.root).run(), 1)

    def test_static_pass_does_not_change_inputs(self):
        self.seed()
        def snapshot():
            return {p: p.read_bytes() for p in self.root.rglob("*") if p.is_file()}
        before = snapshot()
        self.assertEqual(Audit(self.root).run(), 0)
        self.assertEqual(before, snapshot())

    def test_android_undefined_ref_permission_and_ios_conflict(self):
        self.seed()
        self.write(ANDROID / "java/Extra.kt", "R.string.unresolved")
        self.write(ANDROID / "AndroidManifest.xml",
                   self.manifest.replace("<application>", '<uses-permission android:name="android.permission.INTERNET"/><application>'))
        self.write(IOS / "EarHavenApp.swift", "<<<<<<< HEAD\nx\n=======\ny\n>>>>>>> branch\n")
        audit = Audit(self.root)
        self.assertEqual(audit.run(), 1)
        self.assertEqual(len(audit.failed), 3)

    def test_android_foreground_permissions_are_exact(self):
        self.seed()
        for permission in ("android.permission.READ_MEDIA_AUDIO", "android.permission.RECORD_AUDIO",
                           "android.permission.FOREGROUND_SERVICE_CAMERA", "android.permission.WAKE_LOCK",
                           "android.permission.POST_NOTIFICATIONS", "other.FOREGROUND_SERVICE"):
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                with self.subTest(permission=permission, tag=tag):
                    extra = f'<{tag} android:name="{permission}"/>'
                    self.write(ANDROID / "AndroidManifest.xml",
                               self.manifest.replace("<application>", extra + "<application>"))
                    audit = Audit(self.root)
                    self.assertEqual(audit.run(), 1)
                    self.assertIn(f"Android: unexpected permission: {permission}", audit.failed)

    def test_missing_or_invalid_service_declaration_fails(self):
        self.seed()
        for old, new in (
            ('android:exported="false"', 'android:exported="true"'),
            ('android:exported="false"', ''),
            ('<service ', '<service android:enabled="false" '),
            ('android:foregroundServiceType="mediaPlayback"', ''),
            ('mediaPlayback', 'mediaPlayback|location'),
            ('mediaPlayback"/>', 'mediaPlayback"><intent-filter/></service>'),
            ('<service ', '<other '),
            ('<activity>', '<service android:name=".Other"/><activity>'),
            ('<activity>', '<activity><intent-filter><action android:name="android.intent.action.VIEW"/></intent-filter>'),
            ('<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>', ''),
            ('<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"/>', ''),
            ('MEDIA_PLAYBACK"/>', 'MEDIA_PLAYBACK" android:maxSdkVersion="32"/>'),
        ):
            with self.subTest(old=old, new=new):
                self.write(ANDROID / "AndroidManifest.xml", self.manifest.replace(old, new))
                self.assertEqual(Audit(self.root).run(), 1)

    def test_background_audio_is_an_array_with_no_other_modes(self):
        self.seed()
        path = IOS / "Info.plist"
        for value in ([], ["audio", "location"], ["audio", "audio"], "audio", ["fetch"]):
            with self.subTest(value=value):
                self.write(path, plistlib.dumps({"UIBackgroundModes": value}).decode())
                self.assertEqual(Audit(self.root).run(), 1)
        self.write(path, "<plist><dict>")
        self.assertEqual(Audit(self.root).run(), 1)

    def test_both_app_configurations_need_the_audio_plist(self):
        self.seed()
        path = PROJECT / "project.pbxproj"
        project = (self.root / path).read_text(encoding="utf-8")
        self.write(path, project.replace("EarHaven/Info.plist", "Other.plist", 1))
        audit = Audit(self.root)
        self.assertEqual(audit.run(), 1)
        self.assertEqual(audit.failed, ["iOS: Debug target must use EarHaven/Info.plist"])
        self.write(path, project.replace("name = Release;", "name = Debug;"))
        self.assertEqual(Audit(self.root).run(), 1)

    def test_missing_swiftui_literal_key(self):
        self.seed()
        self.write(IOS / "EarHavenApp.swift", '@main struct EarHavenApp { Text("tab.missing") }')
        audit = Audit(self.root)
        self.assertEqual(audit.run(), 1)
        self.assertEqual(audit.failed, ["iOS: undefined SwiftUI string key: tab.missing"])

    def test_referenced_source_missing_is_pending(self):
        self.seed()
        pbx = self.root / PROJECT / "project.pbxproj"
        self.write(pbx, pbx.read_text(encoding="utf-8") + ' path = "Missing.swift";')
        audit = Audit(self.root)
        self.assertEqual(audit.run(), 2)
        self.assertTrue(any("Missing.swift" in p for p in audit.pending))

    def test_fixture_lengths_and_no_overwrite(self):
        target = self.root / "audio"
        make(target)
        with self.assertRaises(FileExistsError):
            make(target)
        for letter, seconds in (("A", 4), ("B", 9)):
            with wave.open(str(target / letter / "雾 & Tide.wav"), "rb") as wav:
                self.assertEqual(wav.getnframes(), seconds * wav.getframerate())
                self.assertEqual((wav.getnchannels(), wav.getsampwidth()), (1, 2))
        self.assertEqual((target / "B/晴昼.wav").read_bytes(), (target / "B/雾 & Tide.wav").read_bytes())
        self.assertNotEqual((target / "A/雾 & Tide.wav").read_bytes(), (target / "B/雾 & Tide.wav").read_bytes())
        with self.assertRaises(wave.Error):
            wave.open(str(target / "not-audio.wav"), "rb")


if __name__ == "__main__":
    unittest.main()
