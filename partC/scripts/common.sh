# Shared helpers for the Part C scripts. Source, don't run.
PARTC=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
PROJECT=$(cd "$PARTC/.." && pwd)
# Device detection (phone / glasses, preferring Wi-Fi) is shared with the AI application.
source "$PROJECT/ai-application/scripts/common.sh"

EVAL_PKG=edu.purdue.cs536.eval
UV=$(command -v uv || echo "$HOME/.local/bin/uv")

# Part C talks to the phone over its USB cable when it's plugged in (runs are transferred
# that way), else over Wi-Fi. PHONE_SERIAL overrides.
find_phone_partc() {
    if [[ -n "${PHONE_SERIAL:-}" ]]; then echo "$PHONE_SERIAL"; return; fi
    local all
    all=$(adb devices -l | awk -v g="$GLASS_MODEL_PATTERN" 'NR > 1 && $2 == "device" && $0 !~ g { print $1 }')
    { grep -v ':' <<<"$all" || true; grep ':' <<<"$all" || true; } | head -n 1
}
