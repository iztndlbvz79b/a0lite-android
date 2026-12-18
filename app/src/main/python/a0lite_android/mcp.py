"""MCP client transport: remote servers over streamable HTTP, legacy SSE fallback.

Standard library only, imports cleanly off-device. TLS verification stays on, plain
http is allowed only for localhost and private LAN hosts, redirects never cross hosts,
every failure becomes a short string a caller can show, and header values are never
logged or echoed anywhere.
"""

import json
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

PROTOCOL_VERSION = "2025-06-18"
CLIENT_NAME = "a0lite"
CLIENT_VERSION = "1.0"
TOOL_TEXT_CAP = 200_000
TRUNCATION_NOTE = "\n[truncated, 200 KB cap]"
MAX_BODY = 20 * 1024 * 1024
PAGE_CAP = 50


class McpError(Exception):
    """Short, user-showable transport failure."""


class McpRpcError(McpError):
    """The server answered the request with a JSON-RPC error."""


class OAuthRequired(McpError):
    """HTTP 401 with a WWW-Authenticate challenge: OAuth discovery may recover.

    resource_metadata carries the RFC 9728 URL the challenge names, when it did;
    the message stays short and never echoes header values."""

    def __init__(self, resource_metadata=None):
        super().__init__("HTTP 401: authentication required (OAuth)")
        self.resource_metadata = resource_metadata


class _SessionExpired(McpError):
    """The server lost the session: re-initialize once, retry the call once."""


class _FallbackTransport(McpError):
    """The streamable HTTP POST was rejected: try the older HTTP+SSE transport."""


def _is_local_host(host):
    """Plain http is only allowed for loopback and private LAN addresses."""
    host = (host or "").strip().lower()
    if host.startswith("[") and host.endswith("]"):
        host = host[1:-1]
    if not host:
        return False
    if host == "localhost" or host == "::1" or host.endswith(".local") or host.startswith("127."):
        return True
    m = re.match(r"^(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}$", host)
    if m:
        a, b = int(m.group(1)), int(m.group(2))
        if a == 10 or (a == 192 and b == 168) or (a == 172 and 16 <= b <= 31):
            return True
    return False


def check_url(url):
    """Validate an MCP endpoint URL; raises ValueError for anything unsafe."""
    parts = urllib.parse.urlsplit(str(url or ""))
    if parts.scheme not in ("http", "https"):
        raise ValueError("unsupported URL scheme")
    if not parts.hostname:
        raise ValueError("URL has no host")
    if parts.scheme == "http" and not _is_local_host(parts.hostname):
        raise ValueError("https required")
    return url


def _challenge_param(header, name):
    """One parameter of a WWW-Authenticate challenge header, or None.

    Commas inside quoted values do not split; the scheme token has no '=' and
    never matches."""
    for part in re.split(r',(?=(?:[^"]*"[^"]*")*[^"]*$)', str(header or "")):
        if "=" not in part:
            continue
        key, _, value = part.partition("=")
        if key.strip().lower() != str(name).lower():
            continue
        value = value.strip()
        if len(value) >= 2 and value.startswith('"') and value.endswith('"'):
            value = value[1:-1]
        return value
    return None


def _looks_expired(text):
    """Session-expiry markers, in HTTP error bodies and JSON-RPC error messages alike."""
    low = (text or "").lower()
    return "session" in low and any(m in low for m in ("expired", "not found", "unknown", "invalid"))


def _short_error(exc, timeout):
    """Map any network exception to a short string; never echoes headers or secrets."""
    reason = getattr(exc, "reason", None)
    text = str(reason) if reason is not None else str(exc)
    text = (text or exc.__class__.__name__).strip()
    low = text.lower()
    kind = type(reason).__name__ if reason is not None else exc.__class__.__name__
    if kind == "gaierror" or "getaddrinfo" in low or "name or service not known" in low \
            or "nodename" in low or "no address associated" in low or "name resolution" in low:
        return "DNS failure: " + text[:200]
    if kind == "SSLError" or "certificate" in low or "ssl" in low or "handshake" in low:
        return "TLS error: " + text[:200]
    if isinstance(exc, TimeoutError) or (reason is not None and isinstance(reason, TimeoutError)) \
            or "timed out" in low or "timeout" in low:
        return "timeout after %gs" % (timeout,)
    if "refused" in low or "reset" in low or "broken pipe" in low or "aborted" in low \
            or "closed" in low or "disconnected" in low or "bad status line" in low:
        return "server closed connection"
    return "connection failed: " + text[:200]


class _RedirectGuard(urllib.request.HTTPRedirectHandler):
    """Redirects may upgrade in place but never leave the original host."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        old = (urllib.parse.urlsplit(req.full_url).hostname or "").lower()
        new = (urllib.parse.urlsplit(newurl).hostname or "").lower()
        if new != old:
            raise McpError("redirect to a different host blocked")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


_OPENER = urllib.request.build_opener(_RedirectGuard())  # default handlers: TLS verification on


class McpClient:
    """JSON-RPC client for one remote MCP server endpoint."""

    def __init__(self, url, headers=None, timeout=60.0):
        check_url(url)
        self.url = url
        self.extra_headers = dict(headers or {})
        self.timeout = float(timeout)
        self.session_id = None
        self._rpc_id = 0
        self._legacy = False
        self._legacy_state = None

    # -- protocol calls -------------------------------------------------

    def initialize(self):
        """Handshake; returns the server's result (serverInfo, protocolVersion)."""
        result = self._rpc("initialize", {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {},
            "clientInfo": {"name": CLIENT_NAME, "version": CLIENT_VERSION},
        })
        try:  # the spec wants notifications/initialized right after; best effort
            self._notify("notifications/initialized")
        except Exception:
            pass
        return result

    def list_tools(self):
        """tools/list across nextCursor pages (capped); returns the raw tool dicts."""
        tools = []
        cursor = None
        for _ in range(PAGE_CAP):
            result = self._rpc("tools/list", {"cursor": cursor} if cursor else {})
            tools.extend(t for t in (result or {}).get("tools") or [] if isinstance(t, dict))
            cursor = (result or {}).get("nextCursor")
            if not cursor:
                break
        return tools

    def call_tool(self, name, arguments):
        """tools/call; text blocks joined with newlines, isError prefixed, 200 KB cap."""
        result = self._rpc("tools/call", {"name": name, "arguments": dict(arguments or {})})
        result = result if isinstance(result, dict) else {}
        parts = [b.get("text") for b in result.get("content") or []
                 if isinstance(b, dict) and b.get("type") == "text" and isinstance(b.get("text"), str)]
        text = "\n".join(parts)
        if result.get("isError"):
            text = "tool error: " + text
        if len(text) > TOOL_TEXT_CAP:
            text = text[:TOOL_TEXT_CAP] + TRUNCATION_NOTE
        return text

    def close(self):
        """HTTP DELETE carrying the session id; every failure is ignored."""
        state = self._legacy_state
        if state is not None and state.get("resp") is not None:
            try:
                state["resp"].close()
            except Exception:
                pass
        if self.session_id:
            try:
                _status, _headers, resp = self._send(self.url, method="DELETE")
                try:
                    resp.read(1)
                except Exception:
                    pass
                resp.close()
            except Exception:
                pass
            self.session_id = None

    # -- request plumbing ------------------------------------------------

    def _rpc(self, method, params=None):
        retried = False
        while True:
            try:
                return self._dispatch(method, params)
            except _SessionExpired:
                if retried or method == "initialize":
                    raise
                retried = True
                self.session_id = None
                self.initialize()  # one re-handshake, then the call is retried once below

    def _notify(self, method, params=None):
        payload = {"jsonrpc": "2.0", "method": method}
        if params is not None:
            payload["params"] = params
        if self._legacy:
            self._legacy_roundtrip(payload, want_result=False)
            return
        _status, _headers, resp = self._send(self.url, json.dumps(payload).encode("utf-8"))
        try:
            resp.read(MAX_BODY)
        except Exception:
            pass
        resp.close()

    def _dispatch(self, method, params):
        if self._legacy:
            payload = self._payload(method, params, self._next_id())
            return self._check(self._legacy_roundtrip(payload, want_result=True))
        rpc_id = self._next_id()
        body = json.dumps(self._payload(method, params, rpc_id)).encode("utf-8")
        can_fallback = method == "initialize" and self.session_id is None
        resp = None
        try:
            try:
                status, headers, resp = self._send(self.url, body)
                ctype = (headers.get("Content-Type") or "").lower() if headers else ""
                if can_fallback and "text/html" in ctype:
                    raise _FallbackTransport("html response")
                self._capture_session(headers)
                if status == 202:
                    raise McpError("invalid JSON response")
                if "text/event-stream" in ctype:
                    return self._check(self._sse_response(self._resp_lines(resp), rpc_id))
                raw = self._read_body(resp)
                if raw[:32].lstrip().lower().startswith((b"event:", b"data:")):
                    return self._check(self._sse_response(iter(raw.splitlines(keepends=True)), rpc_id))
                return self._check(self._decode_json(raw))
            except _FallbackTransport as fb:
                if not can_fallback:
                    raise McpError(str(fb)) from None
                self._legacy_start()
                payload = self._payload(method, params, rpc_id)
                return self._check(self._legacy_roundtrip(payload, want_result=True))
        finally:
            if resp is not None:
                try:
                    resp.close()
                except Exception:
                    pass

    @staticmethod
    def _payload(method, params, rpc_id):
        payload = {"jsonrpc": "2.0", "id": rpc_id, "method": method}
        if params is not None:
            payload["params"] = params
        return payload

    def _next_id(self):
        self._rpc_id += 1
        return self._rpc_id

    def _capture_session(self, headers):
        sid = headers.get("Mcp-Session-Id") if headers else None
        if sid:
            self.session_id = sid

    def _base_headers(self):
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json, text/event-stream",
            "MCP-Protocol-Version": PROTOCOL_VERSION,
        }
        if self.session_id:
            headers["Mcp-Session-Id"] = self.session_id
        headers.update(self.extra_headers)
        return headers

    def _send(self, url, body=None, method=None, accept=None):
        """One HTTP round trip; connection failures retry exactly once after 1s, never loop."""
        headers = self._base_headers()
        if accept:
            headers["Accept"] = accept
        req = urllib.request.Request(url, data=body, headers=headers, method=method)
        attempt = 0
        while True:
            attempt += 1
            try:
                resp = _OPENER.open(req, timeout=self.timeout)
            except urllib.error.HTTPError as e:
                raw = b""
                try:
                    raw = e.read(MAX_BODY + 1) or b""
                except Exception:
                    pass
                try:
                    e.close()
                except Exception:
                    pass
                self._classify(e.code, e.headers, raw)  # always raises
            except McpError:
                raise
            except Exception as exc:
                short = _short_error(exc, self.timeout)
                if short.startswith("timeout") or attempt >= 2:
                    raise McpError(short)
                time.sleep(1.0)
                continue
            return getattr(resp, "status", 200), resp.headers, resp

    def _classify(self, code, headers, raw):
        """Turn an HTTP error status into the right exception (always raises)."""
        text = raw[:4096].decode("utf-8", "replace")
        if code == 401:
            www = headers.get("WWW-Authenticate") if headers is not None else None
            if www:
                raise OAuthRequired(_challenge_param(www, "resource_metadata"))
            raise McpError("HTTP 401")
        if code == 403:
            raise McpError("HTTP 403")
        err_text = text
        try:
            parsed = json.loads(raw.decode("utf-8", "replace"))
            if isinstance(parsed, dict) and isinstance(parsed.get("error"), dict):
                err_text = str(parsed["error"].get("message") or text)
        except Exception:
            pass
        if _looks_expired(err_text):
            raise _SessionExpired("session expired")
        if code in (404, 405):
            raise _FallbackTransport("HTTP %d" % code)
        if code >= 500:
            raise McpError("HTTP 5xx: %d" % code)
        raise McpError("HTTP %d" % code)

    @staticmethod
    def _read_body(resp):
        try:
            raw = resp.read(MAX_BODY + 1)
        except Exception:
            raise McpError("server closed connection")
        if len(raw) > MAX_BODY:
            raise McpError("response too large")
        return raw

    @staticmethod
    def _decode_json(raw):
        if not raw or not raw.strip():
            raise McpError("invalid JSON response")
        try:
            msg = json.loads(raw.decode("utf-8", "replace"))
        except Exception:
            raise McpError("invalid JSON response")
        if not isinstance(msg, dict):
            raise McpError("invalid JSON response")
        return msg

    @staticmethod
    def _check(msg):
        """Validate a JSON-RPC response; returns the result or raises."""
        if not isinstance(msg, dict):
            raise McpError("invalid JSON response")
        err = msg.get("error")
        if isinstance(err, dict):
            text = str(err.get("message") or err.get("code") or "error")
            if _looks_expired(text):
                raise _SessionExpired("session expired")
            code = err.get("code")
            raise McpRpcError("RPC error %s: %s" % (code if code is not None else "?", text[:200]))
        return msg.get("result") if "result" in msg else msg

    # -- SSE parsing -----------------------------------------------------

    @staticmethod
    def _resp_lines(resp):
        while True:
            chunk = resp.readline()
            if not chunk:
                return
            yield chunk

    def _sse_response(self, lines, rpc_id):
        """Parse an SSE stream: the first response for our id wins, else the last one."""
        last = None
        bad = False
        data = []
        try:
            for chunk in lines:
                line = chunk.decode("utf-8", "replace").rstrip("\r\n")
                if not line:
                    payload = "\n".join(data).strip()
                    data = []
                    if not payload:
                        continue
                    try:
                        msg = json.loads(payload)
                    except Exception:
                        bad = True
                        continue
                    if isinstance(msg, dict):
                        if "result" in msg or "error" in msg or msg.get("id") == rpc_id:
                            return msg
                        last = msg
                    continue
                if line.startswith(":"):
                    continue  # keepalive comment
                head = line[:6].lower()
                if head.startswith("data:"):
                    data.append(line[5:].strip())
                # event:/id:/retry: fields carry nothing we need beyond the data itself
        except Exception as exc:
            if last is not None and ("result" in last or "error" in last):
                return last
            raise McpError(_short_error(exc, self.timeout))
        if last is not None and ("result" in last or "error" in last):
            return last
        raise McpError("invalid JSON response" if bad else "server closed connection")

    # -- legacy HTTP+SSE transport (2024-11-05) ---------------------------

    def _legacy_start(self):
        """Open the GET event channel the older transport uses for server->client messages."""
        state = {"endpoint": None, "messages": {}, "error": None, "resp": None,
                 "cond": threading.Condition()}
        self._legacy = True
        self._legacy_state = state
        threading.Thread(target=self._legacy_reader, args=(state,), daemon=True).start()
        return state

    def _legacy_reader(self, state):
        try:
            _status, _headers, resp = self._send(self.url, accept="text/event-stream")
            state["resp"] = resp
            event = None
            while True:
                try:
                    chunk = resp.readline()
                except Exception as exc:
                    if _short_error(exc, self.timeout).startswith("timeout"):
                        continue  # idle keepalive wait; stay on the channel
                    raise
                if not chunk:
                    break
                line = chunk.decode("utf-8", "replace").rstrip("\r\n")
                if not line:
                    continue
                if line.startswith(":"):
                    continue
                head = line[:6].lower()
                if head.startswith("event:"):
                    event = line[6:].strip()
                elif head.startswith("data:"):
                    self._legacy_data(state, event, line[5:].strip())
                    event = None
        except Exception as exc:
            with state["cond"]:
                state["error"] = _short_error(exc, self.timeout)
                state["cond"].notify_all()

    def _legacy_data(self, state, event, payload):
        payload = (payload or "").strip()
        if not payload:
            return
        if event == "endpoint" or not payload.startswith("{"):
            with state["cond"]:
                state["endpoint"] = urllib.parse.urljoin(self.url, payload)
                state["cond"].notify_all()
            return
        try:
            msg = json.loads(payload)
        except Exception:
            return
        if isinstance(msg, dict) and msg.get("id") is not None:
            with state["cond"]:
                state["messages"][msg["id"]] = msg
                state["cond"].notify_all()

    def _legacy_roundtrip(self, payload, want_result):
        """POST a JSON-RPC message; the response arrives on the GET channel, matched by id."""
        state = self._legacy_state or self._legacy_start()
        endpoint = self._legacy_wait(state, "endpoint", lambda s: s["endpoint"])
        body = json.dumps(payload).encode("utf-8")
        try:
            _status, headers, resp = self._send(endpoint, body)
        except _FallbackTransport as fb:
            raise McpError(str(fb)) from None
        self._capture_session(headers)
        raw = self._read_body(resp)
        try:
            resp.close()
        except Exception:
            pass
        if want_result and raw.strip():
            try:
                msg = json.loads(raw.decode("utf-8", "replace"))
            except Exception:
                msg = None
            if isinstance(msg, dict) and msg.get("id") == payload.get("id"):
                return msg
        if not want_result:
            return None
        return self._legacy_wait(state, "message",
                                 lambda s: s["messages"].pop(payload.get("id"), None))

    def _legacy_wait(self, state, what, grab):
        deadline = time.time() + self.timeout
        with state["cond"]:
            while True:
                found = grab(state)
                if found is not None:
                    return found
                if state["error"]:
                    raise McpError(state["error"])
                remaining = deadline - time.time()
                if remaining <= 0:
                    raise McpError("timeout after %gs waiting for legacy %s" % (self.timeout, what))
                state["cond"].wait(min(remaining, 0.5))
