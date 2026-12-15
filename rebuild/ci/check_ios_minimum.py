"""Verify EarHaven's declared iOS 16.0 floor from Xcode output; does not run the app."""

import argparse
import json
from pathlib import Path
import plistlib
import sys
from xml.parsers.expat import ExpatError

MINIMUM = "16.0"
BUNDLE = "com.earhaven.rebuild"
PLATFORMS = {"iphonesimulator": "iPhoneSimulator", "iphoneos": "iPhoneOS"}
MAX_INPUT = 2 * 1024 * 1024


def check_package(data, platform):
    try:
        info = plistlib.loads(data)
    except (ValueError, TypeError, OverflowError, RecursionError, ExpatError, UnicodeError):
        raise ValueError("Unreadable built Info.plist") from None
    if (
        not isinstance(info, dict)
        or info.get("CFBundleIdentifier") != BUNDLE
        or info.get("CFBundlePackageType") != "APPL"
        or info.get("CFBundleSupportedPlatforms") != [PLATFORMS[platform]]
    ):
        raise ValueError("Expected the built EarHaven app for " + platform)
    if info.get("MinimumOSVersion") != MINIMUM:
        raise ValueError("Expected built Info.plist MinimumOSVersion exactly " + MINIMUM)


def check_settings(data, configuration, platform):
    try:
        rows = json.loads(data)
    except (ValueError, UnicodeError, RecursionError):
        raise ValueError("Unreadable xcodebuild -showBuildSettings -json output") from None
    if not isinstance(rows, list):
        raise ValueError("Expected xcodebuild build-settings array")
    candidates = [
        entry.get("buildSettings") for entry in rows
        if isinstance(entry, dict) and entry.get("target") == "EarHaven"
    ]
    if len(candidates) != 1 or not isinstance(candidates[0], dict):
        raise ValueError("Expected one EarHaven app target in resolved build settings")
    actual = candidates[0]
    expected = {
        "CONFIGURATION": configuration,
        "PLATFORM_NAME": platform,
        "PRODUCT_BUNDLE_IDENTIFIER": BUNDLE,
        "IPHONEOS_DEPLOYMENT_TARGET": MINIMUM,
    }
    for key, required in expected.items():
        if actual.get(key) != required:
            raise ValueError(f"Expected resolved {key}={required} for {configuration}/{platform}")


def read_for_check(path):
    with path.open("rb") as source:
        data = source.read(MAX_INPUT + 1)
    if not data or len(data) > MAX_INPUT:
        raise ValueError("Verification input empty or oversized")
    return data


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    package = modes.add_parser("package", help="Read Xcode's built .app, not its source plist")
    package.add_argument("app", type=Path)
    settings = modes.add_parser("settings", help="Read resolved Xcode JSON; check each configuration")
    settings.add_argument("json_file", type=Path)
    settings.add_argument("--configuration", required=True, choices=("Debug", "Release"))
    for mode in (package, settings):
        mode.add_argument("--platform", required=True, choices=tuple(PLATFORMS))
    args = parser.parse_args(argv)
    try:
        if args.mode == "package":
            if args.app.suffix != ".app" or not args.app.is_dir():
                raise ValueError("Supply a built .app directory; source Info.plist is not evidence")
            check_package(read_for_check(args.app / "Info.plist"), args.platform)
            print(f"EarHaven {args.platform} package [MinimumOSVersion={MINIMUM}]. Metadata only.")
        else:
            check_settings(read_for_check(args.json_file), args.configuration, args.platform)
            print(f"EarHaven {args.configuration}/{args.platform} IPHONEOS_DEPLOYMENT_TARGET={MINIMUM}. Settings only.")
    except (ValueError, OSError) as error:
        print(f"iOS deployment check failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
