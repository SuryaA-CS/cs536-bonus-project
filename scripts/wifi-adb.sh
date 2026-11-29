#!/usr/bin/env bash
# Connect the phone and the glasses to adb over Wi-Fi, so no cables (or usbipd) are needed for
# deploying. Shared by all three projects (smartglass-stream, ai-application, partC); each has a
# scripts/wifi-adb.sh that runs this one. Works on whatever network the laptop shares with the devices (any Wi-Fi, or the
# phone's hotspot): addresses are read from the devices, never configured.
#
#   scripts/wifi-adb.sh            (from bonus_project/, or <project>/scripts/wifi-adb.sh)
#
# 1. Every phone/glasses currently on USB is switched to adb over the network ("adb tcpip") and
#    connected over Wi-Fi; afterwards you can unplug it. Needed once after each reboot of a
#    device, because adb goes back to USB-only on reboot.
# 2. Devices set up before but not on USB now are reconnected (e.g. after the laptop or the adb
#    server restarted): at their last address, or found by scanning the laptop's networks.
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    echo "Run this script, don't source it:  ${BASH_SOURCE[0]}" >&2
    return 1
fi
set -euo pipefail
cd "$(dirname "$0")"

PORT=5555
SAVED=.wifi-devices   # "ip:port model" per line (in bonus_project/scripts/); gitignored
touch "$SAVED"

# The laptop's IPv4 networks (first three octets), most likely first: on WSL, Windows' adapters
# that have a gateway (its Wi-Fi), then the rest, then WSL's own.
laptop_prefixes() {
    {
        if command -v ipconfig.exe >/dev/null 2>&1; then
            ipconfig.exe 2>/dev/null | tr -d '\r' | awk -F': ' '
                /IPv4 Address/ { ip = $2 }
                /Default Gateway/ { if (ip != "") { if ($2 ~ /[0-9]/) print ip; else other = other ip "\n"; ip = "" } }
                END { printf "%s", other }'
        fi
        ip -4 -o addr show 2>/dev/null | awk '{ sub(/\/.*/, "", $4); print $4 }'
    } | awk -F. 'NF == 4 && $1 != "127" { p = $1 "." $2 "." $3; if (!seen[p]++) print p }'
}

# A device's Wi-Fi and hotspot addresses, one per line, those on one of the laptop's networks
# first. (A phone hosting a hotspot can also be on another Wi-Fi: wlan0 is then that network and
# the hotspot is wlan1/wlan2/ap0; the laptop needs the one it shares.) Retries briefly: right
# after another device's adb restart, a USB device can refuse a command for a moment.
# (</dev/null: adb shell would otherwise eat the stdin of the loops below.)
device_ips() {
    local out="" mine
    for _ in 1 2 3; do
        out=$(adb -s "$1" shell ip -4 -o addr show </dev/null 2>/dev/null | tr -d '\r' |
            awk '$2 ~ /^(wlan|ap|swlan|softap)/ { sub(/\/.*/, "", $4); print $4 }')
        [[ -n "$out" ]] && break
        sleep 1
    done
    [[ -z "$out" ]] && return 0
    mine=$(laptop_prefixes)
    awk -F. -v mine="$mine" 'BEGIN { n = split(mine, p, "\n"); for (i = 1; i <= n; i++) ours[p[i]] = 1 }
        { if (($1 "." $2 "." $3) in ours) print; else rest = rest $0 "\n" }
        END { printf "%s", rest }' <<<"$out"
}

device_model() {
    adb -s "$1" shell getprop ro.product.model </dev/null 2>/dev/null | tr -d '\r'
}

is_connected() {
    [[ "$(adb -s "$1" get-state 2>/dev/null)" == "device" ]]
}

# Connects to ip:port; $2 tries (default 6: right after "adb tcpip", the device takes a few
# seconds to restart adb in network mode).
connect() {
    for _ in $(seq 1 "${2:-6}"); do
        # An unreachable address otherwise waits out a long TCP timeout on every try.
        timeout 5 adb connect "$1" >/dev/null 2>&1 || true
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
    mapfile -t ips < <(device_ips "$serial")
    if [[ ${#ips[@]} -eq 0 ]]; then
        echo "$model ($serial): no Wi-Fi address. Join it to the same network as this laptop." >&2
        failed=1
        continue
    fi
    already=""
    for ip in "${ips[@]}"; do
        is_connected "$ip:$PORT" && already="$ip:$PORT" && break
    done
    if [[ -n "$already" ]]; then
        echo "$model: already on Wi-Fi at $already"
        continue
    fi
    echo "$model: switching to adb over Wi-Fi (${ips[*]})..."
    adb -s "$serial" tcpip "$PORT" >/dev/null
    sleep 3
    target=""
    tries=6  # the first address waits for adb to restart; the others are a quick check
    for ip in "${ips[@]}"; do
        if connect "$ip:$PORT" "$tries"; then
            target="$ip:$PORT"
            break
        fi
        tries=1
    done
    if [[ -n "$target" ]]; then
        echo "$model: connected at $target"
    else
        echo "$model: couldn't reach ${ips[*]} on port $PORT. Is this laptop on the same network as the device?" >&2
        failed=1
    fi
done

on_wifi() {  # is a device of this model connected over Wi-Fi?
    adb devices -l | awk 'NR > 1 && $1 ~ /:/ && $2 == "device"' | grep -q "model:${1// /_}\b"
}

# Hosts on one of the laptop's networks (a /24) with adb's port open. The probes run in
# parallel; 3 s each because glasses in Wi-Fi power save can take over a second to answer.
scan_for_adb() {
    local i
    for i in $(seq 1 254); do
        (timeout 3 bash -c "</dev/tcp/$1.$i/$PORT" 2>/dev/null && echo "$1.$i:$PORT") &
    done 2>/dev/null
    wait 2>/dev/null
}

# 2. Reconnect devices set up earlier. The saved address is only a hint: if the device isn't
#    there (another network, a new DHCP lease), look for it on whatever network the laptop is on.
missing=()
while read -r target model; do
    [[ -z "$target" ]] && continue
    is_connected "$target" && continue
    on_wifi "$model" && continue  # already connected at another address
    if connect "$target" 1; then
        echo "$model: reconnected at $target"
    else
        missing+=("$model")
    fi
done < <(cat "$SAVED")
if [[ ${#missing[@]} -gt 0 ]]; then
    echo "looking for ${missing[*]} on this laptop's networks..."
    for prefix in $(laptop_prefixes); do
    [[ ${#missing[@]} -eq 0 ]] && break
    while read -r found; do
        is_connected "$found" && continue
        timeout 5 adb connect "$found" >/dev/null 2>&1 || true
        is_connected "$found" || continue
        model=$(device_model "$found")
        keep=false
        for i in "${!missing[@]}"; do
            if [[ "${missing[$i]}" == "$model" ]]; then
                keep=true
                unset 'missing[i]'
            fi
        done
        if $keep; then
            echo "$model: found at $found"
        else
            adb disconnect "$found" >/dev/null 2>&1 || true  # someone else's device
        fi
    done < <(scan_for_adb "$prefix")
    done
fi
for model in "${missing[@]}"; do
    echo "$model: not found on this laptop's networks (rebooted, asleep, or on another network?)." >&2
    echo "    Plug it in by USB (and usbipd attach on WSL), then run this again." >&2
    failed=1
done

# 3. Prefer each device's address on the laptop's own network (e.g. a saved address on another
#    Wi-Fi works only while the phone stays on it; its hotspot address always does).
while read -r target; do
    best=$(device_ips "$target" | head -n 1)
    [[ -z "$best" || "$best:$PORT" == "$target" ]] && continue
    if connect "$best:$PORT" 1; then
        adb disconnect "$target" >/dev/null 2>&1 || true
        echo "$(device_model "$best:$PORT"): moved to $best:$PORT (on this laptop's network)"
    fi
done < <(adb devices | awk 'NR > 1 && $1 ~ /:/ && $2 == "device" { print $1 }')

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
