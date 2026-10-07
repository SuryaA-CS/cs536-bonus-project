#!/usr/bin/env bash
# Stop streaming on both devices.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh
GLASS=$(find_glass); PHONE=$(find_phone)
[[ -n "$GLASS" ]] && adb -s "$GLASS" shell am force-stop edu.purdue.cs536.sgstream.glass
[[ -n "$PHONE" ]] && adb -s "$PHONE" shell am force-stop edu.purdue.cs536.sgstream.phone
echo "stopped"
