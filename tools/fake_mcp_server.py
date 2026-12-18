#!/usr/bin/env python3
"""Fake MCP server for host tests: every scenario on its own path, one process.

Run standalone (`python3 tools/fake_mcp_server.py --port 8765 --scenario all`) or
import make_server() from the tests. Standard library only, loopback only.
"""

import argparse
import json
import queue
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

SERVER_NAME = "fake-mcp"
SERVER_VERSION = "1.2.3"
SESSION_ID = "sess-123"
HUGE_SIZE = 500_000
PAGE_SIZE = 10

STREAMABLE_PATHS = ("/", "/sse", "/huge", "/flaky", "/forgets-session")


def make_tools(count=25):
    """25 tools, 10 per page; alternating readOnlyHint; schemas with compressible bloat."""
    tools = []
    for i in range(count):
        tools.append({
            "name": "tool_%02d" % i,
            "description": "Fake tool %d: returns whatever it is given" % i,
            "inputSchema": {
                "$schema": "http://json-schema.org/draft-07/schema#",
                "type": "object",
                "properties": {
                    "text": {
                        "type": "string",
                        "description": "long description repeated to pass the cap. " * 5,
                        "examples": ["first"],
                    },
                },
                "additionalProperties": True,
                "examples": [["x"]],
            },
            "annotations": {"readOnlyHint": i % 2 == 0},
        })
    return tools


TOOLS = make_tools()


def result_for(method, params, path):
    """The JSON-RPC result for a request, or an error dict under '__error__'."""
    if method == "initialize":
        return {
            "protocolVersion": "2025-06-18",
            "capabilities": {"tools": {}},
            "serverInfo": {"name": SERVER_NAME, "version": SERVER_VERSION},
        }
    if method == "tools/list":
        offset = int((params or {}).get("cursor") or 0)
        out = {"tools": TOOLS[offset:offset + PAGE_SIZE]}
        if offset + PAGE_SIZE < len(TOOLS):
            out["nextCursor"] = str(offset + PAGE_SIZE)
        return out
    if method == "tools/call":
        name = (params or {}).get("name")
        args = (params or {}).get("arguments") or {}
        if name == "boom":
            return {"content": [{"type": "text", "text": "simulated tool failure"}], "isError": True}
        if path == "/huge":
            return {"content": [{"type": "text", "text": "A" * HUGE_SIZE}], "isError": False}
        if name == "echo":
            return {"content": [{"type": "text", "text": json.dumps({"echo": args})}], "isError": False}
        return {"content": [{"type": "text", "text": "echo fallback: %s" % json.dumps(args)}],
                "isError": False}
    return {"__error__": {"code": -32601, "message": "method not found: %s" % method}}


class FakeMcpHandler(BaseHTTPRequestHandler):
    """One handler class; all mutable state hangs off the server instance."""

    protocol_version = "HTTP/1.0"

    def log_message(self, fmt, *args):  # keep host test output clean
        pass

    @property
    def state(self):
        return self.server.state

    # -- routes ------------------------------------------------------------

    def do_GET(self):
        if self.path.split("?")[0] == "/legacy":
            self._legacy_channel()
        else:
            self._send_json(404, {"error": "not found"})

    def do_POST(self):
        path = self.path.split("?")[0]
        if path == "/legacy":
            self._send_status(405)  # pushes the client onto the legacy transport
        elif path == "/legacy/messages":
            self._legacy_message()
        elif path == "/unauthorized":
            self._unauthorized()
        elif path == "/invalid":
            self._send_raw(200, "text/plain", b"this is not JSON at all")
        elif path == "/timeout":
            self._timeout()
        elif path in STREAMABLE_PATHS:
            self._streamable(path)
        else:
            self._send_json(404, {"error": "not found"})

    def do_DELETE(self):
        self.state["requests"].append({
            "path": self.path.split("?")[0], "method": "DELETE", "id": None,
            "session": self.headers.get("Mcp-Session-Id"), "params": None,
        })
        self._send_status(200)

    # -- scenarios -----------------------------------------------------------

    def _unauthorized(self):
        body = json.dumps({"error": "unauthorized"}).encode("utf-8")
        self.send_response(401)
        self.send_header("WWW-Authenticate",
                         'Bearer realm="mcp", '
                         'resource_metadata="http://127.0.0.1/.well-known/oauth-protected-resource"')
        self._send_body(body)

    def _timeout(self):
        self.state["timeouts"] = int(self.state.get("timeouts", 0)) + 1
        if self.server.stop_flag.wait(120):
            return  # server shutting down before the sleep ended
        self._send_json(200, {"jsonrpc": "2.0", "id": 0, "result": {}})

    def _streamable(self, path):
        msg = self._read_json()
        if msg is None:
            return
        method = msg.get("method")
        self.state["requests"].append({
            "path": path, "method": method, "id": msg.get("id"),
            "session": self.headers.get("Mcp-Session-Id"), "params": msg.get("params"),
        })
        if "id" not in msg:  # notification: accepted, nothing back
            self.state["notifications"].append(method)
            self._send_status(202)
            return
        if method != "initialize" and not self.headers.get("Mcp-Session-Id"):
            self._rpc_error(400, msg.get("id"), -32600, "missing session")
            return
        if path == "/flaky" and method == "tools/call":
            self._send_status(500)  # initialize works, every call fails
            return
        if path == "/forgets-session":
            if method == "initialize":
                self.state["fs_armed"] = True
            elif method == "tools/call" and self.state.get("fs_armed") and not self.state.get("fs_spent"):
                self.state["fs_spent"] = True
                self._rpc_error(400, msg.get("id"), -32600, "session expired")
                return
            # after the client's one re-initialize the server behaves again
        result = result_for(method, msg.get("params"), path)
        if isinstance(result, dict) and "__error__" in result:
            self._rpc_error(200, msg.get("id"), result["__error__"]["code"],
                            result["__error__"]["message"])
            return
        body = {"jsonrpc": "2.0", "id": msg.get("id"), "result": result}
        extra = {"Mcp-Session-Id": SESSION_ID} if method == "initialize" else None
        if path == "/sse":
            self._send_sse(200, body, extra)
        else:
            self._send_json(200, body, extra)

    # -- legacy HTTP+SSE transport ---------------------------------------------

    def _legacy_channel(self):
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Connection", "close")
        self.end_headers()
        try:
            self.wfile.write(b"event: endpoint\ndata: /legacy/messages\n\n")
            self.wfile.flush()
        except Exception:
            return
        while not self.server.stop_flag.wait(0.2):
            try:
                msg = self.server.legacy_queue.get_nowait()
            except queue.Empty:
                try:
                    self.wfile.write(b": ping\n\n")
                    self.wfile.flush()
                except Exception:
                    return
                continue
            try:
                self.wfile.write(("event: message\ndata: %s\n\n" % json.dumps(msg)).encode("utf-8"))
                self.wfile.flush()
            except Exception:
                return

    def _legacy_message(self):
        msg = self._read_json()
        if msg is None:
            return
        self.state["requests"].append({
            "path": "/legacy/messages", "method": msg.get("method"), "id": msg.get("id"),
            "session": self.headers.get("Mcp-Session-Id"), "params": msg.get("params"),
        })
        if "id" in msg:
            result = result_for(msg.get("method"), msg.get("params"), "/legacy")
            if isinstance(result, dict) and "__error__" in result:
                self.server.legacy_queue.put({
                    "jsonrpc": "2.0", "id": msg.get("id"), "error": result["__error__"]})
            else:
                self.server.legacy_queue.put(
                    {"jsonrpc": "2.0", "id": msg.get("id"), "result": result})
        self._send_status(202)

    # -- helpers ------------------------------------------------------------

    def _rpc_error(self, status, rpc_id, code, message):
        self._send_json(status, {"jsonrpc": "2.0", "id": rpc_id,
                                 "error": {"code": code, "message": message}})

    def _read_json(self):
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        raw = self.rfile.read(length) if length else b""
        try:
            return json.loads(raw.decode("utf-8"))
        except Exception:
            self._send_raw(400, "text/plain", b"bad json body")
            return None

    def _send_json(self, status, obj, extra=None):
        self._send_raw(status, "application/json", json.dumps(obj).encode("utf-8"), extra)

    def _send_sse(self, status, obj, extra=None):
        body = ("event: message\ndata: %s\n\n" % json.dumps(obj)).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Connection", "close")
        self._send_body(body, extra)

    def _send_raw(self, status, ctype, body, extra=None):
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self._send_body(body, extra)

    def _send_body(self, body, extra=None):
        self.send_header("Content-Length", str(len(body)))
        for key, value in (extra or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def _send_status(self, status):
        self.send_response(status)
        self.send_header("Content-Length", "0")
        self.end_headers()


def make_server(host="127.0.0.1", port=0):
    """A started ThreadingHTTPServer with every scenario; the caller owns shutdown."""
    server = ThreadingHTTPServer((host, port), FakeMcpHandler)
    server.daemon_threads = True
    server.state = {
        "requests": [],      # every JSON-RPC message seen, with path and session header
        "notifications": [],
        "timeouts": 0,       # requests that reached /timeout
        "fs_armed": False,   # /forgets-session: armed by initialize
        "fs_spent": False,   # /forgets-session: the one expired reply already sent
    }
    server.legacy_queue = queue.Queue()
    server.stop_flag = threading.Event()
    return server


def main():
    parser = argparse.ArgumentParser(description="fake MCP server for host tests")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--scenario", default="all",
                        help="all scenarios are always served; the URL path selects one")
    args = parser.parse_args()
    server = make_server(port=args.port)
    port = server.server_address[1]
    print("fake-mcp on http://127.0.0.1:%d/ (scenario: %s)" % (port, args.scenario))
    print("paths: / /sse /huge /flaky /forgets-session /unauthorized /invalid /timeout /legacy")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.stop_flag.set()
        server.server_close()


if __name__ == "__main__":
    main()
