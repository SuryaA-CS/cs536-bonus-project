#!/usr/bin/env bash
# Build both apps, install them, and start streaming.
#   scripts/deploy.sh                 # auto-detect phone and glasses
#   scripts/deploy.sh --no-build      # reinstall/restart without rebuilding
#   GLASS_EXTRAS="--ei width 640 --ei height 480" scripts/deploy.sh
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

if [[ "${1:-}" != "--no-build" ]]; then
    ./gradlew -q :glass:assembleDebug :phone:assembleDebug
fi

PHONE=$(find_phone); require phone "$PHONE"
GLASS=$(find_glass); require glass "$GLASS"
echo "phone:   $PHONE"
echo "glasses: $GLASS"

adb -s "$PHONE" install -r phone/build/outputs/apk/debug/phone-debug.apk >/dev/null
# -g grants the camera permission up front (there is no easy way to tap "Allow" on the glasses).
adb -s "$GLASS" install -r -g glass/build/outputs/apk/debug/glass-debug.apk >/dev/null
echo "installed both apps"

adb -s "$PHONE" shell am start -S -n edu.purdue.cs536.sgstream.phone/.MainActivity >/dev/null
sleep 1
# The glasses' power manager force-stops apps while the display is asleep, so wake it first.
adb -s "$GLASS" shell input keyevent KEYCODE_WAKEUP
sleep 1
# shellcheck disable=SC2086 # GLASS_EXTRAS is intentionally word-split into am arguments
adb -s "$GLASS" shell am start -S -n edu.purdue.cs536.sgstream.glass/.MainActivity ${GLASS_EXTRAS:-} >/dev/null
echo "started: the phone should show the glasses' camera within a few seconds."
echo "laptop:  laptop/view.sh   (or: python3 laptop/sgstream_client.py --play)"
