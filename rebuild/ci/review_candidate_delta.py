"""Offline Git change ledger, separate from packaged release evidence and any release authorization."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re

from release_candidate_evidence import (
    ANDROID_GRADLE, IOS_PROJECT, EvidenceError, check_checkout, declared_version, git,
)

BRANCH = "6.3achonggou"
REVIEWED_BASE = "4ed36df33825d7254ff4b9988dd594a9c9fd072e"
CONFIG = re.compile(r'\bbuildSettings\s*=\s*\{([^{}]*)\}\s*;\s*name\s*=\s*"?([a-zA-Z]+)"?\s*;')
SAFE_PATH = re.compile(r"[-A-Za-z0-9_.@/]+")
LOCK_NAMES = {"gradle.lockfile", "verification-metadata.xml", "Package.resolved"}


def gate_area(path):
    name = path.rsplit("/", 1)[-1]
    if (name.lower().endswith((".jks", ".keystore", ".p12", ".p8", ".pfx", ".mobileprovision", ".provisionprofile"))
            or name in {"key.properties", "signing.properties", "ExportOptions.plist"}):
        return "signing_requires_owner"
    if path.startswith((".github/workflows/", ".github/actions/", ".github/scripts/")):
        return "workflow_review"
    if path.startswith("rebuild/android/") and (name == "AndroidManifest.xml" or "/res/xml/" in path):
        return "permission_review"
    if path.startswith("rebuild/ios/") and (
        name in {"Info.plist", "InfoPlist.strings"}
        or name.endswith(("-Info.plist", ".entitlements", ".xcprivacy"))
    ):
        return "permission_review"
    if name in LOCK_NAMES or name.endswith(".lockfile"):
        return "dependency_lock_requires_owner"
    if path.startswith("rebuild/ci/") and path != "rebuild/ci/review_candidate_delta.py":
        return "workflow_input_review"
    if path.startswith("rebuild/android/") and (
        name in {"gradle.properties", "gradlew", "gradlew.bat", "libs.versions.toml"}
        or name.endswith((".gradle", ".gradle.kts"))
        or "/gradle/wrapper/" in path
    ):
        return "build_configuration_review"
    if path.startswith("rebuild/ios/") and name.endswith((".pbxproj", ".xcconfig", ".xcscheme")):
        return "build_configuration_review"
    return "ordinary_delta"


def changes_from_git(raw):
    if not raw:
        return []
    if len(raw) > 1024 * 1024 or not raw.endswith(b"\0"):
        raise EvidenceError("Unexpected Git delta size or format.")
    parts = raw[:-1].split(b"\0")
    if len(parts) % 2 != 0:
        raise EvidenceError("Unexpected Git delta record.")
    changes = []
    for state, item in zip(parts[::2], parts[1::2]):
        if state not in (b"A", b"M", b"D", b"T") or not item:
            raise EvidenceError("Unsupported Git delta record; review the change directly.")
        path = item.decode("utf-8", errors="surrogateescape")
        changes.append((state.decode("ascii"), path, gate_area(path)))
    return changes


def check_branch(repo, head):
    check_checkout(repo, head)
    if git(repo, "symbolic-ref", "--quiet", "HEAD").strip() != ("refs/heads/" + BRANCH).encode("ascii"):
        raise EvidenceError("Use the exact local redesign branch, not main or a detached checkout.")


def source_versions(repo, head):
    android = git(repo, "cat-file", "blob", f"{head}:{ANDROID_GRADLE}")
    ios = git(repo, "cat-file", "blob", f"{head}:{IOS_PROJECT}").decode("utf-8")
    indexed = {}
    for settings, config in CONFIG.findall(ios):
        if "PRODUCT_BUNDLE_IDENTIFIER" not in settings:
            continue
        if config in indexed:
            raise EvidenceError("More than one iOS target version for the same build configuration.")
        indexed[config] = declared_version("ios-simulator", {IOS_PROJECT: settings.encode("utf-8")})
    if set(indexed) != {"Debug", "Release"}:
        raise EvidenceError("Expected exactly iOS Debug and Release configuration versions.")
    return {"android_default": declared_version("android-debug", {ANDROID_GRADLE: android}),
            "ios_debug": indexed["Debug"], "ios_release": indexed["Release"]}


def ledger(head, versions, changes):
    parity = versions["android_default"] == versions["ios_debug"] == versions["ios_release"]
    items = []
    for state, path, area in changes:
        if area == "ordinary_delta":
            continue
        # Do not share private signing file names or record arbitrary control characters.
        entry = {"change": state, "area": area}
        if area != "signing_requires_owner" and len(path) <= 256 and SAFE_PATH.fullmatch(path):
            entry["repo_path"] = path
        items.append(entry)
    status = "hold" if items or not parity else "source_preflight_pass"
    return {
        "schema_version": 1,
        "source_gate": status,
        "release_decision": "NO-GO",
        "baseline_git_sha": REVIEWED_BASE,
        "candidate_git_sha": head,
        "branch": BRANCH,
        "source_versions": versions,
        "source_version_parity": parity,
        "changes_by_area": dict(Counter(area for _, _, area in changes)),
        "review_required": items,
        "not_authorized": ["dependency_lock_changes", "signing", "distribution", "publishing"],
        "not_checked": ["hosting_workflow_controls", "merged_package_permissions", "resolved_release_dependencies",
                        "artifact_origin", "signing", "device_results"],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path.cwd())
    parser.add_argument("--head", required=True, help="Exact clean redesign branch commit (40 lowercase hex digits)")
    args = parser.parse_args()
    try:
        check_branch(args.repo, args.head)
        git(args.repo, "merge-base", "--is-ancestor", REVIEWED_BASE, args.head)
        raw = git(args.repo, "diff", "--name-status", "-z", "--no-renames", "--no-ext-diff",
                  "--no-textconv", "--ignore-submodules=none", REVIEWED_BASE, args.head, "--")
        output = ledger(args.head, source_versions(args.repo, args.head), changes_from_git(raw))
        check_branch(args.repo, args.head)
    except (EvidenceError, UnicodeError) as error:
        reason = str(error) if isinstance(error, EvidenceError) else "A version source is not valid UTF-8."
        parser.exit(1, f"Ledger not produced: {reason}\n")
    print(json.dumps(output, sort_keys=True, indent=2))
    return 3 if output["source_gate"] == "hold" else 0


if __name__ == "__main__":
    raise SystemExit(main())
