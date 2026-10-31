# Shared helpers for the scripts in this directory. Source, don't run.
# Override detection with PHONE_SERIAL / GLASS_SERIAL if you have several devices.

GLASS_MODEL_PATTERN=${GLASS_MODEL_PATTERN:-model:Air[0-9]}

# The phone (any attached device that isn't the glasses), preferring Wi-Fi (ip:port) over USB.
find_phone() {
    if [[ -n "${PHONE_SERIAL:-}" ]]; then echo "$PHONE_SERIAL"; return; fi
    local all
    all=$(adb devices -l | awk -v g="$GLASS_MODEL_PATTERN" 'NR > 1 && $2 == "device" && $0 !~ g { print $1 }')
    { grep ':' <<<"$all" || true; grep -v ':' <<<"$all" || true; } | head -n 1
}

# Glasses, preferring the Wi-Fi (ip:port) connection over USB.
find_glass() {
    if [[ -n "${GLASS_SERIAL:-}" ]]; then echo "$GLASS_SERIAL"; return; fi
    local all
    all=$(adb devices -l | awk -v g="$GLASS_MODEL_PATTERN" 'NR > 1 && $2 == "device" && $0 ~ g { print $1 }')
    { grep ':' <<<"$all" || true; grep -v ':' <<<"$all" || true; } | head -n 1
}

require() {
    local what=$1 serial=$2
    if [[ -z "$serial" ]]; then
        echo "error: no $what found in 'adb devices -l'." >&2
        echo "       Connect it with scripts/wifi-adb.sh (see README), or set ${what^^}_SERIAL=<serial>." >&2
        exit 1
    fi
}
