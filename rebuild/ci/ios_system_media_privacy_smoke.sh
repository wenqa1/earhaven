#!/usr/bin/env bash
# Observe actual MediaPlayer in a fresh hosted Debug iPhone simulator. No images/log dumps.
set -euo pipefail
[[ "$#" == 2 && "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == macOS ]]
app="$1"; out="$2"
test -d "$app"
mkdir "$out"
printf 'select-simulator\n' > "$out/stage.txt"
fixture="$(mktemp -d "$RUNNER_TEMP/earhaven-system-media.XXXXXX")"
xcrun simctl list devices available -j > "$fixture/devices.json"
device="$(python3 - "$fixture/devices.json" <<'PY'
import json, sys
from pathlib import Path

groups = json.loads(Path(sys.argv[1]).read_text())["devices"]
ios = [key for key in groups if key.startswith("com.apple.CoreSimulator.SimRuntime.iOS-")]
for key in sorted(ios, key=lambda s: tuple(map(int, s.rsplit("iOS-", 1)[1].split("-"))), reverse=True):
    phones = [d for d in groups[key] if d.get("isAvailable") and d["state"] == "Shutdown" and d["name"].startswith("iPhone")]
    if phones:
        print(phones[0]["udid"])
        break
else:
    raise SystemExit("No shut-down iPhone simulator available.")
PY
)"
trap 'xcrun simctl shutdown "$device" >/dev/null 2>&1 || true' EXIT
printf 'boot-simulator\n' > "$out/stage.txt"
xcrun simctl boot "$device"
xcrun simctl bootstatus "$device" -b
id=com.earhaven.rebuild
if xcrun simctl get_app_container "$device" "$id" app >/dev/null 2>&1; then
  printf 'not-clean\n' > "$out/stage.txt"
  exit 1
fi
printf 'install-fixtures\n' > "$out/stage.txt"
xcrun simctl install "$device" "$app"
data="$(xcrun simctl get_app_container "$device" "$id" data)"
library="$data/Library/Application Support/Audio"
mkdir -p "$(dirname "$library")" "$data/tmp"
mkdir "$library"
PYTHONPATH=rebuild/qa python3 -B - "$fixture" <<'PY'
from pathlib import Path
import sys
from make_fixtures import tone

root = Path(sys.argv[1])
tone(root / "a.wav", 330, 18)
tone(root / "b.wav", 440, 24)
PY
for fixture_id in a b; do
    /usr/bin/afconvert -f m4af -d aac -b 64000 \
        "$fixture/$fixture_id.wav" "$fixture/$fixture_id.m4a"
done
PYTHONPATH=rebuild/ci python3 -B - "$fixture" "$library" <<'PY'
from pathlib import Path
import sys
from cover_track import embed

root, library = map(Path, sys.argv[1:])
for index, letter in enumerate("ab", 1):
    source = (root / f"{letter}.m4a").read_bytes()
    name = f"{index:02d}-probe-{letter}.m4a"
    tagged = embed(source, title=f"Synthetic embedded {index}",
                   artist="Synthetic artist", album="Synthetic album")
    (root / name).write_bytes(tagged)
    with (library / name).open("xb") as target:
        target.write(tagged)
PY
printf 'launch-probe\n' > "$out/stage.txt"
xcrun simctl launch "$device" "$id" --earhaven-probe-system-media -AppleLanguages '(en)' -AppleLocale en_US
marker="$data/tmp/earhaven-system-media-proof-stage"
for attempt in {1..65}; do
  phase=""
  if test -f "$marker"; then
    phase="$(cat "$marker")"
  fi
  case "$phase" in
    pass)
      if ! cmp -s "$fixture/01-probe-a.m4a" "$library/01-probe-a.m4a" ||
         ! cmp -s "$fixture/02-probe-b.m4a" "$library/02-probe-b.m4a"; then
        printf 'fixture-changed\n' > "$out/stage.txt"
        exit 1
      fi
      printf 'pass: native MediaPlayer getter; play/pause/paused-next/resume; original fixture bytes unchanged\n' > "$out/stage.txt"
      exit 0
      ;;
    ''|waiting-for-foreground|first-play|first-pause|paused-next|second-play)
      if [[ -n "$phase" ]]; then printf '%s\n' "$phase" > "$out/stage.txt"; fi
      ;;
    fixture-invalid|center-unobservable|unexpected-session|non-generic-payload|transition-unconfirmed|probe-interrupted)
      printf '%s\n' "$phase" > "$out/stage.txt"
      exit 1
      ;;
    *)
      printf 'unrecognized-stage\n' > "$out/stage.txt"
      exit 1
      ;;
  esac
  sleep 1
done
printf 'probe-timeout\n' >> "$out/stage.txt"
exit 1
