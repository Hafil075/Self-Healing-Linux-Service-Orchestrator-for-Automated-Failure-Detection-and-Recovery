#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "${SCRIPT_DIR}/lib/common.sh"

usage() {
    echo "Usage: $0 <F1_web_crash|F2_hang|F3_db_down|F9_disk> <B2_systemd|B3_threshold|B4_racpr> <n> [--dry-print]" >&2
    exit 1
}

if [[ $# -lt 3 || $# -gt 4 ]]; then
    usage
fi

SCENARIO="$1"
APPROACH="$2"
COUNT="$3"
DRY_PRINT="false"

if [[ $# -eq 4 ]]; then
    if [[ "$4" == "--dry-print" ]]; then
        DRY_PRINT="true"
    else
        usage
    fi
fi

case "$SCENARIO" in
    F1_web_crash|F2_hang|F3_db_down|F9_disk) ;;
    *)
        echo "ERROR: Unknown scenario '${SCENARIO}'. Expected F1_web_crash, F2_hang, F3_db_down, or F9_disk." >&2
        exit 1
        ;;
esac

case "$APPROACH" in
    B2_systemd|B3_threshold|B4_racpr) ;;
    *)
        echo "ERROR: Unknown approach '${APPROACH}'. Expected B2_systemd, B3_threshold, or B4_racpr." >&2
        exit 1
        ;;
esac

if [[ ! "$COUNT" =~ ^[1-9][0-9]*$ ]]; then
    echo "ERROR: n must be a positive integer, got '${COUNT}'." >&2
    exit 1
fi

load_config "$DRY_PRINT"

if [[ "$DRY_PRINT" == "true" ]]; then
    echo "[DRY-PRINT] Batch ${SCENARIO} / ${APPROACH} x${COUNT} (PROFILE_NOTE=${PROFILE_NOTE:-})"
    "${EXPERIMENTS_DIR}/run_trial.sh" "$SCENARIO" "$APPROACH" 1 --dry-print
    exit 0
fi

require_experiment_safety

RESULTS_DIR="${EXPERIMENTS_DIR}/results"
META_DIR="${RESULTS_DIR}/meta"
META_FILE="${META_DIR}/${SCENARIO}_${APPROACH}.txt"
CSV_FILE="${RESULTS_DIR}/${SCENARIO}_${APPROACH}.csv"
CSV_HEADER="trial,scenario,approach,t_inject_ms,recovered,ttr_ms,downtime_ms,detect_ms,resolved_ms,unnecessary_restarts,final_incident_status,notes,failure_class,approvals_needed"

mkdir -p "$RESULTS_DIR" "$META_DIR"

write_batch_metadata() {
    local repo_root
    repo_root="$(cd "${EXPERIMENTS_DIR}/.." && pwd)"
    local git_commit
    git_commit=$(git -C "$repo_root" rev-parse HEAD 2>/dev/null || echo "unknown")

    {
        printf 'batch_date_utc=%s\n' "$(date -u -Iseconds)"
        printf 'batch_date_local=%s\n' "$(date -Iseconds)"
        printf 'scenario=%s\n' "$SCENARIO"
        printf 'approach=%s\n' "$APPROACH"
        printf 'trials=%s\n' "$COUNT"
        printf 'profile_note=%s\n' "${PROFILE_NOTE:-}"
        printf 'git_commit=%s\n' "$git_commit"
        printf '\n--- config.env ---\n'
        grep -Ev '^[[:space:]]*(#|$)|PASSWORD|TOKEN|SECRET|KEY' "${EXPERIMENTS_DIR}/config.env" || true
        printf '\n--- systemd units ---\n'
        for unit in "$UNITS_DB" "$UNIT_WEB"; do
            printf 'unit=%s\n' "$unit"
            printf 'is_enabled=%s\n' "$(systemctl is-enabled "$unit" 2>&1 || true)"
            systemctl show -p FragmentPath -p DropInPaths "$unit" 2>&1 || true
        done
    } > "$META_FILE"
}

write_batch_metadata

if [[ ! -s "$CSV_FILE" ]]; then
    printf '%s\n' "$CSV_HEADER" > "$CSV_FILE"
fi

for (( i = 1; i <= COUNT; i++ )); do
    echo "=== Running trial ${i}/${COUNT}: ${SCENARIO} / ${APPROACH} ==="
    "${EXPERIMENTS_DIR}/run_trial.sh" "$SCENARIO" "$APPROACH" "$i"
    if (( i < COUNT )); then
        echo "=== Cooling down 10s before next trial ==="
        sleep 10
    fi
done
