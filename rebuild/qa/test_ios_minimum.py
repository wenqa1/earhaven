"""Synthetic iOS 16.0 gate fixtures: successful parsing is not native build evidence."""

import json
from pathlib import Path
import plistlib
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
from check_ios_minimum import check_package, check_settings

PLIST = {
    "CFBundleIdentifier": "com.earhaven.rebuild",
    "CFBundlePackageType": "APPL",
    "CFBundleSupportedPlatforms": ["iPhoneSimulator"],
    "MinimumOSVersion": "16.0",
}
SETTINGS = {
    "CONFIGURATION": "Debug",
    "PLATFORM_NAME": "iphonesimulator",
    "PRODUCT_BUNDLE_IDENTIFIER": "com.earhaven.rebuild",
    "IPHONEOS_DEPLOYMENT_TARGET": "16.0",
}


def resolved(values):
    return json.dumps([{"target": "EarHaven", "buildSettings": values}]).encode()


class IOSMinimumTests(unittest.TestCase):
    def test_real_plist_formats_and_platform_identity(self):
        check_package(plistlib.dumps(PLIST, fmt=plistlib.FMT_BINARY), "iphonesimulator")
        device = dict(PLIST, CFBundleSupportedPlatforms=["iPhoneOS"])
        check_package(plistlib.dumps(device, fmt=plistlib.FMT_XML), "iphoneos")
        with self.assertRaisesRegex(ValueError, "built EarHaven app"):
            check_package(plistlib.dumps(device), "iphonesimulator")

    def test_new_floor_is_exact_and_missing_minimum_is_rejected(self):
        for value in ("16.2", "16", "16.0.0", "15.0", 16, True):
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, "MinimumOSVersion"):
                check_package(plistlib.dumps(dict(PLIST, MinimumOSVersion=value)), "iphonesimulator")
        missing = {key: value for key, value in PLIST.items() if key != "MinimumOSVersion"}
        with self.assertRaisesRegex(ValueError, "MinimumOSVersion"):
            check_package(plistlib.dumps(missing), "iphonesimulator")

    def test_source_plist_other_bundle_and_malformed_plist_rejected(self):
        with self.assertRaisesRegex(ValueError, "built EarHaven app"):
            check_package(plistlib.dumps({"UIBackgroundModes": ["audio"]}), "iphonesimulator")
        wrong = dict(PLIST, CFBundleIdentifier="com.pcxx.earhaven.ios")
        with self.assertRaisesRegex(ValueError, "built EarHaven app"):
            check_package(plistlib.dumps(wrong), "iphonesimulator")
        with self.assertRaisesRegex(ValueError, "Unreadable built Info.plist"):
            check_package(b"<not-closed", "iphonesimulator")

    def test_effective_debug_release_and_device_settings(self):
        check_settings(resolved(SETTINGS), "Debug", "iphonesimulator")
        release = dict(SETTINGS, CONFIGURATION="Release", PLATFORM_NAME="iphoneos")
        check_settings(resolved(release), "Release", "iphoneos")

    def test_release_regression_and_debug_substitution_fail(self):
        stale = dict(SETTINGS, CONFIGURATION="Release", IPHONEOS_DEPLOYMENT_TARGET="16.2")
        with self.assertRaisesRegex(ValueError, "IPHONEOS_DEPLOYMENT_TARGET"):
            check_settings(resolved(stale), "Release", "iphonesimulator")
        with self.assertRaisesRegex(ValueError, "CONFIGURATION"):
            check_settings(resolved(SETTINGS), "Release", "iphonesimulator")
        with self.assertRaisesRegex(ValueError, "PLATFORM_NAME"):
            check_settings(resolved(SETTINGS), "Debug", "iphoneos")

    def test_wrong_missing_or_ambiguous_xcode_target_rejected(self):
        for obj in ({}, [], [{"target": "EarHavenCore", "buildSettings": SETTINGS}],
                    [{"target": "EarHaven", "buildSettings": SETTINGS}] * 2):
            with self.subTest(obj=obj), self.assertRaises(ValueError):
                check_settings(json.dumps(obj).encode(), "Debug", "iphonesimulator")


if __name__ == "__main__":
    unittest.main()
