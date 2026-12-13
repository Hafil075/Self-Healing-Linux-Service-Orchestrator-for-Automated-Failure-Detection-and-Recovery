# RACPR Demo Web App (`demo-web`)

Tiny Python 3 standard-library HTTP server used as the target application for fault-injection scenarios (`F1_web_crash`, `F2_hang`, `F3_db_down`, `F9_disk`).

## Behaviour

- Listens on `127.0.0.1:8088` (configurable with `DEMO_HOST` / `DEMO_PORT`).
- Every `GET /`:
  1. Connects to Unix socket `DEMO_DB_SOCKET` (default `/run/racpr-mariadb/mysqld.sock`).
  2. Appends an access line to `DEMO_LOG_DIR/access.log` (default `/var/lib/racpr-demo/logs/access.log`).
  3. Returns HTTP `200` only if both succeed; otherwise returns HTTP `500` with the error message (including `ENOSPC` / write failures).
- **Hang mode (`SIGUSR1`)**: stays running and continues accepting TCP connections, but blocks every request handler so HTTP clients time out until restarted (`systemctl restart demo-web`).

## Installation

Preview commands without modifying the system:

```bash
./experiments/demo-app/setup.sh --dry-print
```

Install idempotently onto the test VM (creates `/opt/racpr-demo/web.py`, mounts a 20 MiB `tmpfs` at `/var/lib/racpr-demo` if not already mounted, creates `/var/lib/racpr-demo/logs` owned by the invoking user, and installs `/etc/systemd/system/demo-web.service` with `Restart=no`):

```bash
sudo ./experiments/demo-app/setup.sh
```

`setup.sh` does not modify `racpr-mariadb` or MariaDB data directories.

## Self-Test

Run without root/systemd using a temporary directory and a fake Unix-socket DB:

```bash
./experiments/tests/test_demo_app.sh
```
