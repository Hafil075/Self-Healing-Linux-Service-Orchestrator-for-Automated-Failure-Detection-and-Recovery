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
validate_unit "$UNIT_WEB"
validate_unit "$UNITS_DB"

if [[ "$DRY_PRINT" == "true" ]]; then
    if [[ "$ACTION" == "inject" ]]; then
        echo "[DRY-PRINT] injector hang (${ACTION}): sudo systemctl kill -s SIGUSR1 ${UNIT_WEB}"
    else
        echo "[DRY-PRINT] injector hang (${ACTION}): sudo systemctl start ${UNITS_DB} && sudo systemctl restart ${UNIT_WEB} && wait_until_stable_ok ${TRIAL_TIMEOUT_SECONDS} ${STABLE_SECONDS}"
    fi
    exit 0
fi

require_experiment_safety
if [[ "$ACTION" == "inject" ]]; then
    sudo systemctl kill -s SIGUSR1 "$UNIT_WEB"
else
    # Only restarting clears SIGUSR1 hang mode in demo-web.
    sudo systemctl start "$UNITS_DB"
    sudo systemctl restart "$UNIT_WEB"
    wait_until_stable_ok "$TRIAL_TIMEOUT_SECONDS" "$STABLE_SECONDS"
fi
