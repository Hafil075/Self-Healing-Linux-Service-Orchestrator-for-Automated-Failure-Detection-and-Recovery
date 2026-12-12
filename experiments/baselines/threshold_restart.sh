#!/usr/bin/env bash
set -euo pipefail

# Naive threshold baseline: restarts ONLY the web unit after 2 consecutive non-200 probes.
# Deliberately unaware of any database dependency.

if [[ $# -lt 3 || $# -gt 4 ]]; then
    echo "Usage: $0 <probe_url> <unit_web> <log_file> [config_env]" >&2
    exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../lib/common.sh
source "${SCRIPT_DIR}/../lib/common.sh"

ARG_PROBE_URL="$1"
ARG_UNIT_WEB="$2"
LOG_FILE="$3"
CONFIG_OVERRIDE="${4:-}"

if [[ -n "$CONFIG_OVERRIDE" ]]; then
    # shellcheck disable=SC1090
    source "$CONFIG_OVERRIDE"
else
    load_config false
fi

require_experiment_safety
if [[ "$ARG_UNIT_WEB" != "$UNIT_WEB" ]]; then
    echo "ERROR: threshold_restart.sh may only target UNIT_WEB ('${UNIT_WEB}'), got '${ARG_UNIT_WEB}'." >&2
    exit 1
fi
validate_unit "$ARG_UNIT_WEB"

RUNNING=true
trap 'RUNNING=false' INT TERM

: > "$LOG_FILE"
consecutive_failures=0

while [[ "$RUNNING" == "true" ]]; do
    code=$(curl -s -o /dev/null -m 1 -w "%{http_code}" "$ARG_PROBE_URL" || true)
    if [[ "$code" == "200" ]]; then
        consecutive_failures=0
    else
        consecutive_failures=$(( consecutive_failures + 1 ))
        if (( consecutive_failures >= 2 )); then
            ts_ms=$(now_ms)
            ts_iso=$(date -Iseconds)
            sudo systemctl restart "$ARG_UNIT_WEB"
            printf '%s,%s,restart,%s\n' "$ts_ms" "$ts_iso" "$ARG_UNIT_WEB" >> "$LOG_FILE"
            consecutive_failures=0
        fi
    fi
    sleep 2 || break
done
