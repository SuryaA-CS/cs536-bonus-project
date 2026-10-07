#!/usr/bin/env bash
# Switch the glasses (plugged in over USB) to adb over the network (the phone's hotspot)
# and connect to them. The laptop must be on the same network as the glasses.
# Needed once after every reboot of the glasses (Android 9 has no "Wireless debugging").
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

USB=$(adb devices -l | awk -v g="$GLASS_MODEL_PATTERN" 'NR > 1 && $2 == "device" && $0 ~ g && $1 !~ /:/ { print $1; exit }')
require "glass (USB)" "$USB"
IP=$(adb -s "$USB" shell ip -4 addr show wlan0 | awk '/inet / { sub(/\/.*/, "", $2); print $2; exit }')
if [[ -z "$IP" ]]; then
    echo "error: the glasses have no Wi-Fi address; join them to the same network first." >&2
    exit 1
fi
adb -s "$USB" tcpip 5555
sleep 3
adb connect "$IP:5555"
echo "glasses reachable at $IP:5555 - you can unplug the cable now."
