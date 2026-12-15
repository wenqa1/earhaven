#!/bin/bash
# Opt-in Apple SDK / offline synthetic proof only. No player starts and no remote steps.
set -euo pipefail
if [[ "$(uname -s)" != Darwin ]] || ! command -v xcrun >/dev/null 2>&1; then
    printf '%s\n' 'APPLE_SDK_PROOF_NOT_RUN: needs macOS with Xcode and the iOS Simulator SDK.' >&2
    exit 77
fi
support="$(cd -- "$(dirname -- "$0")" && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/earhaven-eq-apple.XXXXXXXX")"
cleanup() {
    rm -f -- "$work/proof"
    rmdir -- "$work"
}
trap cleanup EXIT

xcrun swiftc --version
sdk="$(xcrun --sdk iphonesimulator --show-sdk-path)"
printf 'Apple Simulator SDK version: %s\n' "$(xcrun --sdk iphonesimulator --show-sdk-version)"
platform="$(uname -m)-apple-ios16.0-simulator"
sources=("$support/LocalPCMEqualizer.swift" "$support/LocalPCMEqualizerAttachment.swift" "$support/LocalPCMEqualizerAppleProof.swift")
xcrun --sdk iphonesimulator swiftc -swift-version 5 -parse-as-library -typecheck \
    -D EARHAVEN_EQ_APPLE_PROOF -target "$platform" -sdk "$sdk" "${sources[@]}"
printf 'APPLE_SDK_TYPECHECK_PASS target=%s\n' "$platform"
xcrun --sdk macosx swiftc -swift-version 5 -O -parse-as-library -D EARHAVEN_EQ_APPLE_PROOF \
    "${sources[@]}" -o "$work/proof"
"$work/proof"
