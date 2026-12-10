"""Users service stub for the gateway tests.

- GET /api/v1/auth/me: 200 for `Authorization: Bearer valid-token`, 401 otherwise.
  Also records the header names of the last forward-auth request it received.
- GET /__last-auth-headers: lowercase header names of the last forward-auth request,
  one per line (the gateway never routes this path; the probe reads it directly).
- Anything else: echoes like traefik/whoami ("Name: users", request line, headers)
  so routing assertions keep working for the users prefixes.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

VALID = "Bearer valid-token"
state = {"last_auth_headers": []}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def _send(self, status, body=""):
        data = body.encode()
        self.send_response(status)
        self.send_header("Content-Type", "text/plain")
        self.send_header("X-Powered-By", "stub")  # the gateway must strip it
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def _echo(self):
        lines = ["Name: users", f"{self.command} {self.path} HTTP/1.1"]
        lines += [f"{k}: {v}" for k, v in self.headers.items()]
        self._send(200, "\n".join(lines) + "\n")

    def _handle(self):
        length = int(self.headers.get("Content-Length") or 0)
        if length:
            self.rfile.read(length)
        path = self.path.split("?", 1)[0]
        if path == "/__last-auth-headers":
            self._send(200, "\n".join(state["last_auth_headers"]) + "\n")
        elif path == "/api/v1/auth/me":
            if "X-Forwarded-Method" in self.headers:  # set by forwardAuth only
                state["last_auth_headers"] = [k.lower() for k in self.headers.keys()]
            if self.headers.get("Authorization") == VALID:
                self._echo()
            else:
                self._send(401, "unauthorized\n")
        else:
            self._echo()

    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = do_OPTIONS = do_HEAD = _handle

    def log_message(self, *args):
        pass


ThreadingHTTPServer(("0.0.0.0", 3001), Handler).serve_forever()
