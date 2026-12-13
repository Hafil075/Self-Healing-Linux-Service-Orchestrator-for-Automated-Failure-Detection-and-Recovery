#!/usr/bin/env bash
set -euo pipefail

# Idempotent installer for the RACPR demo web service and its 20 MiB tmpfs log mount.
# Does NOT touch racpr-mariadb or any MariaDB data directory.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="/opt/racpr-demo"
MOUNT_DIR="/var/lib/racpr-demo"
LOG_DIR="${MOUNT_DIR}/logs"
UNIT_DEST="/etc/systemd/system/demo-web.service"
DRY_PRINT="false"

usage() {
    echo "Usage: $0 [--dry-print]" >&2
    exit 1
}

if [[ $# -gt 1 ]]; then
    usage
elif [[ $# -eq 1 ]]; then
    if [[ "$1" == "--dry-print" ]]; then
        DRY_PRINT="true"
    else
        usage
    fi
fi

TARGET_USER="${SUDO_USER:-${USER:-$(id -un)}}"
TARGET_GROUP="$(id -gn "$TARGET_USER" 2>/dev/null || echo "$TARGET_USER")"

run_cmd() {
    printf '+ %s\n' "$*"
    if [[ "$DRY_PRINT" == "true" ]]; then
        return 0
    fi
    "$@"
}

if [[ "$DRY_PRINT" != "true" ]] && [[ $EUID -ne 0 ]] && ! sudo -n true >/dev/null 2>&1; then
    echo "ERROR: Root or non-interactive sudo privileges are required to install demo-web." >&2
    echo "Run with: sudo $0 (or run with --dry-print to inspect commands)." >&2
    exit 1
fi

run_cmd sudo mkdir -p "$APP_DIR"
run_cmd sudo cp "${SCRIPT_DIR}/web.py" "${APP_DIR}/web.py"
run_cmd sudo chmod 0755 "${APP_DIR}/web.py"

run_cmd sudo mkdir -p "$MOUNT_DIR"
if [[ "$DRY_PRINT" == "true" ]]; then
    echo "+ if ! mountpoint -q ${MOUNT_DIR}; then sudo mount -t tmpfs -o size=20M tmpfs ${MOUNT_DIR}; fi"
elif ! mountpoint -q "$MOUNT_DIR"; then
    run_cmd sudo mount -t tmpfs -o size=20M tmpfs "$MOUNT_DIR"
else
    printf '# %s is already a mountpoint; skipping tmpfs mount\n' "$MOUNT_DIR"
fi

run_cmd sudo mkdir -p "$LOG_DIR"
run_cmd sudo chown -R "${TARGET_USER}:${TARGET_GROUP}" "$LOG_DIR"
run_cmd sudo chmod 0755 "$LOG_DIR"

printf '+ render %s/demo-web.service -> %s (User=%s, ExecStart=/usr/bin/python3 %s/web.py)\n' \
    "$SCRIPT_DIR" "$UNIT_DEST" "$TARGET_USER" "$APP_DIR"
if [[ "$DRY_PRINT" != "true" ]]; then
    sed \
        -e "s|__DEMO_APP_DIR__|${APP_DIR}|g" \
        -e "s|__DEMO_USER__|${TARGET_USER}|g" \
        "${SCRIPT_DIR}/demo-web.service" | sudo tee "$UNIT_DEST" >/dev/null
    sudo chmod 0644 "$UNIT_DEST"
fi

run_cmd sudo systemctl daemon-reload
