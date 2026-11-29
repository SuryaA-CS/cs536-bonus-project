#!/usr/bin/env bash
# Start SA-ZL AI Notes on both devices (apps must already be installed; see deploy.sh).
#   scripts/launch.sh
#   GLASS_EXTRAS="--es host <phone-ip>" scripts/launch.sh   # skip discovery (phone's IP)
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    echo "Run this script, don't source it:  ${BASH_SOURCE[0]}" >&2
    return 1
fi
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

GLASS=$(find_glass); require glass "$GLASS"
PHONE=$(find_phone)
if [[ -n "$PHONE" ]]; then
    adb -s "$PHONE" shell am start -n edu.purdue.cs536.sgai.phone/.MainActivity >/dev/null
    echo "phone:   started SA-ZL AI Notes ($PHONE)"
else
    echo "phone:   not reachable by adb - open SA-ZL AI Notes on the phone yourself"
fi
# The glasses' power manager force-stops apps while the display is asleep, so wake it first.
adb -s "$GLASS" shell input keyevent KEYCODE_WAKEUP
# shellcheck disable=SC2086 # GLASS_EXTRAS is intentionally word-split into am arguments
adb -s "$GLASS" shell am start -n edu.purdue.cs536.sgai.glass/.MainActivity ${GLASS_EXTRAS:-} >/dev/null
echo "glasses: started SA-ZL AI Notes ($GLASS)"
