#!/usr/bin/env bash
# Connect the phone and the glasses to adb over Wi-Fi, so no cables (or usbipd) are needed for
# deploying. The laptop must be on the same network as the devices (Wi-Fi or the phone's hotspot).
#
#   scripts/wifi-adb.sh
#
# 1. Every phone/glasses currently on USB is switched to adb over the network ("adb tcpip") and
#    connected over Wi-Fi; afterwards you can unplug it. Needed once after each reboot of a
#    device, because adb goes back to USB-only on reboot.
# 2. Devices set up before but not on USB now are simply reconnected (e.g. after the laptop or
#    the adb server restarted).
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    echo "Run this script, don't source it:  ${BASH_SOURCE[0]}" >&2
    return 1
fi
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

PORT=5555
SAVED=scripts/.wifi-devices   # "ip:port model" per line; gitignored
touch "$SAVED"

# IPv4 address of a device on its Wi-Fi network, or on its hotspot if it is hosting one.
# (</dev/null: adb shell would otherwise eat the stdin of the loops below.)
device_ip() {
    adb -s "$1" shell ip -4 -o addr show </dev/null 2>/dev/null | tr -d '\r' |
        awk '$2 ~ /^(wlan|ap|swlan|softap)/ { sub(/\/.*/, "", $4); print $4; exit }'
}

device_model() {
    adb -s "$1" shell getprop ro.product.model </dev/null 2>/dev/null | tr -d '\r'
}

is_connected() {
    [[ "$(adb -s "$1" get-state 2>/dev/null)" == "device" ]]
}

# Connects to ip:port, retrying while the device restarts adb in network mode.
connect() {
    for _ in 1 2 3 4 5 6; do
        adb connect "$1" >/dev/null 2>&1 || true
        is_connected "$1" && return 0
        sleep 2
    done
    return 1
}

failed=0

# 1. Switch USB-attached devices to Wi-Fi.
mapfile -t usb_devices < <(adb devices | awk 'NR > 1 && $2 == "device" && $1 !~ /:/ { print $1 }')
for serial in "${usb_devices[@]}"; do
    model=$(device_model "$serial")
    ip=$(device_ip "$serial")
    if [[ -z "$ip" ]]; then
        echo "$model ($serial): no Wi-Fi address. Join it to the same network as this laptop." >&2
        failed=1
        continue
    fi
    target="$ip:$PORT"
    if is_connected "$target"; then
        echo "$model: already on Wi-Fi at $target"
        continue
    fi
    echo "$model: switching to adb over Wi-Fi at $target..."
    adb -s "$serial" tcpip "$PORT" >/dev/null
    sleep 3
    if connect "$target"; then
        echo "$model: connected at $target"
    else
        echo "$model: couldn't reach $target. Is this laptop on the same network as the device?" >&2
        failed=1
    fi
done

# 2. Reconnect devices set up earlier that aren't connected now.
while read -r target model; do
    [[ -z "$target" ]] && continue
    is_connected "$target" && continue
    if connect "$target"; then
        echo "$model: reconnected at $target"
    else
        echo "$model: not reachable at $target (rebooted, asleep, or on another network?)." >&2
        echo "    Plug it in by USB (and usbipd attach on WSL), then run this again." >&2
        failed=1
    fi
done < <(cat "$SAVED")

# Remember every device now on Wi-Fi (one entry per model).
while read -r target; do
    model=$(device_model "$target")
    { grep -vF " $model" "$SAVED" || true; echo "$target $model"; } > "$SAVED.tmp"
    mv "$SAVED.tmp" "$SAVED"
done < <(adb devices | awk 'NR > 1 && $1 ~ /:/ && $2 == "device" { print $1 }')

echo
echo "On adb over Wi-Fi:"
connected=$(while read -r target; do echo "  $(device_model "$target")  $target"; done < \
    <(adb devices | awk 'NR > 1 && $1 ~ /:/ && $2 == "device" { print $1 }'))
echo "${connected:-  (none)}"
if [[ $failed -eq 0 && -n "$connected" ]]; then
    echo "You can unplug the cables. Re-run this after a device reboots or after restarting the laptop."
else
    exit 1
fi
