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


def _ensure_client(cid, meta, client_id):
    """A client id for this connector: the one given, a stored one, or a dynamic
    registration (RFC 7591) when the server offers it. Returns (id, secret)."""
    if client_id:
        _put(str(cid) + "/oauth/client", str(client_id))
        return str(client_id), None
    stored = _get(str(cid) + "/oauth/client")
    if stored:
        return stored, _client_secret(cid)
    endpoint = (meta or {}).get("registration_endpoint")
    if not endpoint:
        return None, None
    body = json.dumps({
        "client_name": CLIENT_NAME,
        "redirect_uris": [REDIRECT_URI],
        "grant_types": ["authorization_code", "refresh_token"],
        "response_types": ["code"],
        "token_endpoint_auth_method": "none",
    }).encode("utf-8")
    try:
        doc = _http_json(str(endpoint), DISCOVERY_TIMEOUT, data=body,
                         headers={"Content-Type": "application/json",
                                  "Accept": "application/json"}, method="POST")
    except Exception:
        return None, None
    new_id = doc.get("client_id")
    if not new_id:
        return None, None
    _put(str(cid) + "/oauth/client", str(new_id))
    if doc.get("client_secret"):
        _put(str(cid) + "/oauth/client_secret", str(doc["client_secret"]))
    return str(new_id), (str(doc["client_secret"]) if doc.get("client_secret") else None)


# -- the login flow ----------------------------------------------------------------

def start(cid, url, scopes=None, client_id=None):
    """Begin the PKCE login for one connector: the URL to open and the state to keep.

    The pending flow lives in the secrets backend under oauth/pending/<state>;
    nothing about it reaches the config file or any log."""
    cid = str(cid)
    scopes = [str(s).strip() for s in (scopes or []) if str(s).strip()]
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
    resolved_id, _secret = _ensure_client(cid, meta, client_id)
    if not resolved_id:
        return {"error": "no client registration available"}
    verifier = _verifier()
    state = os.urandom(32).hex()
    record = {
        "connector_id": cid,
        "state": state,
        "verifier": verifier,
        "redirect_uri": REDIRECT_URI,
        "client_id": resolved_id,
        "authorization_endpoint": auth_ep,
        "token_endpoint": token_ep,
        "scopes": scopes,
        "created": int(time.time()),
    }
    _put(PENDING_PREFIX + state, json.dumps(record))
    params = {
        "response_type": "code",
        "client_id": resolved_id,
        "redirect_uri": REDIRECT_URI,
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
    """Finish a login: validate the state, exchange the code, store the tokens."""
    state = str(state or "")
    if not state:
        return {"ok": False, "error": "missing state"}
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
        return {"ok": False, "error": "unknown state"}
    try:
        created = int(record.get("created") or 0)
    except (TypeError, ValueError):
        created = 0
    if created + PENDING_TTL < time.time():
        _delete(key)
        return {"ok": False, "error": "stale state"}
    code, uri_state = _parse_redirect(uri_or_code)
    if not code:
        return {"ok": False, "error": "no authorization code"}
    if uri_state is not None and not hmac.compare_digest(uri_state, state):
        return {"ok": False, "error": "state mismatch"}
    token_ep = str(record.get("token_endpoint") or "")
    if not token_ep:
        return {"ok": False, "error": "no token endpoint"}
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
        return {"ok": False, "error": _short(str(exc) or exc.__class__.__name__)}
    if not doc.get("access_token"):
        err = doc.get("error")
        return {"ok": False, "error": "token exchange failed"
                + (": %s" % err if err else "")}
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
    access = _get(cid + "/oauth/access")
    if access:
        endpoint = _revocation_endpoint(cid)
        if endpoint:
            try:
                form = {"token": access}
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
        if created + PENDING_TTL < now:
            _delete(key)  # abandoned login: nobody will ever come back to it
            continue
        if str(doc.get("connector_id") or "") != cid:
            continue
        return key
    return None
