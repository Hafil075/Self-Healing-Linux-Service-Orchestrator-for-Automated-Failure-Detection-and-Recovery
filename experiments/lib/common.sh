#!/usr/bin/env bash
# Shared configuration loading, safety guards, probing, metric computation, and controller API helpers.

EXPERIMENTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

load_config() {
    local allow_example="${1:-false}"
    local config_file="${EXPERIMENTS_DIR}/config.env"
    if [[ -f "$config_file" ]]; then
        # shellcheck disable=SC1090
        source "$config_file"
    elif [[ "$allow_example" == "true" && -f "${EXPERIMENTS_DIR}/config.env.example" ]]; then
        # shellcheck disable=SC1091
        source "${EXPERIMENTS_DIR}/config.env.example"
    else
        echo "ERROR: Missing ${config_file}. Copy config.env.example to config.env first." >&2
        return 1
    fi

    : "${UNITS_DB:?UNITS_DB must be set in config.env}"
    : "${UNIT_WEB:?UNIT_WEB must be set in config.env}"
    : "${PROBE_URL:?PROBE_URL must be set in config.env}"
    : "${CONTROLLER_URL:?CONTROLLER_URL must be set in config.env}"
    : "${TRIAL_TIMEOUT_SECONDS:?TRIAL_TIMEOUT_SECONDS must be set in config.env}"
    : "${STABLE_SECONDS:?STABLE_SECONDS must be set in config.env}"
    HOST_ID="${HOST_ID:-vm-1}"
    DEMO_MOUNT="${DEMO_MOUNT:-/var/lib/racpr-demo}"
    DEMO_LOG_DIR="${DEMO_LOG_DIR:-/var/lib/racpr-demo/logs}"
    AGENT_DISK_PATH="${AGENT_DISK_PATH:-$DEMO_MOUNT}"
    ADMIN_TOKEN="${ADMIN_TOKEN:-}"
    PROFILE_NOTE="${PROFILE_NOTE:-}"

    validate_unit_format "$UNITS_DB"
    validate_unit_format "$UNIT_WEB"
}

validate_safe_demo_paths() {
    local mount_path="${1:-$DEMO_MOUNT}"
    local log_path="${2:-$DEMO_LOG_DIR}"
    if [[ -z "$mount_path" || "$mount_path" != /* || "$mount_path" == "/" ]]; then
        echo "ERROR: Invalid DEMO_MOUNT path '${mount_path}'." >&2
        return 1
    fi
    if [[ -z "$log_path" || "$log_path" != /* || "$log_path" == "/" ]]; then
        echo "ERROR: Invalid DEMO_LOG_DIR path '${log_path}'." >&2
        return 1
    fi
    if [[ "$mount_path" == *".."* || "$log_path" == *".."* ]]; then
        echo "ERROR: Paths must not contain '..': mount='${mount_path}', log='${log_path}'." >&2
        return 1
    fi
    local norm_mount="${mount_path%/}"
    local norm_log="${log_path%/}"
    if [[ "$norm_log" != "${norm_mount}/"* ]]; then
        echo "ERROR: DEMO_LOG_DIR ('${log_path}') must be strictly inside DEMO_MOUNT ('${mount_path}')." >&2
        return 1
    fi
}

validate_unit_format() {
    local unit="$1"
    if [[ -z "$unit" || ! "$unit" =~ ^[A-Za-z0-9@._-]+$ ]]; then
        echo "ERROR: Invalid systemd unit name: '${unit}'" >&2
        return 1
    fi
}

validate_unit() {
    local unit="$1"
    validate_unit_format "$unit"
    if [[ "$unit" != "$UNITS_DB" && "$unit" != "$UNIT_WEB" ]]; then
        echo "ERROR: Refusing to operate on unit '${unit}' (only '${UNITS_DB}' and '${UNIT_WEB}' are allowed)." >&2
        return 1
    fi
}

require_experiment_safety() {
    if [[ "${RACPR_EXPERIMENT_OK:-}" != "yes" ]]; then
        echo "ERROR: Refusing to run. Export RACPR_EXPERIMENT_OK=yes to confirm this is a test environment." >&2
        return 1
    fi
    if ! sudo -n true >/dev/null 2>&1; then
        echo "ERROR: Non-interactive sudo (sudo -n true) is required for systemctl fault injection." >&2
        return 1
    fi
}

now_ms() {
    date +%s%3N
}

iso_to_ms() {
    local iso="$1"
    if [[ -z "$iso" || "$iso" == "null" ]]; then
        echo "NA"
        return 0
    fi
    local ms
    if ms=$(date -u -d "$iso" +%s%3N 2>/dev/null) && [[ "$ms" =~ ^[0-9]+$ ]]; then
        echo "$ms"
    else
        echo "NA"
    fi
}

probe_ok() {
    local code
    code=$(curl -s -o /dev/null -m 1 -w "%{http_code}" "$PROBE_URL" || true)
    [[ "$code" == "200" ]]
}

wait_until_stable_ok() {
    local timeout_seconds="${1:-$TRIAL_TIMEOUT_SECONDS}"
    local stable_seconds="${2:-$STABLE_SECONDS}"
    local start_ms
    start_ms=$(now_ms)
    local timeout_ms=$(( timeout_seconds * 1000 ))
    local stable_ms=$(( stable_seconds * 1000 ))
    local stable_since_ms=""

    while true; do
        local current_ms
        current_ms=$(now_ms)
        if probe_ok; then
            if [[ -z "$stable_since_ms" ]]; then
                stable_since_ms="$current_ms"
            fi
            if (( current_ms - stable_since_ms >= stable_ms )); then
                return 0
            fi
        else
            stable_since_ms=""
        fi

        if (( current_ms - start_ms >= timeout_ms )); then
            return 1
        fi
        sleep 0.5
    done
}

restore_baseline() {
    validate_unit "$UNITS_DB"
    validate_unit "$UNIT_WEB"
    sudo systemctl start "$UNITS_DB"
    sudo systemctl start "$UNIT_WEB"
    wait_until_stable_ok "$TRIAL_TIMEOUT_SECONDS" "$STABLE_SECONDS"
}

controller_curl() {
    if [[ -n "${ADMIN_TOKEN:-}" ]]; then
        curl -H "X-Admin-Token: ${ADMIN_TOKEN}" "$@"
    else
        curl "$@"
    fi
}

controller_incident_for_host() {
    local host_id="${1:-$HOST_ID}"
    local payload
    if ! payload=$(controller_curl -sf -m 3 "${CONTROLLER_URL}/api/v1/incidents"); then
        return 1
    fi
    printf '%s' "$payload" | jq -c --arg h "$host_id" '[.[] | select(.hostId == $h)] | .[0] // empty'
}

# Computes recovery metrics from a raw probe CSV ("epoch_ms,http_code").
# Usage: compute_recovery <probe_file> <t_inject_ms> <stable_seconds>
# Prints: "recovered ttr_ms downtime_ms notes"
compute_recovery() {
    local probe_file="$1"
    local t_inject_ms="$2"
    local stable_seconds="$3"

    if [[ ! -f "$probe_file" ]]; then
        printf 'false NA NA missing probe file\n'
        return 0
    fi

    local stable_ms=$(( stable_seconds * 1000 ))
    awk -F, -v t_inject="$t_inject_ms" -v stable_ms="$stable_ms" '
    BEGIN {
        n = 0
        run_start = ""
        recovery_ts = ""
        last_non200_ts = ""
    }
    $1 ~ /^[0-9]+$/ && ($1 + 0) >= (t_inject + 0) {
        n++
        ts[n] = $1 + 0
        code[n] = $2
        gsub(/^[[:space:]]+|[[:space:]]+$/, "", code[n])
        if (code[n] == "200") {
            if (run_start == "") {
                run_start = ts[n]
            }
            if (recovery_ts == "" && (ts[n] - run_start) >= stable_ms) {
                recovery_ts = run_start
            }
        } else {
            last_non200_ts = ts[n]
            run_start = ""
        }
    }
    END {
        if (n == 0) {
            print "false NA NA empty probe file"
            exit
        }
        if (recovery_ts != "") {
            rec = "true"
            ttr = recovery_ts - t_inject
            win_end = recovery_ts
            notes = ""
        } else {
            rec = "false"
            ttr = "NA"
            win_end = ts[n]
            if (last_non200_ts != "") {
                notes = sprintf("no stable window; last non-200 at t+%dms", last_non200_ts - t_inject)
            } else {
                trailing = ts[n] - ts[1]
                notes = sprintf("no stable window; observed %dms < %dms required", trailing, stable_ms)
            }
        }

        if (n < 2) {
            dt = (rec == "true" ? 0 : (code[1] != "200" ? 0 : 0))
            if (rec == "false" && n == 1) {
                dt = "NA"
            }
        } else {
            dt = 0
            for (i = 1; i < n; i++) {
                if (ts[i] >= win_end) {
                    break
                }
                if (code[i] != "200") {
                    seg_end = (ts[i + 1] < win_end ? ts[i + 1] : win_end)
                    if (seg_end > ts[i]) {
                        dt += (seg_end - ts[i])
                    }
                }
            }
            max_len = win_end - t_inject
            if (max_len < 0) {
                max_len = 0
            }
            if (dt > max_len) {
                dt = max_len
            }
        }
        if (notes != "") {
            printf "%s %s %s %s\n", rec, ttr, dt, notes
        } else {
            printf "%s %s %s\n", rec, ttr, dt
        }
    }' "$probe_file"
}
