#!/usr/bin/env bash
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == macOS && "$#" == 2 ]]
app="$1"; out="$2"
test -d "$app"
mkdir -p "$out"
xcrun simctl list devices available -j > "$RUNNER_TEMP/eh-appearance-devices.json"
device="$(python3 - "$RUNNER_TEMP/eh-appearance-devices.json" <<'PY'
import json, sys
runtimes = json.load(open(sys.argv[1], encoding="utf-8"))["devices"]
names = [name for name in runtimes if name.startswith("com.apple.CoreSimulator.SimRuntime.iOS-")]
for name in sorted(names, key=lambda s: tuple(map(int, s.rsplit("iOS-", 1)[1].split("-"))), reverse=True):
    phones = [d for d in runtimes[name] if d.get("isAvailable") and d["state"] == "Shutdown" and d["name"].startswith("iPhone")]
    if phones:
        print(next((d for d in phones if "Pro Max" in d["name"]), phones[0])["udid"])
        break
else:
    raise SystemExit("No clean iPhone simulator")
PY
)"
app_id=com.earhaven.rebuild
test -n "$device"
trap 'xcrun simctl shutdown "$device" >/dev/null 2>&1 || true' EXIT
xcrun simctl boot "$device"
xcrun simctl bootstatus "$device" -b
if xcrun simctl get_app_container "$device" "$app_id" app >/dev/null 2>&1; then
    printf 'dirty-simulator\n' > "$out/stage.txt"
    exit 1
fi
xcrun simctl install "$device" "$app"
container="$(xcrun simctl get_app_container "$device" "$app_id" data)"
mkdir -p "$container/tmp"
touch "$container/tmp/eh-appearance-opt-in"
xcrun simctl status_bar "$device" override --time "9:41" --dataNetwork wifi || true
for item in 'mist pine light' 'recordRoom amber dark' 'minimal graphite light'; do
    read -r style palette mode <<< "$item"
    printf 'check %s\n' "$item" > "$out/stage.txt"
    rm -f "$container/tmp/eh-appearance-mounted"
    xcrun simctl ui "$device" appearance "$mode"
    xcrun simctl launch --terminate-running-process "$device" "$app_id" \
        --earhaven-screenshot-settings --earhaven-appearance-proof \
        -appearance.style "$style" -appearance.palette "$palette" -AppleLanguages '(zh-Hans)' -AppleLocale zh_CN
    for _ in {1..35}; do
        test -f "$container/tmp/eh-appearance-mounted" && break
        sleep 1
    done
    grep -qxF "$item" "$container/tmp/eh-appearance-mounted"
    sleep 2
    xcrun simctl io "$device" screenshot "$out/$style-$palette-$mode.png"
done
printf 'pass: native settings mounted with three chosen display defaults; UI interaction and persistence are not covered\n' > "$out/stage.txt"
