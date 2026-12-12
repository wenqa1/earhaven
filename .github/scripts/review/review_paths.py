"""Classify changed paths for CI and trusted review automation."""

from pathlib import PurePosixPath
import re


REVIEW_CONTROL_PATHS = frozenset({
    ".github/CODEOWNERS", ".github/dependabot.yml", ".gitignore", ".gitleaks.toml",
    ".gitleaksignore", "AGENTS.md", "SECURITY.md",
})
REVIEW_CONTROL_PREFIXES = (".github/workflows/", ".github/scripts/review/", ".agents/skills/github-maintainer/")
MANIFESTS = frozenset({
    "Package.swift", "Package.resolved", "Podfile", "Podfile.lock", "project.pbxproj",
    "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
    "libs.versions.toml", "gradle-wrapper.properties", "gradle-wrapper.jar",
    "gradle.lockfile", "package.json", "package-lock.json", "requirements.txt",
})
PRIVATE_DIRECTORIES = frozenset({
    ".local", ".gradle", ".kotlin", ".workbuddy", ".codex", "build", "dist", "private", "gh-profile",
    "recordings", "screenshots-private", "xcuserdata",
})
PRIVATE_ROOT_DIRECTORIES = frozenset({"backups", "captures", "logs"})
PRIVATE_SUFFIXES = frozenset({
    ".apk", ".aab", ".ipa", ".jks", ".keystore", ".p12", ".p8", ".pfx", ".mobileprovision", ".provisionprofile",
    ".pem", ".pkey", ".key", ".db", ".sqlite", ".sqlite3", ".db-journal", ".db-wal", ".db-shm",
    ".sqlite-wal", ".sqlite-shm", ".token", ".credential", ".credentials", ".secret", ".dpapi", ".ovpn",
    ".mp3", ".mp2", ".wav", ".wave", ".flac", ".aif", ".aiff", ".aifc", ".dsf", ".dff",
    ".ogg", ".oga", ".opus", ".m4a", ".m4b", ".alac", ".aac", ".mka", ".amr",
    ".ac3", ".ec3", ".eac3", ".ac4", ".ape", ".wma", ".wv", ".mpc", ".tta", ".mid", ".midi",
    ".mp4", ".m4v", ".mkv", ".mov", ".webm", ".zip", ".7z", ".rar", ".tar", ".tgz", ".gz",
    ".har", ".pcap", ".pcapng", ".dmp", ".log", ".bak",
})
PRIVATE_NAMES = re.compile(r"^(?:(?:(?:nas|webdav)[-_])?credentials|secrets)(?:\.|$)")


def valid_path(path: str) -> bool:
    return isinstance(path, str) and bool(path) and not (
        "\\" in path or "\0" in path or any(part in {"", ".", ".."} for part in path.split("/"))
    )


def controls_review(path: str) -> bool:
    return path in REVIEW_CONTROL_PATHS or path.startswith(REVIEW_CONTROL_PREFIXES)


def affects_security(path: str) -> bool:
    name = PurePosixPath(path).name.lower()
    return controls_review(path) or name in {"androidmanifest.xml", "info.plist"} or name.endswith((".entitlements", "backup_rules.xml", "data_extraction_rules.xml")) or any(
        segment in {"auth", "credentials", "keystore", "signing", "privacy"}
        for segment in path.lower().split("/")
    )


def affects_dependencies(path: str) -> bool:
    return PurePosixPath(path).name in MANIFESTS or path.startswith(".github/workflows/") or path == ".github/dependabot.yml"


def affects_core(path: str) -> bool:
    return any(segment in {"playback", "database", "db", "persistence", "player", "persistencecore"} for segment in path.lower().split("/"))


LINT_BASELINE_PATH = ".github/scripts/review/lint_baseline.txt"


def is_documentation(path: str) -> bool:
    return PurePosixPath(path).suffix.lower() in {".md", ".rst", ".adoc"}


def is_lint_baseline_only(paths: list[str]) -> bool:
    """True when the changed paths are the lint baseline plus only documentation.

    This is a strict subset test: the lint baseline must actually be among the
    changed paths, and every changed path must be either the baseline or a
    documentation file. A change set that also touches any other file (for
    example an iOS source file) is never baseline-only, so a mixed change set
    still runs the platform builds it actually affects.
    """
    return LINT_BASELINE_PATH in paths and all(
        path == LINT_BASELINE_PATH or is_documentation(path) for path in paths
    )


def is_translation(path: str) -> bool:
    return bool(re.search(r"/res/values(?:-[^/]+)?/(?:strings|plurals)\.xml$", path)) or path.endswith((".strings", ".stringsdict", ".xcstrings"))


def risk_level(paths: list[str]) -> str:
    if not paths or not all(valid_path(path) for path in paths):
        return "unknown"
    if any(affects_security(path) for path in paths):
        return "critical"
    if any(affects_dependencies(path) or (not is_documentation(path) and affects_core(path)) for path in paths):
        return "high"
    if all(is_documentation(path) or is_translation(path) for path in paths):
        return "low"
    return "medium"


def private_path(path: str) -> bool:
    location = PurePosixPath(path.lower())
    name = location.name
    return bool(
        set(location.parts[:-1]) & PRIVATE_DIRECTORIES
        or (len(location.parts) > 1 and location.parts[0] in PRIVATE_ROOT_DIRECTORIES)
        or location.suffix in PRIVATE_SUFFIXES
        or name in {"local.properties", "key.properties", ".env"}
        or bool(PRIVATE_NAMES.match(name))
        or (name.startswith(".env.") and name != ".env.example")
    )


def platform_requested(platform: str, paths: list[str], exists: bool, *, full: bool) -> bool:
    prefix = f"native/{platform}/"
    platform_paths = [path for path in paths if path.startswith(prefix)]
    if platform_paths and not exists:
        raise ValueError(f"{platform} project entry point is missing after platform changes")
    # A change set that only touches the lint baseline (and documentation) does
    # not need any platform build: the lint gate lives in the Android job, but
    # that job is the one thing that must still run to validate the baseline.
    if not full and is_lint_baseline_only(paths):
        return platform == "android" and exists
    return exists and (
        full
        or any(not is_documentation(path) for path in platform_paths)
        or any(controls_review(path) for path in paths)
    )
