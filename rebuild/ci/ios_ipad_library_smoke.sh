#!/usr/bin/env bash
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == macOS && "$#" == 2 ]]
app="$1"; out="$2"
test -d "$app"
mkdir -p "$out"
fixture="$(mktemp -d "$RUNNER_TEMP/earhaven-ipad-library.XXXXXX")"
printf 'select-iPad\n' > "$out/stage.txt"
xcrun simctl list devices available -j > "$fixture/devices.json"
device="$(python3 - "$fixture/devices.json" <<'PY'
import json, sys
devices = json.load(open(sys.argv[1], encoding="utf-8"))["devices"]
names = [n for n in devices if n.startswith("com.apple.CoreSimulator.SimRuntime.iOS-")]
for runtime in sorted(names, key=lambda s: tuple(map(int, s.rsplit("iOS-", 1)[1].split("-"))), reverse=True):
    for device in devices[runtime]:
        if device.get("isAvailable") and device["state"] == "Shutdown" and device["name"].startswith("iPad Pro 13-inch"):
            print(device["udid"])
            break
    else:
        continue
    break
else:
    raise SystemExit("No clean 13-inch iPad Pro simulator")
PY
)"
test -n "$device"
trap 'xcrun simctl shutdown "$device" >/dev/null 2>&1 || true' EXIT
xcrun simctl boot "$device"
xcrun simctl bootstatus "$device" -b
app_id=com.earhaven.rebuild
if xcrun simctl get_app_container "$device" "$app_id" app >/dev/null 2>&1; then
  printf 'dirty-fixture\n' > "$out/stage.txt"
  exit 1
fi
xcrun simctl install "$device" "$app"
data="$(xcrun simctl get_app_container "$device" "$app_id" data)"
library="$data/Library/Application Support/Audio"
mkdir -p "$library" "$data/tmp"
PYTHONPATH=rebuild/qa python3 -B - "$fixture" <<'PY'
import sys
from pathlib import Path
from make_fixtures import tone
dest = Path(sys.argv[1])
tone(dest / "01-夜航来信.wav", 330, 32)
tone(dest / "02-夜航回响.wav", 440, 26)
PY
cp "$fixture/"*.wav "$library/"
touch "$data/tmp/earhaven-ipad-proof-enabled"
xcrun simctl ui "$device" appearance light
xcrun simctl status_bar "$device" override --time "9:41" --dataNetwork wifi || true
printf 'launch-isolated-iPad\n' > "$out/stage.txt"
xcrun simctl launch "$device" "$app_id" --earhaven-screenshot-ipad-library -AppleLanguages '(zh-Hans)' -AppleLocale zh_CN
for attempt in {1..35}; do
  test -f "$data/tmp/earhaven-ipad-library-pane-verified" && break
  sleep 1
done
grep -qxF passed "$data/tmp/earhaven-ipad-library-pane-verified"
cmp "$fixture/01-夜航来信.wav" "$library/01-夜航来信.wav"
cmp "$fixture/02-夜航回响.wav" "$library/02-夜航回响.wav"
xcrun simctl io "$device" screenshot "$out/earhaven-ipad-wide-library.png"
printf 'pass: rendered wide native pane with actual current and pending synthetic tracks\n' > "$out/stage.txt"
