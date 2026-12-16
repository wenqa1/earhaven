#!/usr/bin/env python3
"""Stage an XCTest-only iOS Simulator project from an exact EarHaven revision.

Only a new scratch directory is written. This tool does not boot any device,
build or install an app, change a repository, or run tests.
"""
from pathlib import Path
import re
import shutil
import subprocess

BASE = "7a00f7242f7648f878932450e6a1dd2a4a323cbe"
INTEL_BASE = "479d174d672091f0bd491f8e46d7b830614b3afd"
APP = "812345670000000000000005"
PROJECT = "812345670000000000000001"
PREFIX = "E27BA4C100000000000000"
TARGET = f"{PREFIX}01"
SCHEME = "EarHavenBackupPickerQA"
SOURCE = "BackupPickerCancelUITests.swift"


def replace_one(text, target, new):
    if text.count(target) != 1:
        raise ValueError("scratch project anchor changed: " + target.splitlines()[0])
    return text.replace(target, new, 1)


def scratch_project(text):
    if re.search(PREFIX + r"[0-9A-F]{2}", text):
        raise ValueError("scratch identifiers collide")
    i = lambda n: f"{PREFIX}{n:02X}"
    fields = "\n".join([
        f'        {i(1)} = {{ isa = PBXNativeTarget; buildConfigurationList = {i(9)}; buildPhases = ({i(4)}, {i(5)}, {i(6)}); buildRules = (); dependencies = ({i(12)}); name = {SCHEME}; productName = {SCHEME}; productReference = {i(2)}; productType = "com.apple.product-type.bundle.ui-testing"; }};',
        f'        {i(2)} = {{ isa = PBXFileReference; explicitFileType = wrapper.cfbundle; includeInIndex = 0; path = {SCHEME}.xctest; sourceTree = BUILT_PRODUCTS_DIR; }};',
        f'        {i(3)} = {{ isa = PBXFileReference; lastKnownFileType = sourcecode.swift; path = "QA/{SOURCE}"; sourceTree = "<group>"; }};',
        f'        {i(4)} = {{ isa = PBXSourcesBuildPhase; buildActionMask = 2147483647; files = ({i(7)}); runOnlyForDeploymentPostprocessing = 0; }};',
        f'        {i(5)} = {{ isa = PBXFrameworksBuildPhase; buildActionMask = 2147483647; files = (); runOnlyForDeploymentPostprocessing = 0; }};',
        f'        {i(6)} = {{ isa = PBXResourcesBuildPhase; buildActionMask = 2147483647; files = (); runOnlyForDeploymentPostprocessing = 0; }};',
        f'        {i(7)} = {{ isa = PBXBuildFile; fileRef = {i(3)}; }};',
        f'        {i(8)} = {{ isa = XCBuildConfiguration; buildSettings = {{ GENERATE_INFOPLIST_FILE = YES; IPHONEOS_DEPLOYMENT_TARGET = 16.0; PRODUCT_BUNDLE_IDENTIFIER = com.earhaven.rebuild.backuppicker.qa; PRODUCT_NAME = "$(TARGET_NAME)"; SDKROOT = iphonesimulator; SUPPORTED_PLATFORMS = iphonesimulator; SWIFT_VERSION = 5.0; TARGETED_DEVICE_FAMILY = 1; TEST_TARGET_NAME = EarHaven; }}; name = Debug; }};',
        f'        {i(9)} = {{ isa = XCConfigurationList; buildConfigurations = ({i(8)}); defaultConfigurationIsVisible = 0; defaultConfigurationName = Debug; }};',
        f'        {i(11)} = {{ isa = PBXContainerItemProxy; containerPortal = {PROJECT}; proxyType = 1; remoteGlobalIDString = {APP}; remoteInfo = EarHaven; }};',
        f'        {i(12)} = {{ isa = PBXTargetDependency; target = {APP}; targetProxy = {i(11)}; }};',
    ])
    text = replace_one(text, "    objects = {\n", "    objects = {\n" + fields + "\n")
    text = replace_one(text, f"targets = ({APP});", f"targets = ({APP}, {TARGET});")
    text = replace_one(text, "LastUpgradeCheck = 1600;", f"LastUpgradeCheck = 1600; TargetAttributes = {{ {TARGET} = {{ TestTargetID = {APP}; }}; }};")
    text = replace_one(text, "children = (812345670000000000000003, 812345670000000000000004);",
                       f"children = (812345670000000000000003, 812345670000000000000004, {i(3)});")
    return replace_one(text, "children = (812345670000000000000006);", f"children = (812345670000000000000006, {i(2)});")


def scratch_scheme(text):
    ref = f'<BuildableReference BuildableIdentifier="primary" BlueprintIdentifier="{TARGET}" BuildableName="{SCHEME}.xctest" BlueprintName="{SCHEME}" ReferencedContainer="container:EarHaven.xcodeproj"/>'
    build = f'<BuildActionEntry buildForTesting="YES" buildForRunning="NO" buildForProfiling="NO" buildForArchiving="NO" buildForAnalyzing="NO">{ref}</BuildActionEntry>'
    text = replace_one(text, "        </BuildActionEntries>", f"            {build}\n        </BuildActionEntries>")
    return replace_one(text, "<Testables/>", f'<Testables><TestableReference skipped="NO" parallelizable="NO">{ref}</TestableReference></Testables>')


def git(repo, *args):
    return subprocess.check_output(["git", "-C", str(repo), *args], stderr=subprocess.PIPE, timeout=15)


def stage(repo, scratch, *, base=BASE):
    if base not in (BASE, INTEL_BASE):
        raise ValueError("unreviewed archive revision")
    repo, scratch = repo.resolve(), scratch.resolve()
    if scratch == repo or repo in scratch.parents:
        raise ValueError("scratch destination must be outside the repository")
    if git(repo, "rev-parse", f"{base}^{{commit}}").decode().strip() != base:
        raise ValueError("exact revision unavailable")
    scratch.mkdir()
    archive = git(repo, "archive", "--prefix=rebuild/ios/", base + ":rebuild/ios")
    subprocess.run(["tar", "-xf", "-", "-C", str(scratch)], input=archive,
                   stderr=subprocess.PIPE, timeout=15, check=True)
    ios = scratch / "rebuild/ios"
    xcode = ios / "EarHaven.xcodeproj"
    scheme = xcode / "xcshareddata/xcschemes"
    pbx = xcode / "project.pbxproj"
    (ios / "QA").mkdir()
    shutil.copyfile(Path(__file__).with_name(SOURCE), ios / "QA" / SOURCE)
    candidate_pbx = scratch_project(pbx.read_text())
    candidate_scheme = scratch_scheme((scheme / "EarHaven.xcscheme").read_text())
    pbx.write_text(candidate_pbx)
    (scheme / f"{SCHEME}.xcscheme").write_text(candidate_scheme)
    return xcode
