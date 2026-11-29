#!/usr/bin/env bash
# Build both apps, install them, and launch them.
#   scripts/deploy.sh             # build + install + launch
#   scripts/deploy.sh --no-build  # install + launch the last build
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    echo "Run this script, don't source it:  ${BASH_SOURCE[0]}" >&2
    return 1
fi
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

if [[ "${1:-}" != "--no-build" ]]; then
    echo "building..."
    ./gradlew -q :glass:assembleDebug :phone:assembleDebug
fi

PHONE=$(find_phone); require phone "$PHONE"
GLASS=$(find_glass); require glass "$GLASS"

# The phone APK is large (~49 MB, mostly the Anthropic SDK) and its transfer occasionally
# stalls over USB/IP. A good install takes ~10 s, so give up after 45 s and retry rather than
# hang. (Connecting the phone over Wi-Fi instead avoids the stalls; see README.)
install_apk() {
    local serial=$1 apk=$2 what=$3 extra=${4:-}
    for attempt in 1 2 3; do
        echo "installing on $what ($serial)... ${attempt}/3"
        # shellcheck disable=SC2086 # $extra is an optional flag
        if timeout 45 adb -s "$serial" install -r $extra "$apk" >/dev/null; then
            return 0
        fi
        echo "  install stalled or failed; retrying" >&2
    done
    echo "error: could not install on $what. Check the device's screen for a prompt." >&2
    exit 1
}
# -g grants runtime permissions up front: the microphone on the phone (for voice requests), and
# the camera and microphone on the glasses (no easy way to tap "Allow" there).
install_apk "$PHONE" phone/build/outputs/apk/debug/phone-debug.apk phone -g
install_apk "$GLASS" glass/build/outputs/apk/debug/glass-debug.apk glasses -g
scripts/launch.sh
