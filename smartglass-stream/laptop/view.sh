#!/usr/bin/env bash
# Show the live stream relayed by the phone.
#   laptop/view.sh              # over the phone's USB cable (adb forward)
#   laptop/view.sh 10.0.0.5     # over the network, using the phone's IP
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh
PORT=9000

if [[ $# -ge 1 ]]; then
    HOST=$1
else
    PHONE=$(find_phone); require phone "$PHONE"
    adb -s "$PHONE" forward tcp:$PORT tcp:$PORT >/dev/null
    HOST=127.0.0.1
fi

echo "playing tcp://$HOST:$PORT (close the window or Ctrl+C to stop)"
exec ffplay -hide_banner -loglevel warning \
    -fflags nobuffer -flags low_delay -framedrop -probesize 32 -analyzeduration 0 \
    -f h264 -framerate 30 -window_title "Smart glass stream" "tcp://$HOST:$PORT"
