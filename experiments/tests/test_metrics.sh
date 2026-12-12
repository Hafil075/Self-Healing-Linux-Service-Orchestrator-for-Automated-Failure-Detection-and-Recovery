#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
EXPERIMENTS_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
# shellcheck source=../lib/common.sh
source "${EXPERIMENTS_DIR}/lib/common.sh"

TMP_DIR=$(mktemp -d)
trap 'rm -rf "$TMP_DIR"' EXIT

PASS_COUNT=0
FAIL_COUNT=0

assert_eq() {
    local label="$1"
    local expected="$2"
    local actual="$3"
    if [[ "$expected" == "$actual" ]]; then
        echo "PASS: ${label} == '${actual}'"
        PASS_COUNT=$(( PASS_COUNT + 1 ))
    else
        echo "FAIL: ${label}: expected '${expected}', got '${actual}'" >&2
        FAIL_COUNT=$(( FAIL_COUNT + 1 ))
    fi
}

assert_contains() {
    local label="$1"
    local needle="$2"
    local haystack="$3"
    if [[ "$haystack" == *"$needle"* ]]; then
        echo "PASS: ${label} contains '${needle}'"
        PASS_COUNT=$(( PASS_COUNT + 1 ))
    else
        echo "FAIL: ${label}: expected substring '${needle}' in '${haystack}'" >&2
        FAIL_COUNT=$(( FAIL_COUNT + 1 ))
    fi
}

# Helper to emit samples at 500 ms spacing.
write_series() {
    local file="$1"
    local start_ms="$2"
    local end_ms="$3"
    local code="$4"
    for (( ts = start_ms; ts <= end_ms; ts += 500 )); do
        printf '%s,%s\n' "$ts" "$code" >> "$file"
    done
}

# 1. Clean recovery: 1000..2500 non-200, then 3000..13000 all 200 (10s stable window)
f1="${TMP_DIR}/clean_recovery.csv"
write_series "$f1" 1000 2500 500
write_series "$f1" 3000 13000 200
out1=$(compute_recovery "$f1" 1000 10)
IFS=' ' read -r rec1 ttr1 dt1 notes1 <<< "$out1"
assert_eq "clean_recovery.recovered" "true" "$rec1"
assert_eq "clean_recovery.ttr_ms" "2000" "$ttr1"
assert_eq "clean_recovery.downtime_ms" "2000" "$dt1"
assert_eq "clean_recovery.notes" "" "${notes1:-}"

# 2. Recovery followed by a late blip: [2500, 12500] all 200 (10s stable), then blip 500 at 13000
f2="${TMP_DIR}/late_blip.csv"
write_series "$f2" 1000 2000 500
write_series "$f2" 2500 12500 200
printf '13000,500\n13500,200\n' >> "$f2"
out2=$(compute_recovery "$f2" 1000 10)
IFS=' ' read -r rec2 ttr2 dt2 notes2 <<< "$out2"
assert_eq "late_blip.recovered" "true" "$rec2"
assert_eq "late_blip.ttr_ms" "1500" "$ttr2"
assert_eq "late_blip.downtime_ms" "1500" "$dt2"
assert_eq "late_blip.notes" "" "${notes2:-}"

# 3. Never recovered: 1000..5000 non-200, then 5500..10000 only 4.5s of 200 (< 10s required)
f3="${TMP_DIR}/never_recovered.csv"
write_series "$f3" 1000 5000 500
write_series "$f3" 5500 10000 200
out3=$(compute_recovery "$f3" 1000 10)
IFS=' ' read -r rec3 ttr3 dt3 notes3 <<< "$out3"
assert_eq "never_recovered.recovered" "false" "$rec3"
assert_eq "never_recovered.ttr_ms" "NA" "$ttr3"
assert_eq "never_recovered.downtime_ms" "4500" "$dt3"
assert_contains "never_recovered.notes" "no stable window" "$notes3"
assert_contains "never_recovered.notes" "t+4000ms" "$notes3"

# 4. Recovery exactly at the end of the trial: 1000..4500 non-200, 5000..15000 exactly 10000ms of 200
f4="${TMP_DIR}/exact_end.csv"
write_series "$f4" 1000 4500 500
write_series "$f4" 5000 15000 200
out4=$(compute_recovery "$f4" 1000 10)
IFS=' ' read -r rec4 ttr4 dt4 notes4 <<< "$out4"
assert_eq "exact_end.recovered" "true" "$rec4"
assert_eq "exact_end.ttr_ms" "4000" "$ttr4"
assert_eq "exact_end.downtime_ms" "4000" "$dt4"
assert_eq "exact_end.notes" "" "${notes4:-}"

# 5. Empty probe file
f5="${TMP_DIR}/empty.csv"
: > "$f5"
out5=$(compute_recovery "$f5" 1000 10)
IFS=' ' read -r rec5 ttr5 dt5 notes5 <<< "$out5"
assert_eq "empty_file.recovered" "false" "$rec5"
assert_eq "empty_file.ttr_ms" "NA" "$ttr5"
assert_eq "empty_file.downtime_ms" "NA" "$dt5"
assert_contains "empty_file.notes" "empty" "$notes5"

echo "Summary: ${PASS_COUNT} assertions passed, ${FAIL_COUNT} failed."
if (( FAIL_COUNT > 0 )); then
    exit 1
fi
