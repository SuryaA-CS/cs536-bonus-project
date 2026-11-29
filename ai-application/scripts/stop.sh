#!/usr/bin/env bash
# Close SA-ZL AI Notes on both devices.
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    echo "Run this script, don't source it:  ${BASH_SOURCE[0]}" >&2
    return 1
fi
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh
GLASS=$(find_glass); PHONE=$(find_phone)
[[ -n "$GLASS" ]] && adb -s "$GLASS" shell am force-stop edu.purdue.cs536.sgai.glass
[[ -n "$PHONE" ]] && adb -s "$PHONE" shell am force-stop edu.purdue.cs536.sgai.phone
echo "stopped"
