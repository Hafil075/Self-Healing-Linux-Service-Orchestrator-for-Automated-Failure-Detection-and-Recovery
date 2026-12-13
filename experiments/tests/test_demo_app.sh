#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
EXPERIMENTS_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
WEB_PY="${EXPERIMENTS_DIR}/demo-app/web.py"

TMP_DIR=$(mktemp -d)
DB_PID=""
WEB_PID=""

cleanup() {
    local exit_code=$?
    trap - EXIT INT TERM
    if [[ -n "$WEB_PID" ]] && kill -0 "$WEB_PID" 2>/dev/null; then
        kill -TERM "$WEB_PID" 2>/dev/null || true
        wait "$WEB_PID" 2>/dev/null || true
    fi
    if [[ -n "$DB_PID" ]] && kill -0 "$DB_PID" 2>/dev/null; then
        kill -TERM "$DB_PID" 2>/dev/null || true
        wait "$DB_PID" 2>/dev/null || true
    fi
    chmod 0755 "${TMP_DIR}/logs" 2>/dev/null || true
    chmod 0644 "${TMP_DIR}/logs/access.log" 2>/dev/null || true
    rm -rf "$TMP_DIR"
    exit "$exit_code"
}
trap cleanup EXIT INT TERM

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

mkdir -p "${TMP_DIR}/logs"
DB_SOCK="${TMP_DIR}/db.sock"

PORT=$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1]); s.close()')

start_fake_db() {
    python3 -c '
import os, signal, socket, sys
sock_path = sys.argv[1]
if os.path.exists(sock_path):
    os.unlink(sock_path)
srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
srv.bind(sock_path)
srv.listen(16)
srv.settimeout(0.2)
running = True
def stop(_s, _f):
    global running
    running = False
signal.signal(signal.SIGTERM, stop)
signal.signal(signal.SIGINT, stop)
try:
    while running:
        try:
            conn, _ = srv.accept()
            conn.close()
        except TimeoutError:
            pass
finally:
    srv.close()
    if os.path.exists(sock_path):
        os.unlink(sock_path)
' "$DB_SOCK" &
    DB_PID=$!

    for _ in $(seq 1 30); do
        if [[ -S "$DB_SOCK" ]]; then
            return 0
        fi
        sleep 0.1
    done
    echo "ERROR: fake DB unix socket did not appear" >&2
    exit 1
}

stop_fake_db() {
    if [[ -n "$DB_PID" ]] && kill -0 "$DB_PID" 2>/dev/null; then
        kill -TERM "$DB_PID" 2>/dev/null || true
        wait "$DB_PID" 2>/dev/null || true
    fi
    DB_PID=""
    rm -f "$DB_SOCK"
}

start_fake_db

DEMO_HOST="127.0.0.1" \
DEMO_PORT="$PORT" \
DEMO_DB_SOCKET="$DB_SOCK" \
DEMO_LOG_DIR="${TMP_DIR}/logs" \
python3 "$WEB_PY" &
WEB_PID=$!

ready="false"
for _ in $(seq 1 40); do
    code=$(curl --noproxy '*' -s -o /dev/null -m 1 -w "%{http_code}" "http://127.0.0.1:${PORT}/" || true)
    if [[ "$code" == "200" ]]; then
        ready="true"
        break
    fi
    sleep 0.1
done
assert_eq "startup_200" "true" "$ready"

# 1. Healthy DB socket + writable log dir -> 200 and access.log appended
code_healthy=$(curl --noproxy '*' -s -o /dev/null -m 1 -w "%{http_code}" "http://127.0.0.1:${PORT}/")
assert_eq "healthy_get_200" "200" "$code_healthy"
if [[ -s "${TMP_DIR}/logs/access.log" ]]; then
    assert_eq "access_log_written" "true" "true"
else
    assert_eq "access_log_written" "true" "false"
fi

# 2. Remove DB socket -> 500
stop_fake_db
code_no_db=$(curl --noproxy '*' -s -o /dev/null -m 1 -w "%{http_code}" "http://127.0.0.1:${PORT}/")
assert_eq "missing_db_socket_500" "500" "$code_no_db"

# Restore fake DB socket -> 200 again
start_fake_db
code_restored=$(curl --noproxy '*' -s -o /dev/null -m 1 -w "%{http_code}" "http://127.0.0.1:${PORT}/")
assert_eq "restored_db_socket_200" "200" "$code_restored"

# 3. Read-only log dir -> 500 (skip when running as root since DAC permissions are bypassed)
if [[ "${EUID:-$(id -u)}" -eq 0 ]]; then
    echo "SKIP: read-only log dir check skipped when running as root"
else
    chmod 0444 "${TMP_DIR}/logs/access.log"
    chmod 0555 "${TMP_DIR}/logs"
    code_ro=$(curl --noproxy '*' -s -o /dev/null -m 1 -w "%{http_code}" "http://127.0.0.1:${PORT}/")
    assert_eq "readonly_log_dir_500" "500" "$code_ro"
    chmod 0755 "${TMP_DIR}/logs"
    chmod 0644 "${TMP_DIR}/logs/access.log"
fi

# 4. SIGUSR1 hang mode -> client times out while process stays alive
kill -USR1 "$WEB_PID"
sleep 0.1
hang_exit=0
curl --noproxy '*' -s -o /dev/null -m 1 "http://127.0.0.1:${PORT}/" || hang_exit=$?
# curl exit 28 = Operation timed out
assert_eq "sigusr1_client_timeout" "28" "$hang_exit"
alive_after_usr1="false"
if kill -0 "$WEB_PID" 2>/dev/null; then
    alive_after_usr1="true"
fi
assert_eq "sigusr1_process_alive" "true" "$alive_after_usr1"

echo "Summary: ${PASS_COUNT} passed, ${FAIL_COUNT} failed"
if (( FAIL_COUNT > 0 )); then
    exit 1
fi
