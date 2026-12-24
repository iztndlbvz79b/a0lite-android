#!/usr/bin/env python3
"""Host tests for GitHub's secret-less device authorization flow.

All HTTP is replaced with an in-memory fake. No GitHub request, real token, or
network access is used; assertions also check that token material never appears
in the values returned to the Android UI or written to connector config.
"""

import json
import os
import sys
import tempfile
import unittest
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
for path in (os.path.join(ROOT, "app", "src", "main", "python"),
             os.path.join(ROOT, "app", "src", "main", "python", "a0lite"),
             os.path.join(ROOT, "app", "src", "main", "python", "a0lite_android")):
    if path not in sys.path:
        sys.path.insert(0, path)

from a0lite_android import oauth
from a0lite_android import bridge
import extensions.connectors as connectors
import extensions.android_connectors as ac

CLIENT_ID = "Ov23liowfhgkfS1oNVES"
SCOPES = ["repo", "workflow", "read:org", "gist", "user"]
ACCESS = "fake-github-access-token"
REFRESH = "fake-github-refresh-token"
NEW_ACCESS = "fake-github-new-access-token"
NEW_REFRESH = "fake-github-new-refresh-token"
DEVICE_CODE = "fake-device-code-must-stay-private"


class DictSecrets:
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


class GithubDeviceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="a0lite-github-device-")
        self.secrets = DictSecrets()
        self.old_http = oauth._http_raw
        self.old_secrets = oauth._secrets
        self.old_store = oauth._store
        self.old_ac_store = ac._store
        self.store = connectors.ConnectorStore(self.tmp, self.secrets)
        oauth._store = self.store
        ac._store = self.store
        self.requests = []
        self.token_forms = []
        self.poll_events = []
        self.refresh_doc = {
            "access_token": NEW_ACCESS,
            "refresh_token": NEW_REFRESH,
            "expires_in": 3600,
            "scope": "repo workflow read:org gist user",
        }
        self.revoked = []
        oauth._http_raw = self.fake_http
        with oauth._lock:
            oauth._metadata.clear()
        self.cid = self.store.add(
            "GitHub", "https://api.githubcopilot.com/mcp", "oauth", None, None,
            scopes=SCOPES, client_id=CLIENT_ID, device_flow=True)["id"]

    def tearDown(self):
        oauth._http_raw = self.old_http
        oauth._secrets = self.old_secrets
        oauth._store = self.old_store
        ac._store = self.old_ac_store

    @staticmethod
    def _json(doc, status=200):
        return status, {}, json.dumps(doc).encode("utf-8")

    @staticmethod
    def _form(data):
        return {key: values[0] for key, values in urllib.parse.parse_qs(
            (data or b"").decode("utf-8"), keep_blank_values=True).items()}

    def fake_http(self, url, timeout, data=None, headers=None, method=None):
        headers = headers or {}
        self.requests.append({"url": url, "data": data, "headers": headers, "method": method})
        if url == oauth.GITHUB_DEVICE_CODE_URL:
            return self._json({
                "device_code": DEVICE_CODE,
                "user_code": "ABCD-1234",
                "verification_uri": oauth.GITHUB_VERIFICATION_URL,
                "expires_in": 900,
                "interval": 5,
            })
        if url == oauth.GITHUB_TOKEN_URL:
            form = self._form(data)
            self.token_forms.append(form)
            grant = form.get("grant_type")
            if grant == "urn:ietf:params:oauth:grant-type:device_code":
                event = self.poll_events.pop(0) if self.poll_events else {"error": "authorization_pending"}
                if "access_token" in event:
                    return self._json(event)
                return self._json(event, status=400)
            if grant == "refresh_token":
                return self._json(self.refresh_doc)
            return self._json({"error": "unsupported_grant_type"}, status=400)
        if url == oauth.GITHUB_API_URL + "/user":
            return self._json({"login": "octocat"})
        if url == oauth.GITHUB_REVOCATION_URL:
            self.revoked.append(self._form(data))
            return self._json({})
        raise AssertionError("unexpected HTTP URL: " + url)

    def start(self):
        result = oauth.device_start(self.cid, CLIENT_ID, SCOPES)
        self.assertNotIn("error", result, str(result))
        return result

    def test_start_uses_public_client_and_requested_scopes_without_device_code(self):
        result = self.start()
        self.assertTrue(result["device_flow"])
        self.assertEqual(result["verification_uri"], "https://github.com/login/device")
        self.assertEqual(result["user_code"], "ABCD-1234")
        self.assertNotIn("device_code", result)
        self.assertNotIn(DEVICE_CODE, json.dumps(result))
        form = self._form(self.requests[0]["data"])
        self.assertEqual(form["client_id"], CLIENT_ID)
        self.assertEqual(form["scope"], "repo workflow read:org gist user")
        self.assertNotIn("redirect_uri", form)
        self.assertNotIn("client_secret", form)
        record = json.loads(self.secrets.get("oauth/pending/" + result["state"]))
        self.assertEqual(record["device_code"], DEVICE_CODE)
        self.assertEqual(self.secrets.get(self.cid + "/oauth/client"), CLIENT_ID)

    def test_pending_and_slow_down_increase_the_interval(self):
        result = self.start()
        self.poll_events = [{"error": "authorization_pending"}, {"error": "slow_down"}]
        first = oauth.device_poll(result["state"])
        second = oauth.device_poll(result["state"])
        self.assertEqual(first["status"], "pending")
        self.assertEqual(first["interval"], 5)
        self.assertEqual(second["status"], "slow_down")
        self.assertEqual(second["interval"], 10)
        record = json.loads(self.secrets.get("oauth/pending/" + result["state"]))
        self.assertEqual(record["interval"], 10)

    def test_denial_and_expiry_close_the_pending_flow(self):
        denied = self.start()
        self.poll_events = [{"error": "access_denied"}]
        result = oauth.device_poll(denied["state"])
        self.assertEqual(result["status"], "denied")
        self.assertIsNone(self.secrets.get("oauth/pending/" + denied["state"]))

        expired = self.start()
        key = "oauth/pending/" + expired["state"]
        record = json.loads(self.secrets.get(key))
        record["expires"] = 1
        self.secrets.put(key, json.dumps(record))
        result = oauth.device_poll(expired["state"])
        self.assertEqual(result["status"], "expired")
        self.assertIsNone(self.secrets.get(key))

    def test_success_stores_tokens_and_username_but_returns_no_secrets(self):
        result = self.start()
        self.poll_events = [{
            "access_token": ACCESS,
            "refresh_token": REFRESH,
            "expires_in": 3600,
            "scope": "repo workflow read:org gist user",
        }]
        done = oauth.device_poll(result["state"])
        self.assertEqual(done["status"], "connected")
        self.assertEqual(done["username"], "octocat")
        self.assertEqual(self.secrets.get(self.cid + "/oauth/access"), ACCESS)
        self.assertEqual(self.secrets.get(self.cid + "/oauth/refresh"), REFRESH)
        self.assertEqual(oauth.username(self.cid), "octocat")
        returned = json.dumps(done)
        self.assertNotIn(ACCESS, returned)
        self.assertNotIn(REFRESH, returned)
        self.assertNotIn(DEVICE_CODE, returned)
        with open(os.path.join(self.tmp, "connectors.json"), encoding="utf-8") as handle:
            config = handle.read()
        self.assertNotIn(ACCESS, config)
        self.assertNotIn(REFRESH, config)
        self.assertNotIn(DEVICE_CODE, config)
        self.assertEqual(oauth.headers_for(self.cid), {"Authorization": "Bearer " + ACCESS})

    def test_expired_access_token_refreshes_automatically(self):
        result = self.start()
        self.poll_events = [{
            "access_token": ACCESS,
            "refresh_token": REFRESH,
            "expires_in": 3600,
        }]
        oauth.device_poll(result["state"])
        self.secrets.put(self.cid + "/oauth/expires", "1")
        self.assertEqual(oauth.headers_for(self.cid), {"Authorization": "Bearer " + NEW_ACCESS})
        refresh = [form for form in self.token_forms if form.get("grant_type") == "refresh_token"]
        self.assertEqual(len(refresh), 1)
        self.assertEqual(refresh[0]["refresh_token"], REFRESH)
        self.assertEqual(refresh[0]["client_id"], CLIENT_ID)
        self.assertNotIn("client_secret", refresh[0])
        self.assertNotIn("redirect_uri", refresh[0])
        self.assertEqual(self.secrets.get(self.cid + "/oauth/access"), NEW_ACCESS)
        self.assertEqual(self.secrets.get(self.cid + "/oauth/refresh"), NEW_REFRESH)

    def test_disconnect_revokes_and_clears_local_authorization(self):
        result = self.start()
        self.poll_events = [{"access_token": ACCESS, "refresh_token": REFRESH, "expires_in": 3600}]
        oauth.device_poll(result["state"])
        oauth.disconnect(self.cid)
        self.assertEqual(self.revoked[0]["token"], ACCESS)
        self.assertIsNone(self.secrets.get(self.cid + "/oauth/access"))
        self.assertIsNone(self.secrets.get(self.cid + "/oauth/refresh"))
        self.assertIsNone(self.secrets.get(self.cid + "/oauth/username"))

    def test_github_high_risk_actions_are_classified(self):
        for tool in ("push_files", "delete_repository", "merge_pull_request",
                     "create_release", "update_release", "create_or_update_file_contents"):
            self.assertTrue(ac._github_action_required(tool, {}), tool)
        self.assertTrue(ac._github_action_required("update_repository", {"visibility": "private"}))
        self.assertFalse(ac._github_action_required("get_repository", {}))
        self.assertFalse(ac._github_action_required("list_releases", {}))
        self.assertTrue(ac._github_approval_required("GitHub", "push_files", {}))
        self.assertFalse(ac._github_approval_required("GitLab", "delete_repository", {}))

    def test_connector_view_exposes_username_but_not_tokens(self):
        result = self.start()
        self.poll_events = [{"access_token": ACCESS, "refresh_token": REFRESH, "expires_in": 3600}]
        oauth.device_poll(result["state"])
        view = ac.connectors_view()
        row = next(row for row in view["connectors"] if row["id"] == self.cid)
        self.assertTrue(row["device_flow"])
        self.assertEqual(row["username"], "octocat")
        self.assertNotIn(ACCESS, json.dumps(view))
        self.assertNotIn(REFRESH, json.dumps(view))

    def test_unknown_device_error_is_not_echoed(self):
        result = self.start()
        self.poll_events = [{"error": ACCESS}]
        done = oauth.device_poll(result["state"])
        self.assertEqual(done["status"], "error")
        self.assertEqual(done["code"], "device_poll_failed")
        self.assertNotIn(ACCESS, json.dumps(done))

    def test_renamed_github_and_approval_bridge_keep_fresh_approval(self):
        self.store._qualified_map["renamed__push_files"] = (self.cid, "push_files", True)
        self.assertTrue(ac._github_call_required(
            "Renamed", "renamed__push_files", "push_files", {}))

        class Sink:
            def __init__(self):
                self.calls = []

            def permissionRequest(self, *args):
                self.calls.append(args)

        sink = Sink()
        old_sink = bridge.sink
        bridge.sink = sink
        try:
            bridge.permission_request("one", "Renamed", "push_files", "{}", False, True)
            bridge.permission_request("two", "Other", "get_repo", "{}", False)
        finally:
            bridge.sink = old_sink
        self.assertEqual(len(sink.calls[0]), 6)
        self.assertIs(sink.calls[0][-1], True)
        self.assertEqual(len(sink.calls[1]), 5)


if __name__ == "__main__":
    unittest.main(verbosity=2)
