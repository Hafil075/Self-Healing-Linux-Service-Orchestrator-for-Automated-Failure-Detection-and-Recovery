#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "${SCRIPT_DIR}/lib/common.sh"

usage() {
    echo "Usage: $0 <F1_web_crash|F2_hang|F3_db_down|F9_disk> <B2_systemd|B3_threshold|B4_racpr> <trial_no> [--dry-print]" >&2
    exit 1
}

if [[ $# -lt 3 || $# -gt 4 ]]; then
    usage
fi

SCENARIO="$1"
APPROACH="$2"
TRIAL_NO="$3"
DRY_PRINT="false"

if [[ $# -eq 4 ]]; then
    if [[ "$4" == "--dry-print" ]]; then
        DRY_PRINT="true"
    else
        usage
    fi
fi

case "$SCENARIO" in
    F1_web_crash) INJECTOR_SCRIPT="${EXPERIMENTS_DIR}/injectors/crash.sh" ;;
    F2_hang)      INJECTOR_SCRIPT="${EXPERIMENTS_DIR}/injectors/hang.sh" ;;
    F3_db_down)   INJECTOR_SCRIPT="${EXPERIMENTS_DIR}/injectors/db_down.sh" ;;
    F9_disk)      INJECTOR_SCRIPT="${EXPERIMENTS_DIR}/injectors/disk_fill.sh" ;;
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

if [[ ! "$TRIAL_NO" =~ ^[1-9][0-9]*$ ]]; then
    echo "ERROR: trial_no must be a positive integer, got '${TRIAL_NO}'." >&2
    exit 1
fi

load_config "$DRY_PRINT"
validate_unit "$UNITS_DB"
validate_unit "$UNIT_WEB"
if [[ "$SCENARIO" == "F9_disk" ]]; then
    validate_safe_demo_paths "$DEMO_MOUNT" "$DEMO_LOG_DIR"
fi

DROPIN_DIR="/etc/systemd/system/${UNIT_WEB}.service.d"
DROPIN_FILE="${DROPIN_DIR}/racpr-b2.conf"
RESULTS_DIR="${EXPERIMENTS_DIR}/results"
RAW_DIR="${RESULTS_DIR}/raw"
RAW_PROBE_FILE="${RAW_DIR}/${SCENARIO}_${APPROACH}_${TRIAL_NO}.csv"
CSV_FILE="${RESULTS_DIR}/${SCENARIO}_${APPROACH}.csv"
CSV_HEADER="trial,scenario,approach,t_inject_ms,recovered,ttr_ms,downtime_ms,detect_ms,resolved_ms,unnecessary_restarts,final_incident_status,notes,failure_class,approvals_needed"

if [[ "$DRY_PRINT" == "true" ]]; then
    token_note="omitted (ADMIN_TOKEN unset)"
    if [[ -n "${ADMIN_TOKEN:-}" ]]; then
        token_note="enabled (-H 'X-Admin-Token: <redacted>')"
    fi
    cat <<EOF
[DRY-PRINT] Trial ${TRIAL_NO}: scenario=${SCENARIO}, approach=${APPROACH}
[DRY-PRINT] Config: UNITS_DB=${UNITS_DB}, UNIT_WEB=${UNIT_WEB}, PROBE_URL=${PROBE_URL}, CONTROLLER_URL=${CONTROLLER_URL}, HOST_ID=${HOST_ID}, TRIAL_TIMEOUT_SECONDS=${TRIAL_TIMEOUT_SECONDS}, STABLE_SECONDS=${STABLE_SECONDS}, DEMO_MOUNT=${DEMO_MOUNT}, DEMO_LOG_DIR=${DEMO_LOG_DIR}, AGENT_DISK_PATH=${AGENT_DISK_PATH}
[DRY-PRINT] Admin auth header: ${token_note}
[DRY-PRINT] Safety guards required on live run: RACPR_EXPERIMENT_OK=yes and sudo -n true
[DRY-PRINT] Step 1 (baseline): $("$INJECTOR_SCRIPT" restore --dry-print)
EOF
    case "$APPROACH" in
        B2_systemd)
            echo "[DRY-PRINT] Step 2 (B2_systemd setup): sudo mkdir -p ${DROPIN_DIR} && write [Service] Restart=on-failure RestartSec=2 to ${DROPIN_FILE} && sudo systemctl daemon-reload"
            ;;
        B3_threshold)
            echo "[DRY-PRINT] Step 2 (B3_threshold setup): ${EXPERIMENTS_DIR}/baselines/threshold_restart.sh ${PROBE_URL} ${UNIT_WEB} <tmp_threshold_log> &"
            ;;
        B4_racpr)
            echo "[DRY-PRINT] Step 2 (B4_racpr preflight): controller_curl -sf -m 3 ${CONTROLLER_URL}/api/v1/incidents | jq -e 'type == \"array\"' (verify controller running and no open incident for host ${HOST_ID})"
            ;;
    esac
    if [[ "$SCENARIO" == "F1_web_crash" || "$SCENARIO" == "F2_hang" ]]; then
        unnecessary_desc="journalctl '^Started ' on ${UNIT_WEB} minus 1 restoring restart"
    else
        unnecessary_desc="every restart of ${UNIT_WEB} from journalctl '^Started ' (and threshold log for B3)"
    fi
    cat <<EOF
[DRY-PRINT] Step 3 (probe): mkdir -p ${RAW_DIR} && ${EXPERIMENTS_DIR}/probe.sh ${PROBE_URL} ${RAW_PROBE_FILE} 0.5 &
[DRY-PRINT] Step 4 (inject fault): t_inject_ms=\$(now_ms); $("$INJECTOR_SCRIPT" inject --dry-print)
[DRY-PRINT] Step 5 (wait recovery): wait_until_stable_ok ${TRIAL_TIMEOUT_SECONDS} ${STABLE_SECONDS}
[DRY-PRINT] Step 6 (stop helpers): kill <probe_pid> [threshold_pid]; remove ${DROPIN_FILE} if B2_systemd
[DRY-PRINT] Step 7 (metrics): compute_recovery ${RAW_PROBE_FILE} <t_inject_ms> ${STABLE_SECONDS}; unnecessary_restarts = ${unnecessary_desc}; for B4_racpr poll ${CONTROLLER_URL}/api/v1/incidents every 1s up to 60s for RESOLVED/ESCALATED and compute detect_ms, resolved_ms, failure_class, approvals_needed
[DRY-PRINT] Step 8 (restore baseline): $("$INJECTOR_SCRIPT" restore --dry-print)
[DRY-PRINT] Step 9 (append CSV): append 14-column row to ${CSV_FILE}
EOF
    exit 0
fi

require_experiment_safety

TMP_DIR=$(mktemp -d)
THRESHOLD_LOG="${TMP_DIR}/threshold.log"
PROBE_PID=""
THRESHOLD_PID=""
DROPIN_CREATED="false"
BASELINE_RESTORED="false"

stop_helpers() {
    if [[ -n "$PROBE_PID" ]] && kill -0 "$PROBE_PID" 2>/dev/null; then
        kill "$PROBE_PID" 2>/dev/null || true
        wait "$PROBE_PID" 2>/dev/null || true
    fi
    PROBE_PID=""

    if [[ -n "$THRESHOLD_PID" ]] && kill -0 "$THRESHOLD_PID" 2>/dev/null; then
        kill "$THRESHOLD_PID" 2>/dev/null || true
        wait "$THRESHOLD_PID" 2>/dev/null || true
    fi
    THRESHOLD_PID=""
}

remove_b2_dropin() {
    if [[ "$DROPIN_CREATED" == "true" ]]; then
        sudo rm -f "$DROPIN_FILE" || true
        sudo rmdir "$DROPIN_DIR" 2>/dev/null || true
        sudo systemctl daemon-reload || true
        DROPIN_CREATED="false"
    fi
}

cleanup() {
    local exit_code=$?
    trap - EXIT INT TERM
    stop_helpers
    remove_b2_dropin
    if [[ "$BASELINE_RESTORED" != "true" ]]; then
        "$INJECTOR_SCRIPT" restore || true
    fi
    rm -rf "$TMP_DIR"
    exit "$exit_code"
}
trap cleanup EXIT INT TERM

# Step 1: Restore clean baseline before starting the trial.
"$INJECTOR_SCRIPT" restore

# Step 2: Approach setup / preflight checks.
PRE_INCIDENT_IDS_JSON="[]"
case "$APPROACH" in
    B2_systemd)
        sudo mkdir -p "$DROPIN_DIR"
        printf '[Service]\nRestart=on-failure\nRestartSec=2\n' | sudo tee "$DROPIN_FILE" >/dev/null
        sudo systemctl daemon-reload
        DROPIN_CREATED="true"
        ;;
    B3_threshold)
        "${EXPERIMENTS_DIR}/baselines/threshold_restart.sh" "$PROBE_URL" "$UNIT_WEB" "$THRESHOLD_LOG" &
        THRESHOLD_PID=$!
        ;;
    B4_racpr)
        incidents_json=$(controller_curl -sf -m 3 "${CONTROLLER_URL}/api/v1/incidents") || {
            echo "ERROR: Controller API unreachable at ${CONTROLLER_URL}/api/v1/incidents; aborting." >&2
            exit 1
        }
        printf '%s' "$incidents_json" | jq -e 'type == "array"' >/dev/null || {
            echo "ERROR: Unexpected response from ${CONTROLLER_URL}/api/v1/incidents; aborting." >&2
            exit 1
        }
        open_count=$(printf '%s' "$incidents_json" | jq --arg h "$HOST_ID" \
            '[.[] | select(.hostId == $h and .closedAt == null and .status != "RESOLVED" and .status != "ROLLED_BACK")] | length')
        if (( open_count > 0 )); then
            echo "ERROR: Host '${HOST_ID}' already has an open incident on controller; resolve/clear before running trial." >&2
            exit 1
        fi
        PRE_INCIDENT_IDS_JSON=$(printf '%s' "$incidents_json" | jq -c --arg h "$HOST_ID" '[.[] | select(.hostId == $h) | .id]')
        ;;
esac

# Step 3: Start ground-truth background probe writing directly to results/raw/.
mkdir -p "$RAW_DIR"
"${EXPERIMENTS_DIR}/probe.sh" "$PROBE_URL" "$RAW_PROBE_FILE" 0.5 &
PROBE_PID=$!
sleep 0.6

# Step 4: Record t_inject and inject fault.
t_inject_ms=$(now_ms)
t_inject_sec=$(( t_inject_ms / 1000 ))
"$INJECTOR_SCRIPT" inject

# Step 5: Wait until stable 200 or timeout.
wait_note=""
if ! wait_until_stable_ok "$TRIAL_TIMEOUT_SECONDS" "$STABLE_SECONDS"; then
    wait_note="timeout"
fi

# Step 6: Stop probe and background helpers; remove B2 drop-in before final restore.
stop_helpers
remove_b2_dropin

# Step 7: Compute metrics via compute_recovery(), journalctl, and (for B4) controller polling.
recovery_line=$(compute_recovery "$RAW_PROBE_FILE" "$t_inject_ms" "$STABLE_SECONDS")
IFS=' ' read -r recovered ttr_ms downtime_ms probe_notes <<< "$recovery_line"

notes=""
if [[ -n "$wait_note" ]]; then
    notes="$wait_note"
fi
if [[ -n "${probe_notes:-}" ]]; then
    notes="${notes:+${notes};}${probe_notes}"
fi

# Measure web-unit restarts BEFORE final baseline restore runs.
web_restarts="NA"
journal_count=""
if journal_out=$(journalctl --since "@${t_inject_sec}" -u "$UNIT_WEB" -o cat 2>/dev/null); then
    journal_count=$(printf '%s\n' "$journal_out" | grep -cE '^Started ' || true)
fi

threshold_count=""
if [[ "$APPROACH" == "B3_threshold" && -f "$THRESHOLD_LOG" ]]; then
    threshold_count=$(wc -l < "$THRESHOLD_LOG" | tr -d '[:space:]')
fi

if [[ -n "$journal_count" && -n "$threshold_count" ]]; then
    if (( threshold_count > journal_count )); then
        web_restarts="$threshold_count"
    else
        web_restarts="$journal_count"
    fi
elif [[ -n "$journal_count" ]]; then
    web_restarts="$journal_count"
elif [[ -n "$threshold_count" ]]; then
    web_restarts="$threshold_count"
fi

unnecessary_restarts="NA"
if [[ "$web_restarts" != "NA" ]]; then
    case "$SCENARIO" in
        F1_web_crash|F2_hang)
            if (( web_restarts > 0 )); then
                unnecessary_restarts=$(( web_restarts - 1 ))
            else
                unnecessary_restarts=0
            fi
            ;;
        F3_db_down|F9_disk)
            unnecessary_restarts="$web_restarts"
            ;;
    esac
fi

detect_ms="NA"
resolved_ms="NA"
final_incident_status="NA"
failure_class="NA"
approvals_needed="NA"
if [[ "$APPROACH" == "B4_racpr" ]]; then
    trial_incident=""
    poll_error="false"
    for (( poll_i = 0; poll_i < 60; poll_i++ )); do
        if post_incidents=$(controller_curl -sf -m 3 "${CONTROLLER_URL}/api/v1/incidents"); then
            candidate=$(printf '%s' "$post_incidents" | jq -c \
                --arg h "$HOST_ID" \
                --argjson prev "$PRE_INCIDENT_IDS_JSON" \
                '[.[] | select(.hostId == $h) | select(.id as $id | ($prev | index($id)) == null)] | .[0] // empty')
            if [[ -n "$candidate" ]]; then
                trial_incident="$candidate"
                inc_status=$(printf '%s' "$trial_incident" | jq -r '.status // empty')
                if [[ "$inc_status" == "RESOLVED" || "$inc_status" == "ESCALATED" ]]; then
                    final_incident_status="$inc_status"
                    break
                fi
            fi
        else
            poll_error="true"
        fi
        if (( poll_i < 59 )); then
            sleep 1
        fi
    done

    if [[ -n "$trial_incident" ]]; then
        opened_at=$(printf '%s' "$trial_incident" | jq -r '.openedAt // empty')
        opened_ms=$(iso_to_ms "$opened_at")
        if [[ "$opened_ms" != "NA" ]]; then
            detect_ms=$(( opened_ms - t_inject_ms ))
        fi

        diag_detail=$(printf '%s' "$trial_incident" | jq -r '[.events[]? | select(.type == "DIAGNOSIS_RECORDED") | .detail] | last // empty')
        if [[ "$diag_detail" =~ failureClass=([A-Z_]+) ]]; then
            failure_class="${BASH_REMATCH[1]}"
        fi

        approval_count=$(printf '%s' "$trial_incident" | jq \
            '[.events[]? | select((.type == "GATE_EVALUATED" and (.detail | contains("requires administrator approval"))) or .type == "APPROVAL_REQUESTED")] | length')
        inc_curr_status=$(printf '%s' "$trial_incident" | jq -r '.status // empty')
        if (( approval_count > 0 )) || [[ "$inc_curr_status" == "PENDING_APPROVAL" ]]; then
            approvals_needed=1
        else
            approvals_needed=0
        fi

        if [[ "$final_incident_status" == "RESOLVED" || "$final_incident_status" == "ESCALATED" ]]; then
            closed_at=$(printf '%s' "$trial_incident" | jq -r '.closedAt // empty')
            closed_ms=$(iso_to_ms "$closed_at")
            if [[ "$closed_ms" != "NA" ]]; then
                resolved_ms=$(( closed_ms - t_inject_ms ))
            fi
        else
            final_incident_status="VERIFYING_AT_TIMEOUT"
        fi
    elif [[ "$poll_error" == "true" ]]; then
        notes="${notes:+${notes};}controller_unreachable"
    else
        notes="${notes:+${notes};}no_controller_incident"
    fi
fi

# Step 8: Restore baseline before exiting.
"$INJECTOR_SCRIPT" restore
BASELINE_RESTORED="true"

# Step 9: Append one CSV row.
mkdir -p "$RESULTS_DIR"
if [[ ! -s "$CSV_FILE" ]]; then
    printf '%s\n' "$CSV_HEADER" > "$CSV_FILE"
fi
printf '%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s\n' \
    "$TRIAL_NO" \
    "$SCENARIO" \
    "$APPROACH" \
    "$t_inject_ms" \
    "$recovered" \
    "$ttr_ms" \
    "$downtime_ms" \
    "$detect_ms" \
    "$resolved_ms" \
    "$unnecessary_restarts" \
    "$final_incident_status" \
    "$notes" \
    "$failure_class" \
    "$approvals_needed" >> "$CSV_FILE"
