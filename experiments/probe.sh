#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 2 || $# -gt 3 ]]; then
    echo "Usage: $0 <probe_url> <output_file> [interval_seconds]" >&2
    exit 1
fi

PROBE_URL="$1"
OUTPUT_FILE="$2"
INTERVAL_SECONDS="${3:-0.5}"

RUNNING=true
trap 'RUNNING=false' INT TERM

: > "$OUTPUT_FILE"

while [[ "$RUNNING" == "true" ]]; do
    ts_ms=$(date +%s%3N)
    code=$(curl -s -o /dev/null -m 1 -w "%{http_code}" "$PROBE_URL" || true)
    if [[ -z "$code" ]]; then
        code="000"
    fi
    printf '%s,%s\n' "$ts_ms" "$code" >> "$OUTPUT_FILE"
    sleep "$INTERVAL_SECONDS" || break
done
