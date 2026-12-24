"""OAuth 2.0 for MCP connectors: discovery, PKCE login, token storage and refresh.

Standard library only, imports cleanly off-device. Discovery follows the MCP
authorization spec: a 401 with WWW-Authenticate names the protected-resource
metadata (RFC 9728), which names the authorization server, whose metadata is
found per RFC 8414. Tokens live only in the secrets backend the app provides
(never in config, logs or error strings), the redirect URI is the app's own
scheme, and every request goes through mcp.py's opener, so TLS verification
stays on, plain http stays local-only and redirects never cross hosts.
"""

import base64
import hashlib
import hmac
import json
import os
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

try:
    from a0lite_android import mcp
except ImportError:  # host layout: both source roots are on sys.path
    import mcp

REDIRECT_URI = "a0lite://oauth/callback"
PENDING_PREFIX = "oauth/pending/"
PENDING_TTL = 600          # seconds an uncompleted login stays valid
EXPIRY_MARGIN = 60         # seconds dropped from expires_in so calls never race the clock
CLIENT_NAME = "A0 Lite"
DISCOVERY_TIMEOUT = 10.0

# GitHub's public device authorization endpoints. The client ID is public config;
# device codes and tokens are never included in UI or model payloads.
GITHUB_DEVICE_CODE_URL = "https://github.com/login/device/code"
GITHUB_TOKEN_URL = "https://github.com/login/oauth/access_token"
GITHUB_VERIFICATION_URL = "https://github.com/login/device"
GITHUB_REVOCATION_URL = "https://github.com/login/oauth/revoke"
GITHUB_API_URL = "https://api.github.com"
GITHUB_DEVICE_DEFAULT_INTERVAL = 5


class AuthExpired(mcp.McpError):
    """The stored tokens are missing or unusable: the user must reauthorize."""


class TokenRejected(mcp.McpError):
    """The token endpoint refused the grant (4xx): the stored tokens are dead."""


_secrets = None   # the app's secrets backend, injected by the ConnectorStore
_store = None     # the ConnectorStore, for the refresh a completed login triggers
_metadata = {}    # issuer -> authorization-server metadata, cached for the process
_lock = threading.RLock()
_token_locks = {}             # connector id -> lock serializing its token writes
_token_locks_guard = threading.Lock()


def _cid_lock(cid):
    """The reentrant lock for one connector's token records.

    Two parallel tool calls that both meet an expired access token must not both
    spend the same refresh token: on a server that rotates refresh tokens the
    loser's grant is refused and its cleanup would wipe the winner's new tokens."""
    key = str(cid)
    with _token_locks_guard:
        lock = _token_locks.get(key)
        if lock is None:
            lock = threading.RLock()
            _token_locks[key] = lock
        return lock


def configure(secrets, store=None):
    """Give the module the app's secrets backend and the connector store."""
    global _secrets, _store
    if secrets is not None:
        _secrets = secrets
    if store is not None:
        _store = store


# -- small helpers ---------------------------------------------------------------

def _get(key):
    """One secret as a string, or None; bytes decode, absence stays absence."""
    if _secrets is None:
        return None
    try:
        value = _secrets.get(key)
    except Exception:
        return None
    if isinstance(value, bytes):
        value = value.decode("utf-8", "replace")
    return value if isinstance(value, str) and value else None


def _put(key, value):
    if _secrets is not None:
        try:
            _secrets.put(key, value)
        except Exception:
            pass


def _delete(key):
    if _secrets is not None:
        try:
            _secrets.delete(key)
        except Exception:
            pass


def _short(text):
    return str(text or "").strip()[:200]


# -- HTTP ------------------------------------------------------------------------

def _http_raw(url, timeout, data=None, headers=None, method=None):
    """One HTTP round trip through mcp.py's opener: TLS verification stays on,
    plain http stays local-only and redirects never cross hosts. Returns
    (status, headers, body bytes); error statuses come back, not raised."""
    mcp.check_url(url)  # ValueError for public plain http, before anything is sent
    req = urllib.request.Request(url, data=data, headers=dict(headers or {}),
                                 method=method)
    try:
        resp = mcp._OPENER.open(req, timeout=timeout)
    except urllib.error.HTTPError as e:
        status, resp_headers = e.code, e.headers
        try:
            body = e.read(mcp.MAX_BODY + 1) or b""
        except Exception:
            body = b""
        try:
            e.close()
        except Exception:
            pass
        return status, resp_headers, body
    except mcp.McpError:
        raise
    except Exception as exc:
        # DNS failure, refused connection, timeout: a short transport error
        if hasattr(mcp, "_short_error"):
            raise mcp.McpError(mcp._short_error(exc, timeout)) from None
        raise mcp.McpError("connection failed: " + str(exc)[:200]) from None
    status = getattr(resp, "status", 200)
    resp_headers = resp.headers
    try:
        body = resp.read(mcp.MAX_BODY + 1) or b""
    except Exception:
        body = b""
    try:
        resp.close()
    except Exception:
        pass
    if len(body) > mcp.MAX_BODY:
        raise mcp.McpError("response too large")
    return status, resp_headers, body


def _json_doc(raw):
    try:
        return json.loads(raw.decode("utf-8", "replace"))
    except Exception:
        raise mcp.McpError("invalid JSON response") from None


def _http_json(url, timeout, data=None, headers=None, method=None):
    status, _headers, raw = _http_raw(url, timeout, data=data, headers=headers,
                                      method=method)
    if status >= 400:
        raise mcp.McpError("HTTP %d" % status)
    doc = _json_doc(raw)
    if not isinstance(doc, dict):
        raise mcp.McpError("invalid JSON response")
    return doc


def _well_known(url, name):
    """RFC 8414 path insertion: the well-known path goes between origin and path."""
    parts = urllib.parse.urlsplit(url)
    origin = "%s://%s" % (parts.scheme, parts.netloc)
    return "%s/.well-known/%s%s" % (origin, name, (parts.path or "").rstrip("/"))


# -- discovery -------------------------------------------------------------------

def discover(url, timeout=DISCOVERY_TIMEOUT):
    """Authorization-server metadata for the MCP server at url, cached per issuer."""
    _issuer, meta = _discover(url, timeout)
    return dict(meta)


def _discover(url, timeout):
    """(issuer, metadata) for one MCP server URL; the cache is checked before the
    network, so a repeated discovery costs nothing."""
    parts = urllib.parse.urlsplit(url)
    origin = "%s://%s" % (parts.scheme, parts.netloc)
    with _lock:
        cached = _metadata.get(origin)
    if cached is not None:
        return origin, cached
    issuer = _issuer_for(url, timeout)
    with _lock:
        meta = _metadata.get(issuer)
    if meta is not None:
        return issuer, meta
    meta = _as_metadata(issuer, timeout)
    with _lock:
        _metadata[issuer] = meta
        _metadata.setdefault(origin, meta)  # the next lookup for this server is free
    return issuer, meta


def _issuer_for(url, timeout):
    """The authorization-server issuer: the 401 challenge names the protected-resource
    metadata, which names the server; the MCP server's origin when neither is there."""
    resource_metadata = None
    try:
        status, headers, _body = _http_raw(url, timeout,
                                           headers={"Accept": "application/json"})
        if status == 401 and headers is not None and headers.get("WWW-Authenticate"):
            resource_metadata = mcp._challenge_param(headers.get("WWW-Authenticate"),
                                                     "resource_metadata")
    except Exception:
        pass
    if not resource_metadata:
        resource_metadata = _well_known(url, "oauth-protected-resource")
    try:
        doc = _http_json(resource_metadata, timeout)
        servers = doc.get("authorization_servers")
        if isinstance(servers, list) and servers:
            return str(servers[0])
    except Exception:
        pass
    parts = urllib.parse.urlsplit(url)
    return "%s://%s" % (parts.scheme, parts.netloc)


def _as_metadata(issuer, timeout):
    """Authorization-server metadata: RFC 8414 path insertion first, root fallback."""
    parts = urllib.parse.urlsplit(issuer)
    origin = "%s://%s" % (parts.scheme, parts.netloc)
    candidates = []
    for url in (_well_known(issuer, "oauth-authorization-server"),
                origin + "/.well-known/oauth-authorization-server"):
        if url not in candidates:
            candidates.append(url)
    for url in candidates:
        try:
            doc = _http_json(url, timeout)
        except Exception:
            continue
        if doc.get("authorization_endpoint") or doc.get("token_endpoint"):
            return doc
    raise mcp.McpError("oauth discovery failed")


def _cached_metadata(cid, url):
    """Metadata seen earlier for this connector's issuer or origin, without the network."""
    issuer = _get(str(cid) + "/oauth/issuer")
    with _lock:
        if issuer and _metadata.get(issuer):
            return _metadata[issuer]
        parts = urllib.parse.urlsplit(url)
        origin = "%s://%s" % (parts.scheme, parts.netloc)
        return _metadata.get(origin)


# -- PKCE and client registration --------------------------------------------------

def pkce_challenge(verifier):
    """RFC 7636 S256: BASE64URL(SHA256(ASCII(verifier))), padding stripped."""
    digest = hashlib.sha256(str(verifier).encode("ascii")).digest()
    return base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")


def _verifier():
    """A code verifier in the RFC 7636 range (43-128): 86 base64url characters here."""
    return base64.urlsafe_b64encode(os.urandom(64)).rstrip(b"=").decode("ascii")


def _client_secret(cid):
    return _get(str(cid) + "/oauth/client_secret")


def _no_client_registration_error(dcr_failed=False, metadata_problem=None):
    """Actionable and machine-parseable; carries reasons, never secret values.

    metadata_problem reads "unreachable (<reason>)" for transport failures and
    "invalid (<reason>)" for a document that fetched but is not usable."""
    if metadata_problem:
        head = "client metadata document %s" % metadata_problem
    elif dcr_failed:
        head = "dynamic client registration failed"
    else:
        head = "server does not support dynamic client registration"
    return {"code": "no_client_registration",
            "error": "%s - configure an OAuth client ID (and secret) in the connector "
                     "settings, or use a personal access token if the server supports "
                     "bearer auth" % head}


def _connector_auth(cid):
    """The connector config's auth dict, read-only; empty when it cannot be read."""
    if _store is None:
        return {}
    try:
        entry = _store._find(str(cid))
    except Exception:
        return {}
    auth = (entry or {}).get("auth")
    return auth if isinstance(auth, dict) else {}


def _redirect_uri_for(auth):
    """The connector's redirect URI: an a0lite:// override or the app's deep link.

    Anything that would not land on the app's scheme falls back to the default,
    so a mistyped override can never send the code to a foreign handler."""
    override = str((auth or {}).get("redirectUri") or "").strip()
    if override.startswith("a0lite://"):
        return override
    return REDIRECT_URI


def _ensure_client(cid, meta, client_id, redirect_uri=REDIRECT_URI, auth=None):
    """A client id for this connector, in the MCP authorization spec's order:
    the one given, a Client ID Metadata Document when auth["clientMetadataUrl"]
    is configured (a fetched document outranks and overwrites any remembered
    id, so a re-pointed document wins even if a cache delete was lost), a
    remembered one, then dynamic registration (RFC 7591).
    Returns (id, secret, error dict or None); the secret may be user-configured."""
    auth = auth if isinstance(auth, dict) else {}
    cid = str(cid)
    if client_id:  # (a) explicit: the caller's word is final
        _put(cid + "/oauth/client", str(client_id))
        return str(client_id), _client_secret(cid), None
    metadata_url = str(auth.get("clientMetadataUrl") or "").strip()
    metadata_problem = None  # why (b) failed, surfaced when nothing else works either
    if metadata_url:  # (b) Client ID Metadata Document: a static client the provider hosts
        try:
            doc = _http_json(metadata_url, DISCOVERY_TIMEOUT)
            doc_id = doc.get("client_id")
            if isinstance(doc_id, str) and doc_id.strip():
                doc_id = doc_id.strip()
                # the document is the source of truth while it is configured:
                # it outranks and refreshes the cached copy on every start
                _put(cid + "/oauth/client", doc_id)
                return doc_id, _client_secret(cid), None
            metadata_problem = "invalid (no client_id in the document)"
        except Exception as exc:
            metadata_problem = "unreachable (%s)" % _short(str(exc) or exc.__class__.__name__)
    stored = _get(cid + "/oauth/client")
    if stored:  # (c) remembered from an earlier start: the fallback when the
        return stored, _client_secret(cid), None  # document is absent or failing
    endpoint = (meta or {}).get("registration_endpoint")
    if not endpoint:  # (d) nothing left: say exactly what is missing and what to do
        if metadata_url:
            return None, None, _no_client_registration_error(
                metadata_problem=metadata_problem or "invalid (no client_id in the document)")
        return None, None, _no_client_registration_error()
    body = json.dumps({
        "client_name": CLIENT_NAME,
        "redirect_uris": [redirect_uri],
        "grant_types": ["authorization_code", "refresh_token"],
        "response_types": ["code"],
        "token_endpoint_auth_method": "none",
    }).encode("utf-8")
    try:
        doc = _http_json(str(endpoint), DISCOVERY_TIMEOUT, data=body,
                         headers={"Content-Type": "application/json",
                                  "Accept": "application/json"}, method="POST")
    except Exception:
        return None, None, _no_client_registration_error(dcr_failed=True)
    new_id = doc.get("client_id")
    if not new_id:
        return None, None, _no_client_registration_error(dcr_failed=True)
    _put(cid + "/oauth/client", str(new_id))
    secret = _client_secret(cid)  # a user-configured secret is never clobbered
    if not secret and doc.get("client_secret"):
        _put(cid + "/oauth/client_secret", str(doc["client_secret"]))
        secret = str(doc["client_secret"])
    return str(new_id), secret, None


# -- the login flow ----------------------------------------------------------------

def start(cid, url, scopes=None, client_id=None):
    """Begin the PKCE login for one connector: the URL to open and the state to keep.

    The connector config's auth entry supplies the static client (auth["clientId"]),
    a Client ID Metadata Document (auth["clientMetadataUrl"]) and an optional
    redirect URI override (auth["redirectUri"]). The pending flow lives in the
    secrets backend under oauth/pending/<state>; nothing about it reaches the
    config file or any log."""
    cid = str(cid)
    scopes = [str(s).strip() for s in (scopes or []) if str(s).strip()]
    auth = _connector_auth(cid)
    if not client_id:
        client_id = auth.get("clientId")  # the entry's configured static client
    redirect_uri = _redirect_uri_for(auth)
    issuer = None
    try:
        issuer, meta = _discover(url, DISCOVERY_TIMEOUT)
    except Exception as exc:
        meta = _cached_metadata(cid, url)
        if not isinstance(meta, dict):
            return {"error": _short(str(exc) or exc.__class__.__name__)}
    if issuer:
        _put(cid + "/oauth/issuer", issuer)
    auth_ep = str((meta or {}).get("authorization_endpoint") or "")
    token_ep = str((meta or {}).get("token_endpoint") or "")
    if not auth_ep:
        return {"error": "oauth discovery failed"}
    try:  # the browser opens this URL: the same rules as every request we make
        mcp.check_url(auth_ep)
    except ValueError as exc:
        return {"error": "authorization endpoint rejected: " + str(exc)}
    resolved_id, _secret, error = _ensure_client(cid, meta, client_id,
                                                 redirect_uri=redirect_uri, auth=auth)
    if not resolved_id:
        return error or _no_client_registration_error()
    verifier = _verifier()
    state = os.urandom(32).hex()
    record = {
        "connector_id": cid,
        "state": state,
        "verifier": verifier,
        "redirect_uri": redirect_uri,
        "client_id": resolved_id,
        "authorization_endpoint": auth_ep,
        "token_endpoint": token_ep,
        "scopes": scopes,
        "created": int(time.time()),
    }
    _put(PENDING_PREFIX + state, json.dumps(record))
    if not _get(PENDING_PREFIX + state):
        # the secrets backend silently refused the write (a missing app context or a
        # failed save): opening the browser would only come back as "unknown state"
        return {"error": "could not store the login state on this device",
                "code": "state_not_saved"}
    params = {
        "response_type": "code",
        "client_id": resolved_id,
        "redirect_uri": redirect_uri,
        "state": state,
        "code_challenge": pkce_challenge(verifier),
        "code_challenge_method": "S256",
    }
    if scopes:
        params["scope"] = " ".join(scopes)
    joiner = "&" if "?" in auth_ep else "?"
    return {"authorization_url": auth_ep + joiner + urllib.parse.urlencode(params),
            "state": state}


def _parse_redirect(uri_or_code):
    """(code, state) from a redirect URI, or (code, None) for a bare code.

    A fragment-style reply is refused: the code never reached us over a redirect."""
    text = str(uri_or_code or "").strip()
    if not text or "#" in text:
        return None, None
    if "?" in text or "://" in text:
        parts = urllib.parse.urlsplit(text)
        query = urllib.parse.parse_qs(parts.query, keep_blank_values=True)
        code = (query.get("code") or [None])[0]
        uri_state = (query.get("state") or [None])[0]
        return (code or None), (str(uri_state) if uri_state else None)
    return text, None


def complete(uri_or_code, state):
    """Finish a login: validate the state, exchange the code, store the tokens.

    Failure returns carry a stable "code" for machine matching (MainActivity
    suppresses forged callbacks on "unknown_state") plus the display string in
    "error". The codes, in the order they can fire:
      missing_state    the state argument is empty
      unknown_state    no pending flow matches the state (forged or already used)
      expired          the pending flow timed out (PENDING_TTL)
      missing_code     the redirect carried no authorization code
      state_mismatch   the redirect's state parameter differs from the argument
      no_token_endpoint  the pending record lost its token endpoint
      exchange_failed  the token request failed or returned no access token
    """
    state = str(state or "")
    if not state:
        return {"ok": False, "error": "missing state", "code": "missing_state"}
    key = PENDING_PREFIX + state
    record = None
    raw = _get(key)
    if raw:
        try:
            loaded = json.loads(raw)
            record = loaded if isinstance(loaded, dict) else None
        except Exception:
            record = None
    if record is None or not hmac.compare_digest(str(record.get("state") or ""), state):
        return {"ok": False, "error": "unknown state", "code": "unknown_state"}
    try:
        created = int(record.get("created") or 0)
    except (TypeError, ValueError):
        created = 0
    if created + PENDING_TTL < time.time():
        _delete(key)
        return {"ok": False, "error": "stale state", "code": "expired"}
    code, uri_state = _parse_redirect(uri_or_code)
    if not code:
        return {"ok": False, "error": "no authorization code", "code": "missing_code"}
    if uri_state is not None and not hmac.compare_digest(uri_state, state):
        return {"ok": False, "error": "state mismatch", "code": "state_mismatch"}
    token_ep = str(record.get("token_endpoint") or "")
    if not token_ep:
        return {"ok": False, "error": "no token endpoint", "code": "no_token_endpoint"}
    cid = str(record.get("connector_id") or "")
    form = {
        "grant_type": "authorization_code",
        "code": code,
        "redirect_uri": str(record.get("redirect_uri") or REDIRECT_URI),
        "client_id": str(record.get("client_id") or ""),
        "code_verifier": str(record.get("verifier") or ""),
    }
    headers = {"Content-Type": "application/x-www-form-urlencoded",
               "Accept": "application/json"}
    secret = _client_secret(cid)  # Basic auth only when registration returned a secret
    if secret:
        basic = base64.b64encode(("%s:%s" % (form["client_id"], secret)).encode("utf-8"))
        headers["Authorization"] = "Basic " + basic.decode("ascii")
    try:
        doc = _post_token(token_ep, form, headers)
    except Exception as exc:
        return {"ok": False, "error": _short(str(exc) or exc.__class__.__name__),
                "code": "exchange_failed"}
    if not doc.get("access_token"):
        err = doc.get("error")
        return {"ok": False, "error": "token exchange failed"
                + (": %s" % err if err else ""), "code": "exchange_failed"}
    _store_tokens(cid, doc)
    _put(cid + "/oauth/token_endpoint", token_ep)
    _delete(key)
    name = ""
    if _store is not None:
        try:
            entry = _store.refresh(cid)
            name = str((entry or {}).get("name") or "")
        except Exception:
            pass
    return {"ok": True, "connector_id": cid, "name": name}


def cancel(state):
    """Forget one pending login."""
    _delete(PENDING_PREFIX + str(state or ""))


def drop_pending(cid):
    """Forget every pending login of one connector; the connector is going away."""
    cid = str(cid)
    if _secrets is None:
        return
    try:
        keys = list(_secrets.keys())
    except Exception:
        return
    for key in keys:
        key = str(key)
        if not key.startswith(PENDING_PREFIX):
            continue
        raw = _get(key)
        try:
            doc = json.loads(raw) if raw else {}
        except Exception:
            doc = {}
        if isinstance(doc, dict) and str(doc.get("connector_id") or "") == cid:
            _delete(key)


# -- GitHub device authorization (RFC 8628) ---------------------------------------

def _device_post(url, form):
    """One form POST with a JSON object result; response bodies never enter errors."""
    status, _headers, raw = _http_raw(
        url, DISCOVERY_TIMEOUT, data=urllib.parse.urlencode(form).encode("utf-8"),
        headers={"Content-Type": "application/x-www-form-urlencoded",
                 "Accept": "application/json"}, method="POST")
    try:
        doc = json.loads(raw.decode("utf-8", "replace"))
    except Exception:
        doc = {}
    return status, doc if isinstance(doc, dict) else {}


def _device_record(state):
    """Load one device flow, returning its storage key and non-secret metadata."""
    key = PENDING_PREFIX + str(state or "")
    raw = _get(key)
    if not raw:
        return None, None
    try:
        record = json.loads(raw)
    except Exception:
        _delete(key)
        return None, None
    if not isinstance(record, dict) or record.get("flow") != "device":
        return None, None
    return key, record


def _device_save(key, record):
    _put(key, json.dumps(record))


def device_start(cid, client_id, scopes=None):
    """Start GitHub's device grant without a client secret or redirect URI.

    The returned payload deliberately excludes ``device_code``. It is kept only in
    the encrypted pending record under a random flow handle.
    """
    cid = str(cid or "")
    client_id = str(client_id or "").strip()
    if not cid or not client_id:
        return {"error": "GitHub device sign-in needs a client ID"}
    scopes = [str(s).strip() for s in (scopes or []) if str(s).strip()]
    try:
        drop_pending(cid)
        status, doc = _device_post(GITHUB_DEVICE_CODE_URL, {
            "client_id": client_id,
            "scope": " ".join(scopes),
        })
    except Exception as exc:
        return {"error": _short(str(exc) or exc.__class__.__name__)}
    if status != 200 or not doc.get("device_code") or not doc.get("user_code"):
        return {"error": "GitHub could not start device sign-in",
                "code": "device_start_failed"}
    try:
        expires_in = max(60, int(doc.get("expires_in") or 900))
        interval = max(1, int(doc.get("interval") or GITHUB_DEVICE_DEFAULT_INTERVAL))
    except (TypeError, ValueError):
        expires_in, interval = 900, GITHUB_DEVICE_DEFAULT_INTERVAL
    now = int(time.time())
    state = os.urandom(32).hex()
    key = PENDING_PREFIX + state
    record = {
        "flow": "device",
        "connector_id": cid,
        "state": state,
        "device_code": str(doc["device_code"]),
        "client_id": client_id,
        "token_endpoint": GITHUB_TOKEN_URL,
        "revocation_endpoint": GITHUB_REVOCATION_URL,
        "verification_uri": GITHUB_VERIFICATION_URL,
        "user_code": str(doc["user_code"]),
        "scopes": scopes,
        "created": now,
        "expires": now + expires_in,
        "interval": interval,
    }
    # These non-secret endpoint records also let the ordinary refresh path work
    # after a process restart, without discovering the MCP server again.
    _put(cid + "/oauth/client", client_id)
    _put(cid + "/oauth/token_endpoint", GITHUB_TOKEN_URL)
    _put(cid + "/oauth/revocation_endpoint", GITHUB_REVOCATION_URL)
    _device_save(key, record)
    if not _get(key):
        return {"error": "could not store the device login on this device",
                "code": "state_not_saved"}
    return {
        "device_flow": True,
        "state": state,
        "user_code": record["user_code"],
        "verification_uri": GITHUB_VERIFICATION_URL,
        "expires_in": expires_in,
        "interval": interval,
    }


def _github_username(cid):
    """Fetch only the account login; the bearer value is never returned or logged."""
    access = _get(str(cid) + "/oauth/access")
    if not access:
        return ""
    try:
        status, _headers, raw = _http_raw(
            GITHUB_API_URL + "/user", DISCOVERY_TIMEOUT,
            headers={"Authorization": "Bearer " + access,
                     "Accept": "application/vnd.github+json",
                     "User-Agent": "A0-Lite-Android"})
        if status != 200:
            return ""
        doc = json.loads(raw.decode("utf-8", "replace"))
        login = str((doc if isinstance(doc, dict) else {}).get("login") or "").strip()
        if not login or any(ord(ch) < 32 or ord(ch) == 127 for ch in login):
            return ""
        return login[:100]
    except Exception:
        return ""


def device_poll(state):
    """Advance one device grant and map pending, slow_down, denial and expiry.

    No access token, refresh token, device code, or response description is returned
    to the caller. A successful result contains only connector/account metadata.
    """
    key, record = _device_record(state)
    if key is None or record is None:
        return {"ok": False, "status": "error", "code": "unknown_state",
                "error": "This GitHub sign-in is no longer active"}
    try:
        expired = float(record.get("expires") or 0) <= time.time()
    except (TypeError, ValueError):
        expired = True
    if expired:
        _delete(key)
        return {"ok": False, "status": "expired", "code": "expired_token",
                "error": "The GitHub sign-in code expired"}
    cid = str(record.get("connector_id") or "")
    form = {
        "grant_type": "urn:ietf:params:oauth:grant-type:device_code",
        "device_code": str(record.get("device_code") or ""),
        "client_id": str(record.get("client_id") or ""),
    }
    try:
        status, doc = _device_post(str(record.get("token_endpoint") or GITHUB_TOKEN_URL), form)
    except Exception as exc:
        # Keep the pending record: a temporary network failure can be retried.
        return {"ok": False, "status": "error",
                "error": _short(str(exc) or exc.__class__.__name__)}
    error = str(doc.get("error") or "")
    if status == 200 and doc.get("access_token"):
        _store_tokens(cid, doc)
        _put(cid + "/oauth/token_endpoint",
             str(record.get("token_endpoint") or GITHUB_TOKEN_URL))
        _put(cid + "/oauth/revocation_endpoint",
             str(record.get("revocation_endpoint") or GITHUB_REVOCATION_URL))
        _delete(key)
        login = _github_username(cid)
        if login:
            _put(cid + "/oauth/username", login)
        return {"ok": True, "status": "connected", "connector_id": cid,
                "username": login}
    if error == "authorization_pending":
        return {"status": "pending", "interval": int(record.get("interval") or 5)}
    if error == "slow_down":
        interval = int(record.get("interval") or GITHUB_DEVICE_DEFAULT_INTERVAL) + 5
        record["interval"] = interval
        _device_save(key, record)
        return {"status": "slow_down", "interval": interval}
    if error in ("access_denied", "expired_token"):
        _delete(key)
        denied = error == "access_denied"
        return {"ok": False, "status": "denied" if denied else "expired",
                "code": error,
                "error": "GitHub authorization was denied" if denied
                else "The GitHub sign-in code expired"}
    # Do not echo error_description or any other response field: providers can
    # include request details there, and tokens must never reach logs or the model.
    safe_codes = {"incorrect_client_id", "incorrect_device_code", "invalid_grant"}
    return {"ok": False, "status": "error",
            "code": error if error in safe_codes else "device_poll_failed",
            "error": "GitHub authorization could not be completed"}


def device_cancel(state):
    """Forget a dismissed device flow; cancellation is idempotent."""
    key, _record = _device_record(state)
    if key is not None:
        _delete(key)
    return {"ok": True}


def username(cid):
    """The display login for a connected GitHub account, never a token."""
    return _get(str(cid) + "/oauth/username") or ""


def disconnect(cid):
    """Revoke GitHub tokens when possible and remove all local authorization state."""
    cid = str(cid)
    try:
        revoke(cid)
    finally:
        drop_pending(cid)
        _drop_tokens(cid)
        _delete(cid + "/oauth/username")


# -- tokens ------------------------------------------------------------------------

def _post_token(url, form, headers):
    """One token-endpoint round trip; error strings carry status and error code only."""
    body = urllib.parse.urlencode(form).encode("utf-8")
    status, _headers, raw = _http_raw(url, DISCOVERY_TIMEOUT, data=body,
                                      headers=headers, method="POST")
    if status != 200:
        try:
            doc = json.loads(raw.decode("utf-8", "replace"))
        except Exception:
            doc = {}
        err = doc.get("error") if isinstance(doc, dict) else None
        if 400 <= status < 500:  # the server judged and refused the grant itself
            raise TokenRejected("token request failed (HTTP %d%s)"
                                % (status, ": %s" % err if err else ""))
        raise mcp.McpError("token request failed (HTTP %d%s)"
                           % (status, ": %s" % err if err else ""))
    doc = _json_doc(raw)
    if not isinstance(doc, dict):
        raise mcp.McpError("invalid token response")
    return doc


def _store_tokens(cid, doc):
    """Access, refresh, expiry (expires_in minus the safety margin) and scope."""
    if not doc.get("access_token"):
        return
    with _cid_lock(cid):
        _put(cid + "/oauth/access", str(doc["access_token"]))
        if doc.get("refresh_token"):
            _put(cid + "/oauth/refresh", str(doc["refresh_token"]))
        try:
            expires_in = int(doc.get("expires_in") or 0)
        except (TypeError, ValueError):
            expires_in = 0
        if expires_in > 0:
            _put(cid + "/oauth/expires", str(int(time.time()) + expires_in - EXPIRY_MARGIN))
        else:
            # a grant without expires_in must not inherit the previous token's
            # already-past expiry: every later call would burn a refresh grant
            _delete(cid + "/oauth/expires")
        if doc.get("scope"):
            _put(cid + "/oauth/scope", str(doc["scope"]))


def _drop_tokens(cid):
    with _cid_lock(cid):
        for suffix in ("access", "refresh", "expires", "scope"):
            _delete(str(cid) + "/oauth/" + suffix)


def _expired(cid):
    raw = _get(str(cid) + "/oauth/expires")
    if raw is None:
        return False  # no expiry recorded: the token stands until the server refuses it
    try:
        return float(raw) <= time.time()
    except (TypeError, ValueError):
        return False


def headers_for(cid):
    """The Authorization header for one connector; an expired token is refreshed once.

    Raises AuthExpired ("authorization expired") instead of ever returning an empty
    bearer header when no usable token exists."""
    cid = str(cid)
    access = _get(cid + "/oauth/access")
    if access and not _expired(cid):
        return {"Authorization": "Bearer " + access}
    if _get(cid + "/oauth/refresh"):
        # force_refresh drops the tokens itself when the server rejected them;
        # a transport failure raises McpError and leaves them in place
        return {"Authorization": "Bearer " + force_refresh(cid)}
    _drop_tokens(cid)
    raise AuthExpired("authorization expired")


def force_refresh(cid, stale=False):
    """One refresh-token grant; returns the new access token.

    stale=True says the server just refused the presented access token: the grant
    runs even when the local expiry still looks fresh (a revocation the phone
    cannot see yet). The default path skips the grant when a parallel call has
    already refreshed while we waited for the lock."""
    cid = str(cid)
    with _cid_lock(cid):  # one grant at a time per connector; see _cid_lock
        if not stale:
            access = _get(cid + "/oauth/access")
            if access and not _expired(cid):
                return access  # a parallel call refreshed while we waited
        refresh = _get(cid + "/oauth/refresh")
        if not refresh:
            raise AuthExpired("authorization expired")
        token_ep = _get(cid + "/oauth/token_endpoint")
        if not token_ep:
            token_ep = _token_endpoint_by_discovery(cid)
            if token_ep:
                _put(cid + "/oauth/token_endpoint", token_ep)
        if not token_ep:
            raise AuthExpired("authorization expired")
        form = {"grant_type": "refresh_token", "refresh_token": refresh}
        headers = {"Content-Type": "application/x-www-form-urlencoded",
                   "Accept": "application/json"}
        client_id = _get(cid + "/oauth/client")
        if client_id:
            form["client_id"] = client_id
        secret = _client_secret(cid)
        if secret and client_id:
            basic = base64.b64encode(("%s:%s" % (client_id, secret)).encode("utf-8"))
            headers["Authorization"] = "Basic " + basic.decode("ascii")
        try:
            doc = _post_token(token_ep, form, headers)
        except TokenRejected:
            _drop_tokens(cid)  # the server refused the grant: the tokens are dead
            raise AuthExpired("authorization expired") from None
        except mcp.McpError as exc:
            # transport trouble or a 5xx: the tokens may still be good, keep them
            raise mcp.McpError("token refresh failed: " + _short(str(exc))) from None
        if not doc.get("access_token"):
            _drop_tokens(cid)  # a 200 without a token is unusable either way
            raise AuthExpired("authorization expired")
        _store_tokens(cid, doc)
        return str(doc["access_token"])


def _token_endpoint_by_discovery(cid):
    """The token endpoint from a fresh discovery of the connector's server, best effort."""
    entry = None
    if _store is not None:
        try:
            entry = _store._find(str(cid))
        except Exception:
            entry = None
    url = (entry or {}).get("url")
    if not url:
        return None
    try:
        _issuer, meta = _discover(url, DISCOVERY_TIMEOUT)
    except Exception:
        return None
    return str((meta or {}).get("token_endpoint") or "")


def revoke(cid):
    """Tell the server to forget the token (when it offers revocation), then drop it."""
    cid = str(cid)
    token = _get(cid + "/oauth/access") or _get(cid + "/oauth/refresh")
    if token:
        endpoint = _revocation_endpoint(cid)
        if endpoint:
            try:
                form = {"token": token}
                client_id = _get(cid + "/oauth/client")
                if client_id:
                    form["client_id"] = client_id
                _post_token(endpoint, form,
                            {"Content-Type": "application/x-www-form-urlencoded",
                             "Accept": "application/json"})
            except Exception:
                pass  # revocation is best effort; the local tokens go either way
    _drop_tokens(cid)


def _revocation_endpoint(cid):
    cid = str(cid)
    stored = _get(cid + "/oauth/revocation_endpoint")
    if stored:
        return stored
    issuer = _get(cid + "/oauth/issuer")
    with _lock:
        meta = _metadata.get(issuer) if issuer else None
    if isinstance(meta, dict) and meta.get("revocation_endpoint"):
        return str(meta["revocation_endpoint"])
    # after a restart the metadata cache is empty: one best-effort discovery
    entry = None
    if _store is not None:
        try:
            entry = _store._find(cid)
        except Exception:
            entry = None
    url = (entry or {}).get("url")
    if not url:
        return ""
    try:
        _issuer, meta = _discover(url, DISCOVERY_TIMEOUT)
    except Exception:
        return ""
    return str((meta or {}).get("revocation_endpoint") or "")


def status(cid):
    """connected, expired, pending or none, from the stored records alone."""
    cid = str(cid)
    if _pending_for(cid):
        return "pending"
    if _get(cid + "/oauth/access"):
        return "expired" if _expired(cid) else "connected"
    return "none"


def _pending_for(cid):
    """A fresh pending record for this connector, if one is waiting; every stale
    record is swept on the way past, whichever connector it belongs to."""
    if _secrets is None:
        return None
    try:
        keys = list(_secrets.keys())
    except Exception:
        return None
    now = time.time()
    for key in keys:
        key = str(key)
        if not key.startswith(PENDING_PREFIX):
            continue
        raw = _get(key)
        try:
            doc = json.loads(raw) if raw else {}
        except Exception:
            doc = {}
        if not isinstance(doc, dict):
            _delete(key)
            continue
        try:
            created = int(doc.get("created") or 0)
        except (TypeError, ValueError):
            created = 0
        try:
            device_expires = float(doc.get("expires") or 0)
        except (TypeError, ValueError):
            device_expires = 0
        if ((doc.get("flow") == "device" and device_expires and device_expires <= now)
                or (doc.get("flow") != "device" and created + PENDING_TTL < now)):
            _delete(key)  # abandoned login: nobody will ever come back to it
            continue
        if str(doc.get("connector_id") or "") != cid:
            continue
        return key
    return None
