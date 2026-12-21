"""Exercise the packaged worker against a loopback-only registration endpoint."""
import http.server
import json
import subprocess
import sys
import threading

image = sys.argv[1]
registered = threading.Event()
ready = threading.Event()


class Backend(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.headers.get("X-Collector-Revision") != "1":
            return self.send_error(409)
        if self.path == "/api/internal/ingestion/collectors/register":
            entries = {row["definition"]["key"]: row for row in body["entries"]}
            if body["revision"] != "1" or not entries:
                return self.send_error(400)
            if entries["iwc.official"]["detailCollectorKey"] != "iwc.official.detail":
                return self.send_error(400)
            for row in entries.values():
                if row["definition"]["kind"] == "DETAIL_ADDRESSES":
                    if entries[row["detailCollectorKey"]]["definition"]["kind"] != "DETAIL_VALUES":
                        return self.send_error(400)
            registered.set()
        elif self.path == "/api/internal/ingestion/tasks/claim" and registered.is_set():
            ready.set()
        else:
            return self.send_error(404)
        self.send_response(204)
        self.send_header("X-Collector-Body-Encoding", "ZSTD")
        self.end_headers()


with http.server.HTTPServer(("127.0.0.1", 0), Backend) as server:
    threading.Thread(target=server.serve_forever, daemon=True).start()
    container = subprocess.check_output([
        "docker", "run", "--detach", "--network", "host", "--read-only",
        "--cap-drop=ALL", "--security-opt=no-new-privileges",
        "--tmpfs", "/tmp:rw,noexec,mode=1777", "--tmpfs", "/app/.run:rw,uid=10001,gid=10001",
        "-e", f"WATCH_INGESTION_API_URL=http://127.0.0.1:{server.server_port}",
        "-e", "WATCH_COLLECTOR_REVISION=1", "-e", "WATCH_COLLECTOR_WORKERS=1",
        "-e", "WATCH_INGESTION_BROWSER_HOSTS=www.iwc.com", image,
    ], text=True).strip()
    try:
        if not ready.wait(timeout=45):
            subprocess.run(["docker", "logs", container], check=False)
            raise RuntimeError("Worker did not register and claim")
        subprocess.run(["docker", "exec", container, "/bin/sh", "-ec",
                        'test "$(id -u)" = 10001 && test -w /app/.run && '
                        'command -v keytool && mkdir /app/.run/check && '
                        '! "$WATCH_INGESTION_BROWSER_COMMAND" -url invalid -output-dir /app/.run/check && '
                        'grep -q INVALID_URL /app/.run/check/response.json'],
                       check=True)
    finally:
        subprocess.run(["docker", "stop", "--timeout", "15", container], check=True)
        subprocess.run(["docker", "rm", container], check=True)
        server.shutdown()
