#!/usr/bin/env bash
# Copy a video run's trace from the glasses into partC_video_streaming/runs/<name>/glasses/, then
# recompute the run's metrics and plots. For runs saved while the glasses couldn't be reached
# (flat battery, asleep, off the network): their trace stays on the glasses until pulled.
#   partC/scripts/pull_glasses.sh <run-name>
# (AI runs can't be recovered this way: the glasses keep that trace in memory until the session
# ends and send it through the phone.)
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    echo "Run this script, don't source it:  ${BASH_SOURCE[0]}" >&2
    return 1
fi
set -euo pipefail
source "$(dirname "$0")/common.sh"

RUN=${1:-}
DIR="$PARTC/partC_video_streaming/runs/$RUN"
[[ -n "$RUN" && -d "$DIR" ]] || { echo "usage: $0 <video run name>   (a folder in partC_video_streaming/runs/)" >&2; exit 1; }
GLASS=$(find_glass)
require glass "$GLASS"
if ! timeout 5 adb -s "$GLASS" shell echo ok >/dev/null 2>&1; then
    echo "error: the glasses ($GLASS) aren't answering. Wake them, or run scripts/wifi-adb.sh." >&2
    exit 1
fi

PKG=edu.purdue.cs536.sgstream.glass
REMOTE="files/traces/$RUN"
files=$(adb -s "$GLASS" shell run-as "$PKG" ls "$REMOTE" 2>/dev/null | tr -d '\r') || true
if [[ -z "$files" ]]; then
    echo "no trace for '$RUN' on the glasses (already pulled, or the glasses app wasn't tracing)" >&2
    exit 1
fi
mkdir -p "$DIR/glasses"
for f in $files; do
    adb -s "$GLASS" exec-out run-as "$PKG" cat "$REMOTE/$f" > "$DIR/glasses/$f"
    echo "  $f ($(wc -l < "$DIR/glasses/$f") lines)"
done
adb -s "$GLASS" shell run-as "$PKG" rm -r "$REMOTE" >/dev/null 2>&1 || true
echo "pulled into $DIR/glasses/; recomputing metrics..."
"$UV" run "$PARTC/partC_video_streaming/scripts/plot_run.py" "$RUN" 2>&1 | grep -v "^Installed"
