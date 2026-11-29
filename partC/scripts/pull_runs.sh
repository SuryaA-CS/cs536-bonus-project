#!/usr/bin/env bash
# Copy evaluation runs from the phone (where the SA-ZL Evaluation app stores them) into
# partC_video_streaming/runs/ and partC_ai_application/runs/, then compute each run's
# metrics.json and per-run plots.
#   partC/scripts/pull_runs.sh            # every finished run not on the laptop yet
#   partC/scripts/pull_runs.sh --list     # just list the runs on the phone
#   partC/scripts/pull_runs.sh --delete   # also delete the phone's copy once copied
# The phone must be on adb (USB or Wi-Fi). Runs still recording are skipped; a run whose name
# already exists on the laptop is skipped too (rename one of them on the phone's side first).
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    echo "Run this script, don't source it:  ${BASH_SOURCE[0]}" >&2
    return 1
fi
set -euo pipefail
source "$(dirname "$0")/common.sh"

list=false
delete=false
for a in "$@"; do
    case "$a" in
        --list) list=true ;;
        --delete) delete=true ;;
        -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
        *) echo "unknown option: $a (see --help)" >&2; exit 1 ;;
    esac
done

PHONE=$(find_phone_partc); require phone "$PHONE"
ev() { adb -s "$PHONE" shell run-as "$EVAL_PKG" "$@" </dev/null 2>/dev/null | tr -d '\r'; }

copied=0
for kind in video ai; do
    dest="$PARTC/partC_$([[ $kind == video ]] && echo video_streaming || echo ai_application)/runs"
    for name in $(ev ls "files/runs/$kind" || true); do
        meta=$(ev cat "files/runs/$kind/$name/meta.json" || true)
        state="finished"
        grep -q '"stopped_local"' <<<"$meta" || state="still recording"
        [[ -e "$dest/$name" ]] && state="$state, already on the laptop"
        if $list; then
            echo "$kind  $name  ($state)"
            continue
        fi
        if [[ "$state" != "finished" ]]; then
            echo "skip $kind/$name ($state)"
            continue
        fi
        echo "copying $kind/$name..."
        mkdir -p "$dest"
        adb -s "$PHONE" exec-out run-as "$EVAL_PKG" tar cf - -C "files/runs/$kind" "$name" </dev/null | tar xf - -C "$dest"
        if [[ ! -f "$dest/$name/meta.json" ]]; then
            echo "  error: copy of $name incomplete; left on the phone" >&2
            continue
        fi
        copied=$((copied + 1))
        "$UV" run "$(dirname "$dest")/scripts/plot_run.py" "$name" 2>&1 | grep -v "^Installed" | sed 's/^/  /'
        if $delete; then
            ev rm -r "files/runs/$kind/$name" >/dev/null && echo "  deleted from the phone"
        fi
    done
done
$list || echo "$copied run(s) copied"
