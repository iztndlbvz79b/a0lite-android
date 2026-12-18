#!/usr/bin/env python3
"""Host tests for the MCP OAuth layer (unittest, run with python3 tools/test_oauth.py).

Starts a local OAuth authorization server with an MCP endpoint on a loopback port and
covers discovery, PKCE, the authorization-code exchange, refresh, the 401 -> refresh
-> retry path in the ConnectorStore, catalog installs and bearer/header/none backward
compatibility (the fake MCP server serves those). Standard library only, no network
beyond 127.0.0.1.
"""

import json
import os
import socket
import sys
import tempfile
import threading
import time
import types
import unittest
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
for _p in (os.path.join(ROOT, "app", "src", "main", "python"),
           os.path.join(ROOT, "app", "src", "main", "python", "a0lite"),
           os.path.join(ROOT, "app", "src", "main", "python", "a0lite_android"),
           HERE):
    if _p not in sys.path:
        sys.path.insert(0, _p)

import fake_mcp_server
from a0lite_android import mcp
from a0lite_android import oauth
import extensions.connectors as connectors
import extensions.android_connectors as ac

CODE = "auth-test-code-1"


class DictSecrets:
    """What the app hands the store on the device; a dict on the host."""

    def __init__(self):
        self.data = {}

    def put(self, key, value):
        self.data[str(key)] = str(value)

    def get(self, key):
        return self.data.get(str(key))

    def delete(self, key):
        self.data.pop(str(key), None)

    def keys(self):
        return list(self.data)


class OAuthHandler(BaseHTTPRequestHandler):
    """Authorization server, protected-resource metadata and an MCP endpoint in one;
    all mutable state hangs off the server instance, like fake_mcp_server."""

    protocol_version = "HTTP/1.0"

    def log_message(self, fmt, *args):  # keep host test output clean
        pass

    @property
    def s(self):
        return self.server.state

    # -- routes ------------------------------------------------------------

    def do_GET(self):
        path = self.path.split("?")[0]
        self.s["requests"].append({"path": path, "kind": "GET"})
        if path in ("/.well-known/oauth-protected-resource/mcp",
                    "/.well-known/oauth-protected-resource"):
            self._json(200, {"resource": self.s["base"] + "/mcp",
                             "authorization_servers": [self.s["base"]]})
        elif path == "/.well-known/oauth-authorization-server":
            doc = {
                "issuer": self.s["base"],
                "authorization_endpoint": self.s["base"] + "/authorize",
                "token_endpoint": self.s["base"] + "/token",
                "revocation_endpoint": self.s["base"] + "/revoke",
            }
            if not self.s["no_registration"]:  # GitHub Copilot-style: no DCR at all
                doc["registration_endpoint"] = self.s["base"] + "/register"
            self._json(200, doc)
        elif path == "/client-metadata":
            if self.s["client_metadata"] is not None:
                self._json(200, self.s["client_metadata"])
            else:
                self._json(404, {"error": "not found"})
        elif path == "/mcp":
            self._challenge()  # streamable HTTP: tools are POST-only here
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        path = self.path.split("?")[0]
        if path == "/token":
            self._token()
        elif path == "/register":
            self._register()
        elif path == "/revoke":
            self.s["revoked"].append(self._form().get("token"))
            self._status(200)
        elif path == "/mcp":
            self._mcp()
        else:
            self._json(404, {"error": "not found"})

    # -- scenarios -----------------------------------------------------------

    def _mcp(self):
        auth = self.headers.get("Authorization") or ""
        if not self.s["valid_access"] or auth != "Bearer " + self.s["valid_access"]:
            self.s["requests"].append({"path": "/mcp", "kind": "401"})
            self._challenge()
            return
        msg = self._read_json()
        method = msg.get("method")
        self.s["requests"].append({"path": "/mcp", "kind": str(method)})
        if method == "initialize":
            result = {"protocolVersion": "2025-06-18", "capabilities": {"tools": {}},
                      "serverInfo": {"name": "oauth-mcp", "version": "1.0.0"}}
        elif method == "tools/list":
            result = {"tools": [{"name": "echo", "description": "echoes back",
                                 "inputSchema": {"type": "object", "properties": {}}}]}
        elif method == "tools/call":
            result = {"content": [{"type": "text", "text": "echo: ok"}], "isError": False}
        else:
            result = {}
        self._json(200, {"jsonrpc": "2.0", "id": msg.get("id"), "result": result})

    def _token(self):
        form = self._form()
        self.s["requests"].append({"path": "/token", "grant": form.get("grant_type"),
                                   "basic": bool(self.headers.get("Authorization")),
                                   "form": dict(form),
                                   "redirect_uri": form.get("redirect_uri")})
        grant = form.get("grant_type")
        if grant == "authorization_code":
            if self.s["code_used"] or form.get("code") != self.s["code"]:
                self._json(400, {"error": "invalid_grant"})
                return
            if form.get("code_verifier") != (self.s["verifier"] or ""):
                self._json(400, {"error": "invalid_grant"})  # the AS checks PKCE itself
                return
            if self.s["require_basic"] and not self.headers.get("Authorization"):
                self._json(400, {"error": "invalid_client"})
                return
            self.s["code_used"] = True
            self._issue()
        elif grant == "refresh_token":
            if self.s["fail_refresh"]:
                self._json(400, {"error": "invalid_grant"})
                return
            if form.get("refresh_token") != self.s["refresh"]:
                self._json(400, {"error": "invalid_grant"})
                return
            self._issue()
        else:
            self._json(400, {"error": "unsupported_grant_type"})

    def _issue(self):
        self.s["n"] += 1
        access, refresh = "at-%d" % self.s["n"], "rt-%d" % self.s["n"]
        self.s["valid_access"] = access
        self.s["refresh"] = refresh
        self._json(200, {"access_token": access, "token_type": "Bearer",
                         "expires_in": 3600, "refresh_token": refresh,
                         "scope": "read write"})

    def _register(self):
        body = self._read_json()  # what the client asked to be registered as
        self.s["registrations"] += 1
        self.s["requests"].append({"path": "/register", "kind": "POST", "body": body})
        doc = {"client_id": "dyn-client-%d" % self.s["registrations"],
               "client_name": "A0 Lite",
               "redirect_uris": [oauth.REDIRECT_URI],
               "grant_types": ["authorization_code", "refresh_token"],
               "response_types": ["code"],
               "token_endpoint_auth_method": "none"}
        if self.s["client_secret"]:
            doc["client_secret"] = self.s["client_secret"]
        self._json(200, doc)

    def _challenge(self):
        self.send_response(401)
        self.send_header("WWW-Authenticate",
                         'Bearer realm="mcp", resource_metadata="%s'
                         '/.well-known/oauth-protected-resource/mcp"' % self.s["base"])
        self._body(json.dumps({"error": "unauthorized"}).encode("utf-8"))

    # -- helpers -------------------------------------------------------------

    def _form(self):
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        raw = self.rfile.read(length) if length else b""
        return {k: v[0] for k, v in urllib.parse.parse_qs(
            raw.decode("utf-8", "replace"), keep_blank_values=True).items()}

    def _read_json(self):
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        raw = self.rfile.read(length) if length else b""
        try:
            return json.loads(raw.decode("utf-8"))
        except Exception:
            self._json(400, {"error": "bad json"})
            return {}

    def _json(self, status, obj):
        self._body(json.dumps(obj).encode("utf-8"), status=status)

    def _status(self, status):
        self._body(b"", status=status)

    def _body(self, body, status=200):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def make_as_server():
    """A started ThreadingHTTPServer acting as OAuth AS + protected resource + MCP."""
    server = ThreadingHTTPServer(("127.0.0.1", 0), OAuthHandler)
    server.daemon_threads = True
    base = "http://127.0.0.1:%d" % server.server_address[1]
    server.state = {
        "base": base,
        "code": CODE,
        "code_used": False,
        "verifier": None,       # the PKCE verifier the AS demands for the code
        "n": 0,
        "valid_access": None,   # the one bearer token /mcp accepts right now
        "refresh": None,        # the one refresh token /token accepts right now
        "fail_refresh": False,
        "require_basic": False,
        "client_secret": None,
        "no_registration": False,   # GitHub-style AS: no registration_endpoint at all
        "client_metadata": None,    # the Client ID Metadata Document served at /client-metadata
        "registrations": 0,
        "revoked": [],
        "requests": [],
    }
    return server


class OAuthTestBase(unittest.TestCase):
    """One fresh store, secrets backend and AS server per test."""

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="a0lite-oauth-")
        self.secrets = DictSecrets()
        self.store = connectors.ConnectorStore(self.tmp, self.secrets)  # configures oauth
        self.server = make_as_server()
        self.base = self.server.state["base"]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self._stop_server)
        with oauth._lock:  # the process-wide metadata cache must not leak between tests
            oauth._metadata.clear()
        saved = ac._store
        ac._store = self.store
        self.addCleanup(self._restore_ac_store, saved)

    def _stop_server(self):
        self.server.shutdown()
        self.server.server_close()

    def _restore_ac_store(self, saved):
        ac._store = saved

    def add_oauth_entry(self, scopes=("read", "write")):
        entry = self.store.add("OAuth Conn", self.base + "/mcp", "oauth", None, None,
                               scopes=list(scopes))
        return entry["id"]

    def login(self, cid, scopes=("read", "write")):
        """start + complete against the local AS; returns (state, result)."""
        started = oauth.start(cid, self.base + "/mcp", list(scopes))
        self.assertIn("authorization_url", started, str(started))
        state = started["state"]
        record = json.loads(self.secrets.get("oauth/pending/" + state))
        self.server.state["verifier"] = record["verifier"]
        uri = "a0lite://oauth/callback?code=" + CODE + "&state=" + state
        return state, oauth.complete(uri, state)


class DiscoveryTest(OAuthTestBase):
    def test_discovery_follows_the_challenge_to_the_as_metadata(self):
        meta = oauth.discover(self.base + "/mcp", 5.0)
        self.assertEqual(meta.get("token_endpoint"), self.base + "/token")
        self.assertEqual(meta.get("authorization_endpoint"), self.base + "/authorize")
        self.assertEqual(meta.get("revocation_endpoint"), self.base + "/revoke")
        # the first discovery read the challenge, the protected resource and the AS
        self.assertEqual(len(self.server.state["requests"]), 3)
        # cached per issuer: a second call adds no requests at all
        oauth.discover(self.base + "/mcp", 5.0)
        self.assertEqual(len(self.server.state["requests"]), 3)

    def test_401_challenge_raises_oauth_required_with_resource_metadata(self):
        with self.assertRaises(mcp.OAuthRequired) as ctx:
            mcp.McpClient(self.base + "/mcp").initialize()
        self.assertEqual(ctx.exception.resource_metadata,
                         self.base + "/.well-known/oauth-protected-resource/mcp")
        self.assertEqual(str(ctx.exception), "HTTP 401: authentication required (OAuth)")


class StartTest(OAuthTestBase):
    def test_pkce_s256_rfc7636_vector(self):
        verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        self.assertEqual(oauth.pkce_challenge(verifier),
                         "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")

    def test_start_builds_authorization_url_and_pending_record(self):
        cid = self.add_oauth_entry()
        result = oauth.start(cid, self.base + "/mcp", ["read", "write"])
        self.assertIn("authorization_url", result)
        url, state = result["authorization_url"], result["state"]
        self.assertTrue(url.startswith(self.base + "/authorize?"), url)
        self.assertEqual(len(state), 64)  # 32 random bytes, hex
        params = urllib.parse.parse_qs(urllib.parse.urlsplit(url).query)
        self.assertEqual(params["response_type"], ["code"])
        self.assertEqual(params["client_id"], ["dyn-client-1"])
        self.assertEqual(params["redirect_uri"], [oauth.REDIRECT_URI])
        self.assertEqual(params["scope"], ["read write"])
        self.assertEqual(params["state"], [state])
        self.assertEqual(params["code_challenge_method"], ["S256"])
        # dynamic client registration ran once and is remembered in the secrets backend
        self.assertEqual(self.server.state["registrations"], 1)
        self.assertEqual(self.secrets.get(cid + "/oauth/client"), "dyn-client-1")
        # the pending flow lives in the secrets backend, never in the config file
        record = json.loads(self.secrets.get("oauth/pending/" + state))
        self.assertEqual(record["connector_id"], cid)
        self.assertEqual(record["redirect_uri"], oauth.REDIRECT_URI)
        self.assertTrue(43 <= len(record["verifier"]) <= 128)
        self.assertEqual(params["code_challenge"],
                         [oauth.pkce_challenge(record["verifier"])])
        with open(os.path.join(self.tmp, "connectors.json"), encoding="utf-8") as fh:
            self.assertNotIn(record["verifier"], fh.read())
        # a second start reuses the registered client, no second registration
        oauth.start(cid, self.base + "/mcp", ["read", "write"])
        self.assertEqual(self.server.state["registrations"], 1)

    def test_start_with_explicit_client_id_skips_registration(self):
        cid = self.add_oauth_entry()
        result = oauth.start(cid, self.base + "/mcp", ["read"], client_id="pre-registered")
        self.assertEqual(urllib.parse.parse_qs(
            urllib.parse.urlsplit(result["authorization_url"]).query)["client_id"],
            ["pre-registered"])
        self.assertEqual(self.server.state["registrations"], 0)

    def test_start_discovery_failure_is_a_short_error(self):
        result = oauth.start("cid-lonely", "http://127.0.0.1:9/mcp", ["read"])
        self.assertIn("error", result)
        self.assertNotIn("authorization_url", result)
        self.assertEqual(oauth.status("cid-lonely"), "none")


class StateValidationTest(OAuthTestBase):
    def test_unknown_state_rejected(self):
        out = oauth.complete("a0lite://oauth/callback?code=x&state=nope", "nope")
        self.assertFalse(out.get("ok"))
        self.assertIn("state", out["error"])
        out = oauth.complete("a0lite://oauth/callback?code=x", "")
        self.assertFalse(out.get("ok"))

    def test_stale_pending_rejected_and_swept(self):
        cid = self.add_oauth_entry()
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        state, key = started["state"], "oauth/pending/" + started["state"]
        record = json.loads(self.secrets.get(key))
        record["created"] = int(time.time()) - oauth.PENDING_TTL - 5
        self.secrets.put(key, json.dumps(record))
        out = oauth.complete("a0lite://oauth/callback?code=x&state=" + state, state)
        self.assertFalse(out.get("ok"))
        self.assertIn("stale", out["error"])
        self.assertIsNone(self.secrets.get(key))

    def test_state_in_uri_must_match(self):
        cid = self.add_oauth_entry()
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        out = oauth.complete("a0lite://oauth/callback?code=x&state=other",
                             started["state"])
        self.assertFalse(out.get("ok"))
        self.assertIn("mismatch", out["error"])

    def test_complete_error_codes(self):
        # machine-readable codes for MainActivity's forged-callback suppression
        cid = self.add_oauth_entry()
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        state, key = started["state"], "oauth/pending/" + started["state"]
        out = oauth.complete("a0lite://oauth/callback?code=x", "")
        self.assertEqual(out.get("code"), "missing_state")
        out = oauth.complete("a0lite://oauth/callback?code=x&state=nope", "nope")
        self.assertEqual(out.get("code"), "unknown_state")
        out = oauth.complete("a0lite://oauth/callback", state)  # no code in the uri
        self.assertEqual(out.get("code"), "missing_code")
        out = oauth.complete("a0lite://oauth/callback?code=x&state=other", state)
        self.assertEqual(out.get("code"), "state_mismatch")
        record = json.loads(self.secrets.get(key))
        record["created"] = int(time.time()) - oauth.PENDING_TTL - 5
        self.secrets.put(key, json.dumps(record))
        out = oauth.complete("a0lite://oauth/callback?code=x&state=" + state, state)
        self.assertEqual(out.get("code"), "expired")
        # an unreachable token endpoint surfaces as exchange_failed
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        state, key = started["state"], "oauth/pending/" + started["state"]
        record = json.loads(self.secrets.get(key))
        record["token_endpoint"] = "http://127.0.0.1:9/token"  # nothing listens there
        self.secrets.put(key, json.dumps(record))
        out = oauth.complete("a0lite://oauth/callback?code=" + CODE
                             + "&state=" + state, state)
        self.assertEqual(out.get("code"), "exchange_failed")
        self.assertIsNotNone(self.secrets.get(key))  # the flow survives for a retry


class RegistrationStrategyTest(OAuthTestBase):
    """Provider-aware client registration: static client, Client ID Metadata
    Document, then DCR (GitHub Copilot's MCP offers none of the last one)."""

    def test_static_client_id_used_without_dcr(self):
        self.server.state["no_registration"] = True
        entry = self.store.add("Static Conn", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"], client_id="static-client-1")
        result = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", result, str(result))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(result["authorization_url"]).query)
        self.assertEqual(params["client_id"], ["static-client-1"])
        self.assertEqual(self.server.state["registrations"], 0)
        record = json.loads(self.secrets.get("oauth/pending/" + result["state"]))
        self.assertEqual(record["client_id"], "static-client-1")

    def test_no_registration_without_client_id_actionable_error(self):
        self.server.state["no_registration"] = True
        entry = self.store.add("Plain OAuth", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        result = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertNotIn("authorization_url", result)
        self.assertEqual(result.get("code"), "no_client_registration")
        self.assertIn("client ID", result["error"])
        self.assertIn("dynamic client registration", result["error"])
        self.assertIn("personal access token", result["error"])

    def test_dcr_still_used_when_available(self):
        entry = self.store.add("Dcr Conn", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        result = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", result, str(result))
        self.assertEqual(self.server.state["registrations"], 1)
        register = [r for r in self.server.state["requests"] if r["path"] == "/register"][0]
        self.assertEqual(register["body"]["redirect_uris"], [oauth.REDIRECT_URI])
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(result["authorization_url"]).query)
        self.assertEqual(params["client_id"], ["dyn-client-1"])

    def test_client_metadata_document_supplies_client_id(self):
        self.server.state["client_metadata"] = {"client_id": "md-client-7"}
        entry = self.store.add("Meta Conn", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        self.store._find(entry["id"])["auth"]["clientMetadataUrl"] = (
            self.base + "/client-metadata")
        result = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", result, str(result))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(result["authorization_url"]).query)
        self.assertEqual(params["client_id"], ["md-client-7"])
        self.assertEqual(self.server.state["registrations"], 0)
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/client"), "md-client-7")
        fetches = [r for r in self.server.state["requests"]
                   if r["path"] == "/client-metadata"]
        self.assertEqual(len(fetches), 1)
        # the document is the source of truth while configured: the second start
        # refetches it, still resolves the same id and still registers nothing
        oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertEqual(len([r for r in self.server.state["requests"]
                              if r["path"] == "/client-metadata"]), 2)
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/client"), "md-client-7")
        self.assertEqual(self.server.state["registrations"], 0)

    def test_client_metadata_document_failure_falls_to_actionable_error(self):
        self.server.state["no_registration"] = True
        self.server.state["client_metadata"] = {"no_client_id_here": True}
        entry = self.store.add("Broken Meta", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        self.store._find(entry["id"])["auth"]["clientMetadataUrl"] = (
            self.base + "/client-metadata")
        result = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertEqual(result.get("code"), "no_client_registration")
        self.assertNotIn("authorization_url", result)

    def test_user_client_secret_uses_basic_auth(self):
        self.server.state["no_registration"] = True
        entry = self.store.add("Secret Conn", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"], client_id="static-client-2")
        self.store.update(entry["id"], client_secret="user-secret-1")
        _state, done = self.login(entry["id"], scopes=("read",))
        self.assertTrue(done.get("ok"), str(done))
        token_reqs = [r for r in self.server.state["requests"] if r["path"] == "/token"]
        self.assertEqual(len(token_reqs), 1)
        self.assertTrue(token_reqs[0]["basic"])  # HTTP Basic with the user's secret
        with open(os.path.join(self.tmp, "connectors.json"), encoding="utf-8") as fh:
            self.assertNotIn("user-secret-1", fh.read())
        # the same secret signs the refresh grant
        self.secrets.put(entry["id"] + "/oauth/expires", str(int(time.time()) - 10))
        self.assertEqual(oauth.headers_for(entry["id"]), {"Authorization": "Bearer at-2"})
        refresh_reqs = [r for r in self.server.state["requests"]
                        if r["path"] == "/token" and r["grant"] == "refresh_token"]
        self.assertEqual(len(refresh_reqs), 1)
        self.assertTrue(refresh_reqs[0]["basic"])

    def test_redirect_uri_override(self):
        entry = self.store.add("Redirect Conn", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        override = "a0lite://oauth/callback/github"
        self.store.update(entry["id"], redirect_uri=override)
        started = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", started, str(started))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(started["authorization_url"]).query)
        self.assertEqual(params["redirect_uri"], [override])
        record = json.loads(self.secrets.get("oauth/pending/" + started["state"]))
        self.assertEqual(record["redirect_uri"], override)
        # DCR registers the override too
        register = [r for r in self.server.state["requests"] if r["path"] == "/register"][0]
        self.assertEqual(register["body"]["redirect_uris"], [override])
        # and the token exchange carries it
        self.server.state["verifier"] = record["verifier"]
        done = oauth.complete("a0lite://oauth/callback/github?code=" + CODE
                              + "&state=" + started["state"], started["state"])
        self.assertTrue(done.get("ok"), str(done))
        token_reqs = [r for r in self.server.state["requests"] if r["path"] == "/token"]
        self.assertEqual(token_reqs[0]["redirect_uri"], override)
        # validation: only a0lite:// overrides are stored, empty clears
        self.assertRaises(ValueError, self.store.update, entry["id"],
                          redirect_uri="https://evil.example/cb")
        self.store.update(entry["id"], redirect_uri="")
        self.assertNotIn("redirectUri", self.store._find(entry["id"])["auth"])

    def test_update_client_secret_lifecycle(self):
        entry = self.store.add("Lifecycle Conn", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        self.store.update(entry["id"], client_secret="lifecycle-secret-1")
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/client_secret"),
                         "lifecycle-secret-1")
        returned = self.store.update(entry["id"], name="Lifecycle Conn 2")
        self.assertNotIn("lifecycle-secret-1", json.dumps(returned))
        with open(os.path.join(self.tmp, "connectors.json"), encoding="utf-8") as fh:
            self.assertNotIn("lifecycle-secret-1", fh.read())
        self.store.update(entry["id"], client_secret="")
        self.assertIsNone(self.secrets.get(entry["id"] + "/oauth/client_secret"))
        # a kind change away from oauth wipes a set secret with the rest
        self.store.update(entry["id"], client_secret="lifecycle-secret-2")
        self.store.update(entry["id"], auth_kind="none")
        self.assertIsNone(self.secrets.get(entry["id"] + "/oauth/client_secret"))


    def test_non_a0lite_redirect_override_rejected(self):
        entry = self.store.add("Evil Redirect", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        with self.assertRaises(ValueError) as caught:
            self.store.update(entry["id"], redirect_uri="https://evil.example/cb")
        self.assertIn("a0lite:// scheme", str(caught.exception))
        # the entry keeps no override: start falls back to the app's deep link
        started = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", started, str(started))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(started["authorization_url"]).query)
        self.assertEqual(params["redirect_uri"], [oauth.REDIRECT_URI])
        record = json.loads(self.secrets.get("oauth/pending/" + started["state"]))
        self.assertEqual(record["redirect_uri"], oauth.REDIRECT_URI)

    def test_update_client_metadata_url_round_trip(self):
        self.server.state["client_metadata"] = {"client_id": "rt-client-9"}
        entry = self.store.add("Round Trip", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        doc_url = self.base + "/client-metadata"
        self.store.update(entry["id"], client_metadata_url=doc_url)
        self.assertEqual(self.store._find(entry["id"])["auth"]["clientMetadataUrl"],
                         doc_url)
        # the round-tripped field drives the real strategy chain
        started = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", started, str(started))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(started["authorization_url"]).query)
        self.assertEqual(params["client_id"], ["rt-client-9"])
        self.assertEqual(self.server.state["registrations"], 0)
        # clearing empties the field, and the returned view never carries the URL twice
        returned = self.store.update(entry["id"], client_metadata_url="")
        self.assertNotIn("clientMetadataUrl", returned["auth"])
        self.assertNotIn("clientMetadataUrl", self.store._find(entry["id"])["auth"])


    def test_bad_redirect_uri_update_wipes_nothing(self):
        entry = self.store.add("Bad Redirect", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        _state, done = self.login(entry["id"], scopes=("read",))
        self.assertTrue(done.get("ok"), str(done))
        before = self.store._find(entry["id"])["auth"]
        with self.assertRaises(ValueError):
            self.store.update(entry["id"], redirect_uri="https://evil.example/cb")
        # the rejected update mutated neither the auth dict nor the credentials
        self.assertEqual(self.store._find(entry["id"])["auth"], before)
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/access"), "at-1")
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/refresh"), "rt-1")

    def test_kind_switch_still_wipes_everything(self):
        entry = self.store.add("Switch Wipe", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        _state, done = self.login(entry["id"], scopes=("read",))
        self.assertTrue(done.get("ok"), str(done))
        self.store.update(entry["id"], auth_kind="none")
        oauth_keys = [k for k in self.secrets.keys()
                      if str(k).startswith(entry["id"] + "/oauth")]
        self.assertEqual(oauth_keys, [])
        self.assertEqual(self.store._find(entry["id"])["auth"], {"kind": "none"})

    def test_clearing_client_id_drops_the_cached_copy(self):
        entry = self.store.add("Cached Client", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"], client_id="static-cache-1")
        started = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", started, str(started))
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/client"), "static-cache-1")
        oauth.cancel(started["state"])
        self.store.update(entry["id"], client_id="")
        self.assertNotIn("clientId", self.store._find(entry["id"])["auth"])
        self.assertIsNone(self.secrets.get(entry["id"] + "/oauth/client"))
        # with nothing configured or cached left, the next login registers anew
        restarted = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", restarted, str(restarted))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(restarted["authorization_url"]).query)
        self.assertEqual(params["client_id"], ["dyn-client-1"])
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/client"), "dyn-client-1")


    def test_cap_at_limit_kind_change_raises_and_wipes_nothing(self):
        for i in range(8):  # fill the enabled cap
            self.store.add("Filler %d" % i, self.base + "/mcp", "none", None, None)
        entry = self.store.add("Capped", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        self.assertFalse(entry["enabled"])  # ninth connector starts disabled
        _state, done = self.login(entry["id"], scopes=("read",))
        self.assertTrue(done.get("ok"), str(done))
        self.assertRaises(ValueError, self.store.update, entry["id"],
                          auth_kind="none", enabled=True)
        # the cap check fired in phase 1: no revoke, no wipe, no auth rewrite
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/access"), "at-1")
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/refresh"), "rt-1")
        self.assertEqual(self.store._find(entry["id"])["auth"].get("kind"), "oauth")

    def test_setting_client_metadata_url_drops_the_cached_client(self):
        entry = self.store.add("Meta Swap", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        started = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", started, str(started))
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/client"), "dyn-client-1")
        oauth.cancel(started["state"])
        self.server.state["client_metadata"] = {"client_id": "md-new-9"}
        self.store.update(entry["id"], client_metadata_url=self.base + "/client-metadata")
        # the cached registration id is gone, so the new document outranks it
        self.assertIsNone(self.secrets.get(entry["id"] + "/oauth/client"))
        restarted = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", restarted, str(restarted))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(restarted["authorization_url"]).query)
        self.assertEqual(params["client_id"], ["md-new-9"])
        registrations_before = self.server.state["registrations"]
        self.assertEqual(registrations_before, 1)  # no second DCR for the swap

    def test_phase2_raise_leaves_disk_and_memory_consistent(self):
        entry = self.store.add("Consistent", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        _state, done = self.login(entry["id"], scopes=("read",))
        self.assertTrue(done.get("ok"), str(done))
        live_before = self.store._find(entry["id"])  # refresh may swap the object
        with open(os.path.join(self.tmp, "connectors.json"), encoding="utf-8") as fh:
            disk_before = fh.read()
        real_check = mcp.check_url
        calls = {"n": 0}

        def flaky_check(url):  # phase 1 passes, phase 2 blows up mid-mutation
            calls["n"] += 1
            if calls["n"] >= 2:
                raise ValueError("boom after the name edit")
            return real_check(url)

        mcp.check_url = flaky_check
        try:
            self.assertRaises(ValueError, self.store.update, entry["id"],
                              name="Renamed", url=self.base + "/mcp")
        finally:
            mcp.check_url = real_check
        self.assertEqual(calls["n"], 2)  # both phases ran; only the second raised
        with open(os.path.join(self.tmp, "connectors.json"), encoding="utf-8") as fh:
            self.assertEqual(fh.read(), disk_before)  # disk untouched
        live = self.store._find(entry["id"])
        self.assertEqual(live["name"], "Consistent")  # memory untouched too
        self.assertEqual(live["auth"].get("kind"), "oauth")
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/access"), "at-1")
        self.assertIs(live, live_before)  # the live entry was never swapped or mutated


    def test_document_outranks_a_stale_cached_client(self):
        self.server.state["client_metadata"] = {"client_id": "md-wins-1"}
        entry = self.store.add("Doc Wins", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        self.store.update(entry["id"], client_metadata_url=self.base + "/client-metadata")
        # a stale cached id survives in the secrets store (a lost or crashed
        # cache delete); the configured document must still win
        self.secrets.put(entry["id"] + "/oauth/client", "stale-old-1")
        started = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", started, str(started))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(started["authorization_url"]).query)
        self.assertEqual(params["client_id"], ["md-wins-1"])
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/client"), "md-wins-1")
        self.assertEqual(self.server.state["registrations"], 0)

    def test_whitespace_only_client_id_is_treated_as_cleared(self):
        entry = self.store.add("Blank Client", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"], client_id="blank-old-1")
        started = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", started, str(started))
        oauth.cancel(started["state"])
        self.store.update(entry["id"], client_id="   ")
        # the whitespace-only value counts as a clear in both views:
        # no configured id in the auth dict, no cached copy in the secrets
        self.assertNotIn("clientId", self.store._find(entry["id"])["auth"])
        self.assertNotIn("   ", json.dumps(self.store._find(entry["id"])))
        self.assertIsNone(self.secrets.get(entry["id"] + "/oauth/client"))


    def test_clearing_client_metadata_url_keeps_the_document_client(self):
        # deliberate asymmetry: the id the document last supplied survives in
        # the secrets cache, where it keeps working through the stored fallback
        self.server.state["client_metadata"] = {"client_id": "md-kept-1"}
        entry = self.store.add("Doc Gone", self.base + "/mcp", "oauth", None, None,
                               scopes=["read"])
        self.store.update(entry["id"], client_metadata_url=self.base + "/client-metadata")
        started = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", started, str(started))
        oauth.cancel(started["state"])
        self.store.update(entry["id"], client_metadata_url="")
        self.assertNotIn("clientMetadataUrl", self.store._find(entry["id"])["auth"])
        self.assertEqual(self.secrets.get(entry["id"] + "/oauth/client"), "md-kept-1")
        restarted = oauth.start(entry["id"], self.base + "/mcp", ["read"])
        self.assertIn("authorization_url", restarted, str(restarted))
        params = urllib.parse.parse_qs(
            urllib.parse.urlsplit(restarted["authorization_url"]).query)
        self.assertEqual(params["client_id"], ["md-kept-1"])
        self.assertEqual(self.server.state["registrations"], 0)  # the cache, not DCR


class ExchangeTest(OAuthTestBase):
    def test_full_authorization_code_exchange(self):
        cid = self.add_oauth_entry()
        state, done = self.login(cid)
        self.assertTrue(done.get("ok"), str(done))
        self.assertEqual(done["connector_id"], cid)
        self.assertEqual(done["name"], "OAuth Conn")
        self.assertEqual(self.secrets.get(cid + "/oauth/access"), "at-1")
        self.assertEqual(self.secrets.get(cid + "/oauth/refresh"), "rt-1")
        self.assertEqual(self.secrets.get(cid + "/oauth/scope"), "read write")
        expires = float(self.secrets.get(cid + "/oauth/expires"))
        self.assertGreater(expires, time.time() + 3000)   # 3600 s minus the 60 s margin
        self.assertLessEqual(expires, time.time() + 3545)
        self.assertIsNone(self.secrets.get("oauth/pending/" + state))
        self.assertEqual(oauth.status(cid), "connected")
        # the completed login triggered the connector's tool refresh through the store
        self.assertEqual([e for e in self.store.entries if e["id"] == cid][0]["status"], "ok")
        self.assertEqual(len(self.store._tools.get(cid, {}).get("tools") or []), 1)
        token_reqs = [r for r in self.server.state["requests"] if r["path"] == "/token"]
        self.assertEqual(len(token_reqs), 1)
        self.assertEqual(token_reqs[0]["grant"], "authorization_code")
        self.assertFalse(token_reqs[0]["basic"])  # no client secret: no Basic header

    def test_bare_code_accepted(self):
        cid = self.add_oauth_entry()
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        record = json.loads(self.secrets.get("oauth/pending/" + started["state"]))
        self.server.state["verifier"] = record["verifier"]
        done = oauth.complete(CODE, started["state"])
        self.assertTrue(done.get("ok"), str(done))

    def test_fragment_style_reply_rejected(self):
        cid = self.add_oauth_entry()
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        state = started["state"]
        out = oauth.complete("a0lite://oauth/callback#code=" + CODE + "&state=" + state, state)
        self.assertFalse(out.get("ok"))
        self.assertIsNone(self.secrets.get(cid + "/oauth/access"))
        self.assertTrue(self.secrets.get("oauth/pending/" + state))  # a real retry can still land

    def test_bad_verifier_rejected_by_the_as(self):
        cid = self.add_oauth_entry()
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        state = started["state"]
        self.server.state["verifier"] = "wrong-verifier-entirely"
        out = oauth.complete("a0lite://oauth/callback?code=" + CODE + "&state=" + state, state)
        self.assertFalse(out.get("ok"))
        self.assertIsNone(self.secrets.get(cid + "/oauth/access"))

    def test_client_secret_exchanged_over_basic_auth(self):
        cid = self.add_oauth_entry()
        self.server.state["client_secret"] = "shh-not-a-real-secret"
        _state, done = self.login(cid)
        self.assertTrue(done.get("ok"), str(done))
        token_reqs = [r for r in self.server.state["requests"] if r["path"] == "/token"]
        self.assertTrue(token_reqs[0]["basic"])


class RefreshTest(OAuthTestBase):
    def test_headers_for_returns_bearer_and_refreshes_once_when_expired(self):
        cid = self.add_oauth_entry()
        _state, done = self.login(cid)
        self.assertTrue(done.get("ok"))
        self.assertEqual(oauth.headers_for(cid), {"Authorization": "Bearer at-1"})
        self.secrets.put(cid + "/oauth/expires", str(int(time.time()) - 10))
        self.assertEqual(oauth.status(cid), "expired")
        self.assertEqual(oauth.headers_for(cid), {"Authorization": "Bearer at-2"})
        self.assertEqual(self.secrets.get(cid + "/oauth/access"), "at-2")
        self.assertEqual(self.secrets.get(cid + "/oauth/refresh"), "rt-2")
        self.assertEqual(oauth.status(cid), "connected")

    def test_failed_refresh_drops_tokens_and_raises_short_error(self):
        cid = self.add_oauth_entry()
        _state, done = self.login(cid)
        self.assertTrue(done.get("ok"))
        self.server.state["fail_refresh"] = True
        self.secrets.put(cid + "/oauth/expires", str(int(time.time()) - 10))
        with self.assertRaises(mcp.McpError) as ctx:
            oauth.headers_for(cid)
        self.assertEqual(str(ctx.exception), "authorization expired")
        self.assertNotIn("at-", str(ctx.exception))  # no token in the error
        self.assertIsNone(self.secrets.get(cid + "/oauth/access"))
        self.assertIsNone(self.secrets.get(cid + "/oauth/refresh"))
        self.assertEqual(oauth.status(cid), "none")
        # no tokens at all: never an empty bearer header, always the error
        with self.assertRaises(mcp.McpError):
            oauth.headers_for(cid)

    def test_transport_failure_during_refresh_keeps_the_tokens(self):
        cid = self.add_oauth_entry()
        _state, done = self.login(cid)
        self.assertTrue(done.get("ok"))
        # the token endpoint answers nothing: a dead port, not a server refusal
        sock = socket.socket()
        sock.bind(("127.0.0.1", 0))
        dead = "http://127.0.0.1:%d/token" % sock.getsockname()[1]
        sock.close()
        self.secrets.put(cid + "/oauth/token_endpoint", dead)
        self.secrets.put(cid + "/oauth/expires", str(int(time.time()) - 10))
        with self.assertRaises(mcp.McpError) as ctx:
            oauth.headers_for(cid)
        self.assertIn("token refresh failed", str(ctx.exception))
        self.assertNotIn("at-", str(ctx.exception))  # no token in the error
        # the tokens survive: only the server's own refusal may wipe them
        self.assertEqual(self.secrets.get(cid + "/oauth/access"), "at-1")
        self.assertEqual(self.secrets.get(cid + "/oauth/refresh"), "rt-1")
        # the local expiry still reads as expired, and a later refresh recovers
        self.assertEqual(oauth.status(cid), "expired")
        self.secrets.put(cid + "/oauth/token_endpoint", self.base + "/token")
        self.assertEqual(oauth.headers_for(cid), {"Authorization": "Bearer at-2"})
        self.assertEqual(oauth.status(cid), "connected")

    def test_parallel_refreshes_spend_the_refresh_token_once(self):
        # the fake AS rotates refresh tokens and refuses stale ones, so a second
        # concurrent grant with the same token would fail and wipe the winner's
        # tokens if refreshes were not serialized per connector
        cid = self.add_oauth_entry()
        _state, done = self.login(cid)
        self.assertTrue(done.get("ok"))
        self.secrets.put(cid + "/oauth/expires", str(int(time.time()) - 10))
        before = len([r for r in self.server.state["requests"]
                      if r["path"] == "/token" and r["grant"] == "refresh_token"])
        results = []
        barrier = threading.Barrier(2)

        def worker():
            barrier.wait()
            try:
                results.append(oauth.headers_for(cid))
            except Exception as exc:  # no token values in the failure
                results.append(exc)

        threads = [threading.Thread(target=worker) for _ in range(2)]
        for t in threads:
            t.start()
        for t in threads:
            t.join(30)
        grants = [r for r in self.server.state["requests"]
                  if r["path"] == "/token" and r["grant"] == "refresh_token"]
        self.assertEqual(len(grants) - before, 1, "one grant, not one per caller")
        for said in results:
            self.assertIsInstance(said, dict, str(said))
            self.assertTrue(str(said.get("Authorization", "")).startswith("Bearer at-"))
        self.assertEqual(oauth.status(cid), "connected")


class StoreAuthTest(OAuthTestBase):
    def test_edit_without_a_kind_change_keeps_the_tokens(self):
        # the edit form always sends auth_kind prefilled: saving a rename must not
        # cost the stored authorization
        cid = self.add_oauth_entry()
        _state, done = self.login(cid)
        self.assertTrue(done.get("ok"))
        self.store.update(cid, name="Renamed", auth_kind="oauth")
        self.assertEqual(oauth.status(cid), "connected")
        self.assertEqual(self.secrets.get(cid + "/oauth/access"), "at-1")
        self.assertEqual(self.secrets.get(cid + "/oauth/refresh"), "rt-1")
        self.assertEqual([e for e in self.store.entries if e["id"] == cid][0]["name"],
                         "Renamed")

    def test_switching_kind_away_revokes_drops_tokens_and_pending(self):
        cid = self.add_oauth_entry()
        _state, done = self.login(cid)
        self.assertTrue(done.get("ok"))
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        self.assertIn("state", started)  # a login waits while the kind switches
        self.store.update(cid, auth_kind="none")
        self.assertEqual(oauth.status(cid), "none")
        self.assertIsNone(self.secrets.get(cid + "/oauth/access"))
        self.assertIsNone(self.secrets.get(cid + "/oauth/refresh"))
        self.assertIsNone(self.secrets.get("oauth/pending/" + started["state"]))
        self.assertIn("at-1", self.server.state["revoked"])  # the AS was told too


class StoreCallTest(OAuthTestBase):
    def test_401_triggers_one_refresh_and_one_retry(self):
        cid = self.add_oauth_entry()
        # tokens planted as if an earlier login had happened; the AS accepted them once
        self.secrets.put(cid + "/oauth/access", "at-stale")
        self.secrets.put(cid + "/oauth/refresh", "rt-stale")
        self.secrets.put(cid + "/oauth/expires", str(int(time.time()) + 3600))
        self.server.state["valid_access"] = "at-stale"
        self.server.state["refresh"] = "rt-stale"
        ref = self.store.refresh(cid)
        self.assertEqual(ref["status"], "ok")
        qname = [e["qualifiedName"] for e in self.store.exposed_tools()
                 if e["connector"] == "OAuth_Conn"][0]
        self.server.state["valid_access"] = None  # the server now refuses the stale token
        text, meta = self.store.call(qname, {})
        self.assertTrue(meta["ok"], str(meta))
        self.assertIn("echo: ok", text)
        token_reqs = [r for r in self.server.state["requests"] if r["path"] == "/token"]
        self.assertEqual(len(token_reqs), 1)
        self.assertEqual(token_reqs[0]["grant"], "refresh_token")
        rejected = [r for r in self.server.state["requests"]
                    if r["path"] == "/mcp" and r["kind"] == "401"]
        self.assertEqual(len(rejected), 1)  # exactly one 401, then the retry succeeded
        entry = [e for e in self.store.entries if e["id"] == cid][0]
        self.assertEqual(entry["failures"], 0)
        self.assertEqual(entry["status"], "ok")
        self.assertEqual(self.secrets.get(cid + "/oauth/access"), "at-1")

    def test_unrecoverable_401_marks_the_entry_expired(self):
        cid = self.add_oauth_entry()
        self.secrets.put(cid + "/oauth/access", "at-stale")
        self.secrets.put(cid + "/oauth/refresh", "rt-stale")
        self.secrets.put(cid + "/oauth/expires", str(int(time.time()) + 3600))
        self.server.state["valid_access"] = "at-stale"
        self.server.state["refresh"] = "rt-stale"
        self.assertEqual(self.store.refresh(cid)["status"], "ok")
        qname = [e["qualifiedName"] for e in self.store.exposed_tools()
                 if e["connector"] == "OAuth_Conn"][0]
        self.server.state["valid_access"] = None
        self.server.state["fail_refresh"] = True
        _text, meta = self.store.call(qname, {})
        self.assertFalse(meta["ok"])
        entry = [e for e in self.store.entries if e["id"] == cid][0]
        self.assertEqual(entry["status"], "expired")
        self.assertEqual(entry["error"], "authorization expired - reauthorize")


class RevokeAndDeleteTest(OAuthTestBase):
    def test_revoke_calls_the_endpoint_and_drops_tokens(self):
        cid = self.add_oauth_entry()
        _state, done = self.login(cid)
        self.assertTrue(done.get("ok"))
        oauth.revoke(cid)
        self.assertEqual(self.server.state["revoked"], ["at-1"])
        self.assertEqual(oauth.status(cid), "none")
        self.assertIsNone(self.secrets.get(cid + "/oauth/access"))
        self.assertEqual(self.secrets.get(cid + "/oauth/client"), "dyn-client-1")  # kept

    def test_delete_purges_tokens_pending_and_calls_revoke(self):
        cid = self.add_oauth_entry()
        started = oauth.start(cid, self.base + "/mcp", ["read"])
        self.server.state["verifier"] = json.loads(
            self.secrets.get("oauth/pending/" + started["state"]))["verifier"]
        done = oauth.complete("a0lite://oauth/callback?code=" + CODE
                              + "&state=" + started["state"], started["state"])
        self.assertTrue(done.get("ok"))
        # a second, unfinished login waits in pending
        other = oauth.start(cid, self.base + "/mcp", ["read"])
        self.assertTrue(self.secrets.get("oauth/pending/" + other["state"]))
        self.store.delete(cid)
        self.assertTrue(self.server.state["revoked"])
        self.assertEqual([k for k in self.secrets.keys() if k.startswith(cid + "/")], [])
        self.assertEqual([k for k in self.secrets.keys() if k.startswith("oauth/pending/")], [])


class CatalogTest(OAuthTestBase):
    """Catalog-driven installs; the catalog module is injected, it may not exist yet."""

    def setUp(self):
        super().setUp()
        server = fake_mcp_server.make_server()
        self.fake_base = "http://127.0.0.1:%d" % server.server_address[1]
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(self._stop_fake, server)
        self._saved_catalog = sys.modules.get("a0lite_android.catalog")
        catalog = types.ModuleType("a0lite_android.catalog")
        catalog.CONNECTORS = [
            {"id": "note-svc", "name": "Note Service", "publisher": "Example Corp",
             "description": "Takes notes", "endpoint": self.fake_base + "/",
             "auth": "none", "scopes": [], "categories": ["productivity"],
             "featured": False, "popular": True, "added": "2025-01-01",
             "docs": "", "version": "1.0.0"},
            {"id": "map-svc", "name": "Map Service", "publisher": "Example Corp",
             "description": "Finds places", "endpoint": self.base + "/mcp",
             "auth": "oauth", "scopes": ["read", "write"], "categories": ["maps"],
             "featured": True, "popular": False, "added": "2025-01-01",
             "docs": "https://example.com/docs", "version": "2.0.0"},
        ]
        sys.modules["a0lite_android.catalog"] = catalog

    def _stop_fake(self, server):
        server.shutdown()
        server.server_close()

    def tearDown(self):
        if self._saved_catalog is not None:
            sys.modules["a0lite_android.catalog"] = self._saved_catalog
        else:
            sys.modules.pop("a0lite_android.catalog", None)
        super().tearDown()

    def test_library_and_detail(self):
        lib = ac.connectors_library()
        self.assertTrue(lib["ok"])
        ids = [e["id"] for e in lib["library"]]
        self.assertIn("note-svc", ids)
        self.assertIn("map-svc", ids)
        detail = ac.connectors_library_detail("map-svc")
        self.assertTrue(detail["ok"])
        self.assertEqual(detail["entry"]["name"], "Map Service")
        self.assertEqual(detail["entry"]["auth"], "oauth")
        self.assertEqual(detail["entry"]["scopes"], ["read", "write"])
        self.assertFalse(ac.connectors_library_detail("ghost")["ok"])

    def test_install_none_connector(self):
        out = ac.connectors_install("note-svc")
        self.assertTrue(out["ok"], str(out))
        self.assertFalse(out["needs_oauth"])
        self.assertEqual(out["status"], "ok")  # refresh against the fake MCP server worked
        entry = self.store._find(out["id"])
        self.assertEqual(entry["auth"], {"kind": "none"})
        self.assertFalse(ac.connectors_install("ghost")["ok"])

    def test_install_oauth_connector_waits_for_the_login(self):
        out = ac.connectors_install("map-svc")
        self.assertTrue(out["ok"], str(out))
        self.assertTrue(out["needs_oauth"])
        entry = self.store._find(out["id"])
        self.assertEqual(entry["auth"]["kind"], "oauth")
        self.assertEqual(entry["auth"]["scopes"], ["read", "write"])
        self.assertIsNone(self.secrets.get(entry["id"] + "/oauth/access"))  # no flow started
        self.assertEqual(oauth.status(entry["id"]), "none")

    def test_oauth_glue_start_callback_status_and_view(self):
        out = ac.connectors_install("map-svc")
        cid = out["id"]
        self.assertEqual(ac.connectors_oauth_status(cid), {"status": "none", "kind": "oauth"})
        started = ac.connectors_oauth_start(cid)
        self.assertIn("authorization_url", started, str(started))
        self.assertEqual(ac.connectors_oauth_status(cid), {"status": "pending", "kind": "oauth"})
        state = started["state"]
        record = json.loads(self.secrets.get("oauth/pending/" + state))
        self.server.state["verifier"] = record["verifier"]
        done = ac.connectors_oauth_callback(
            "a0lite://oauth/callback?code=" + CODE + "&state=" + state)
        self.assertTrue(done["ok"], str(done))
        self.assertEqual(done["name"], "Map Service")
        self.assertEqual(done["tool_count"], 1)
        self.assertEqual(ac.connectors_oauth_status(cid),
                         {"status": "connected", "kind": "oauth"})
        view = ac.connectors_view()
        row = [r for r in view["connectors"] if r["id"] == cid][0]
        self.assertEqual(row["scopes"], ["read", "write"])
        self.assertEqual(row["oauth_status"], "connected")
        self.assertEqual(row["auth"], "oauth")

    def test_oauth_start_unknown_connector(self):
        self.assertIn("error", ac.connectors_oauth_start("ghost"))


class BackwardCompatTest(OAuthTestBase):
    """none/bearer/header entries behave exactly as before the OAuth work."""

    def test_bearer_header_none_entries_unaffected(self):
        server = fake_mcp_server.make_server()
        base = "http://127.0.0.1:%d" % server.server_address[1]
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(self._stop_fake, server)

        bearer = self.store.add("Bearer Conn", base + "/", "bearer", "tk_bearer_secret", None)
        self.assertEqual(bearer["auth"], {"kind": "bearer"})
        self.assertEqual(self.store.refresh(bearer["id"])["status"], "ok")
        exposed = self.store.exposed_tools()
        qname = [e["qualifiedName"] for e in exposed if e["connector"] == "Bearer_Conn"][0]
        text, meta = self.store.call(qname, {"msg": "hi"})
        self.assertTrue(meta["ok"], str(meta))
        self.assertEqual(self.secrets.get(bearer["id"] + "/bearer"), "tk_bearer_secret")
        row = [r for r in ac.connectors_view()["connectors"] if r["id"] == bearer["id"]][0]
        self.assertEqual(row["auth"], "bearer")
        self.assertEqual(row["scopes"], [])
        self.assertNotIn("oauth_status", row)  # only oauth rows carry it

        header = self.store.add("Header Conn", base + "/", "header", "hk_secret", "X-Api-Key")
        self.assertEqual(self.store.refresh(header["id"])["status"], "ok")
        self.assertEqual(self.secrets.get(header["id"] + "/header"), "hk_secret")

        plain = self.store.add("None Conn", base + "/", "none", None, None)
        self.assertEqual(self.store.refresh(plain["id"])["status"], "ok")

        # a 401 on a bearer connector stays a plain error: no OAuth retry machinery
        bad = self.store.add("Auth Fail", base + "/unauthorized", "bearer", "tk_b", None)
        ref = self.store.refresh(bad["id"])
        self.assertEqual(ref["status"], "error")
        self.assertIn("401", ref["error"])

        # update rejects oauth-unrelated nonsense as before, accepts the new kind
        self.assertRaises(ValueError, self.store.update, bearer["id"], bogus=1)
        self.store.update(bearer["id"], auth_kind="oauth", scopes=["read"])
        self.assertEqual(self.store._find(bearer["id"])["auth"]["kind"], "oauth")

        # delete purges the secrets of every kind, as before
        self.store.delete(header["id"])
        self.assertNotIn(header["id"] + "/header", self.secrets.keys())

    def _stop_fake(self, server):
        server.shutdown()
        server.server_close()


if __name__ == "__main__":
    result = unittest.main(exit=False, verbosity=2).result
    print("test_oauth %s (run=%d failures=%d errors=%d)"
          % ("PASS" if result.wasSuccessful() else "FAIL",
             result.testsRun, len(result.failures), len(result.errors)))
    sys.exit(0 if result.wasSuccessful() else 1)
