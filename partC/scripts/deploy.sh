#!/usr/bin/env bash
# Build the SA-ZL Evaluation app and install it on the phone.
#   partC/scripts/deploy.sh             # build + install
#   partC/scripts/deploy.sh --no-build  # install the last build
# The apps under test are installed by smartglass-stream/scripts/deploy.sh and
# ai-application/scripts/deploy.sh.
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    echo "Run this script, don't source it:  ${BASH_SOURCE[0]}" >&2
    return 1
fi
set -euo pipefail
source "$(dirname "$0")/common.sh"

if [[ "${1:-}" != "--no-build" ]]; then
    echo "building the SA-ZL Evaluation app..."
    (cd "$PARTC/evaluation-app" && ./gradlew -q :app:assembleDebug)
fi
PHONE=$(find_phone_partc); require phone "$PHONE"
echo "installing on the phone ($PHONE)..."
timeout 120 adb -s "$PHONE" install -r "$PARTC/evaluation-app/app/build/outputs/apk/debug/app-debug.apk" >/dev/null
echo "installed. Open SA-ZL Evaluation on the phone; copy runs to the laptop with partC/scripts/pull_runs.sh"
