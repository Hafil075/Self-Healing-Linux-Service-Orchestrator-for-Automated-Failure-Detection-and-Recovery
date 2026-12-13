#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../lib/common.sh
source "${SCRIPT_DIR}/../lib/common.sh"

usage() {
    echo "Usage: $0 <inject|restore> [--dry-print]" >&2
    exit 1
}

if [[ $# -lt 1 || $# -gt 2 ]]; then
    usage
fi

ACTION="$1"
DRY_PRINT="false"
if [[ $# -eq 2 ]]; then
    if [[ "$2" == "--dry-print" ]]; then
        DRY_PRINT="true"
    else
        usage
    fi
fi

case "$ACTION" in
    inject|restore) ;;
    *) usage ;;
esac

load_config "$DRY_PRINT"
validate_unit "$UNITS_DB"
validate_unit "$UNIT_WEB"
validate_safe_demo_paths "$DEMO_MOUNT" "$DEMO_LOG_DIR"

if [[ "$DRY_PRINT" == "true" ]]; then
    if [[ "$ACTION" == "inject" ]]; then
        echo "[DRY-PRINT] injector disk_fill (${ACTION}): check mountpoint -q ${DEMO_MOUNT}; fallocate fill-<n>.log inside ${DEMO_LOG_DIR} until df >= 95%; touch -d '3 hours ago' ${DEMO_LOG_DIR}/fill-*.log"
    else
        echo "[DRY-PRINT] injector disk_fill (${ACTION}): rm -f ${DEMO_LOG_DIR}/fill-*.log && sudo systemctl start ${UNITS_DB} && sudo systemctl start ${UNIT_WEB} && wait_until_stable_ok ${TRIAL_TIMEOUT_SECONDS} ${STABLE_SECONDS}"
    fi
    exit 0
fi

require_experiment_safety

mount_used_percent() {
    df -P "$DEMO_MOUNT" | awk 'NR==2 {gsub(/%/, "", $5); print $5}'
}

if [[ "$ACTION" == "inject" ]]; then
    if ! mountpoint -q "$DEMO_MOUNT"; then
        echo "ERROR: Refusing disk_fill inject because DEMO_MOUNT ('${DEMO_MOUNT}') is not a mountpoint." >&2
        exit 1
    fi
    if [[ ! -d "$DEMO_LOG_DIR" ]]; then
        echo "ERROR: DEMO_LOG_DIR ('${DEMO_LOG_DIR}') does not exist." >&2
        exit 1
    fi

    real_mount=$(readlink -f "$DEMO_MOUNT")
    real_log=$(readlink -f "$DEMO_LOG_DIR")
    if [[ "$real_log" != "${real_mount}/"* ]]; then
        echo "ERROR: Resolved DEMO_LOG_DIR ('${real_log}') is outside DEMO_MOUNT ('${real_mount}')." >&2
        exit 1
    fi

    idx=1
    pct=$(mount_used_percent)
    while (( pct < 95 )); do
        target="${DEMO_LOG_DIR}/fill-${idx}.log"
        allocated="false"
        for size in 1M 256K 64K 4K; do
            if fallocate -l "$size" "$target" 2>/dev/null; then
                allocated="true"
                break
            fi
            rm -f "$target"
        done
        if [[ "$allocated" != "true" ]]; then
            echo "ERROR: Failed to allocate fill file inside ${DEMO_LOG_DIR} (mount usage=${pct}%)." >&2
            break
        fi
        idx=$(( idx + 1 ))
        pct=$(mount_used_percent)
    done

    shopt -s nullglob
    fill_files=("${DEMO_LOG_DIR}"/fill-*.log)
    shopt -u nullglob
    if (( ${#fill_files[@]} > 0 )); then
        touch -d "3 hours ago" "${fill_files[@]}"
    fi
else
    rm -f "${DEMO_LOG_DIR}"/fill-*.log
    restore_baseline
fi
