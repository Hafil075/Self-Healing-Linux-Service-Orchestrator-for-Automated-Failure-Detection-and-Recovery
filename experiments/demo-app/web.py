#!/usr/bin/env python3
"""RACPR demo HTTP service with DB socket, log-write check, and SIGUSR1 hang mode."""

from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
import signal
import socket
import sys
import threading

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 8088
DEFAULT_DB_SOCKET = "/run/racpr-mariadb/mysqld.sock"
DEFAULT_LOG_DIR = "/var/lib/racpr-demo/logs"

HANG_MODE = False
STOP_EVENT = threading.Event()


def _handle_sigusr1(_signum, _frame):
    # Enter hang mode: keep accepting connections while handlers block indefinitely.
    global HANG_MODE
    HANG_MODE = True


def _handle_stop(_signum, _frame):
    STOP_EVENT.set()


class DemoHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


class DemoHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        if HANG_MODE:
            STOP_EVENT.wait()
            return

        db_socket = os.environ.get("DEMO_DB_SOCKET", DEFAULT_DB_SOCKET)
        log_dir = os.environ.get("DEMO_LOG_DIR", DEFAULT_LOG_DIR)

        db_ok, db_error = self._check_db_socket(db_socket)
        planned_status = 200 if db_ok else 500
        log_ok, log_error = self._append_log(log_dir, planned_status, db_ok, db_error)

        if db_ok and log_ok:
            body = b"OK\n"
            self._send_text(200, body)
        else:
            errors = [err for err in (db_error, log_error) if err]
            message = "ERROR: " + "; ".join(errors) + "\n"
            self._send_text(500, message.encode("utf-8", errors="replace"))

    def _check_db_socket(self, socket_path: str) -> tuple[bool, str]:
        if not socket_path:
            return False, "DEMO_DB_SOCKET is empty"
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
                sock.settimeout(1.0)
                sock.connect(socket_path)
            return True, ""
        except OSError as exc:
            return False, f"db_socket_error ({socket_path}): {exc}"

    def _append_log(self, log_dir: str, status: int, db_ok: bool, db_error: str) -> tuple[bool, str]:
        log_file = os.path.join(log_dir, "access.log")
        ts = datetime.now(timezone.utc).isoformat()
        detail = "ok" if db_ok else db_error
        line = f"{ts} {self.command} {self.path} status={status} db={detail}\n"
        try:
            with open(log_file, "a", encoding="utf-8") as handle:
                handle.write(line)
                handle.flush()
            return True, ""
        except OSError as exc:
            return False, f"log_write_error ({log_file}): {exc}"

    def _send_text(self, status_code: int, body: bytes) -> None:
        self.send_response(status_code)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        # Suppress stderr access chatter so systemd journal stays concise.
        return


def main() -> int:
    signal.signal(signal.SIGUSR1, _handle_sigusr1)
    signal.signal(signal.SIGTERM, _handle_stop)
    signal.signal(signal.SIGINT, _handle_stop)

    host = os.environ.get("DEMO_HOST", DEFAULT_HOST)
    port = int(os.environ.get("DEMO_PORT", str(DEFAULT_PORT)))

    server = DemoHTTPServer((host, port), DemoHandler)

    def _wait_and_shutdown():
        STOP_EVENT.wait()
        server.shutdown()

    watcher = threading.Thread(target=_wait_and_shutdown, daemon=True)
    watcher.start()

    try:
        server.serve_forever()
    finally:
        STOP_EVENT.set()
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
