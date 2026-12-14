#!/usr/bin/env bash
# A clean GitHub-hosted simulator only; no signing, app-private data from other runs or real audio.
set -euo pipefail
[[ "$#" == 2 && "$GITHUB_ACTIONS" == true && "$RUNNER_OS" == macOS ]]
app="$1"; out="$2"
test -d "$app"
mkdir -p "$out"
fixture="$(mktemp -d "$RUNNER_TEMP/earhaven-focused-lyrics.XXXXXX")"
printf "select-simulator\n" > "$out/stage.txt"
xcrun simctl list devices available -j > "$fixture/simulators.json"
device="$(python3 - "$fixture/simulators.json" <<'PY'
import json, sys
groups = json.load(open(sys.argv[1], encoding="utf-8"))["devices"]
ios = [name for name in groups if name.startswith("com.apple.CoreSimulator.SimRuntime.iOS-")]
for name in sorted(ios, key=lambda s: tuple(map(int, s.rsplit("iOS-", 1)[1].split("-"))), reverse=True):
    phones = [d for d in groups[name] if d.get("isAvailable") and d["state"] == "Shutdown" and d["name"].startswith("iPhone")]
    if phones:
        print(next((d for d in phones if "Pro Max" in d["name"]), phones[-1])["udid"])
        break
else:
    raise SystemExit("No shut-down iPhone simulator can be used.")
PY
)"
test -n "$device"
trap 'xcrun simctl shutdown "$device" >/dev/null 2>&1 || true' EXIT
printf "boot-simulator\n" > "$out/stage.txt"
xcrun simctl boot "$device"
xcrun simctl bootstatus "$device" -b
xcrun simctl status_bar "$device" override --time "9:41" --dataNetwork wifi --wifiMode active --wifiBars 3 || true
app_id=com.earhaven.rebuild
# The Actions VM is disposable; refuse rather than uninstall a pre-existing app.
if xcrun simctl get_app_container "$device" "$app_id" app >/dev/null 2>&1; then
  printf "not-clean\n" > "$out/stage.txt"
  exit 1
fi
printf "install-fixtures\n" > "$out/stage.txt"
xcrun simctl install "$device" "$app"
data="$(xcrun simctl get_app_container "$device" "$app_id" data)"
base="$data/Library/Application Support"
library="$base/Audio.LyricsPreview"
input="$data/tmp/earhaven-lyric-preview.lrc"
mkdir -p "$library" "$data/tmp"
PYTHONPATH=rebuild/qa python3 -B - "$fixture" <<'PY'
import sys
from pathlib import Path
from make_fixtures import tone
out = Path(sys.argv[1])
tone(out / "tone.wav", 330, 32)
(out / "cue.lrc").write_text("[00:00.00]雨停在窗边\n[00:03.00]风把这一句留给夜色\n[00:08.00]灯在远处慢慢亮起\n", encoding="utf-8")
PY
cp "$fixture/tone.wav" "$library/01-窗边来信.wav"
cp "$fixture/cue.lrc" "$input"
wait_for_marker() {
  for attempt in {1..40}; do
    if test -f "$1"; then
      grep -qxF passed "$1"
      return
    fi
    sleep 1
  done
  printf "%s\n" "$2" >> "$out/stage.txt"
  phase_file="$data/tmp/earhaven-lyric-proof-stage"
  if test -f "$phase_file"; then
    grep -xE 'fixture-not-ready|seed-(enter|attached|cues-mismatch|verified|cancelled|failed)|reopen-(enter|cues-mismatch|private-cues|item-not-ready|seeking|seek-unconfirmed|sheet-requested|cancelled|failed)' "$phase_file" >> "$out/stage.txt" || true
  fi
  if test -f "$base/MediaCatalog.lyricsPreview.v1.json"; then
    printf "%s\n" "catalog-exists" >> "$out/stage.txt"
  fi
  return 1
}
printf "seed-launch\n" > "$out/stage.txt"
xcrun simctl ui "$device" appearance dark
xcrun simctl launch "$device" "$app_id" --earhaven-seed-lyrics -AppleLanguages '(zh-Hans)' -AppleLocale zh_CN
wait_for_marker "$data/tmp/earhaven-lyric-seed-verified" "seed-marker-missing"
cmp "$input" "$fixture/cue.lrc"
xcrun simctl terminate "$device" "$app_id"
rm "$input"
printf "reopen-and-seek\n" > "$out/stage.txt"
xcrun simctl launch "$device" "$app_id" --earhaven-screenshot-lyrics -AppleLanguages '(zh-Hans)' -AppleLocale zh_CN
wait_for_marker "$data/tmp/earhaven-lyric-cue-verified" "rendered-cue-marker-missing"
cmp "$library/01-窗边来信.wav" "$fixture/tone.wav"
xcrun simctl io "$device" screenshot "$out/earhaven-ios-local-lyrics.png"
printf "pass: seeded; reopened without source; paused; rendered cue; unchanged audio\n" > "$out/stage.txt"
