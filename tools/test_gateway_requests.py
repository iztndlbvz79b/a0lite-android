"""Exercise gateway setup, saved credentials and model/chat HTTP requests against a local server."""
import asyncio
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT / "app/src/main/python"), str(ROOT / "app/src/main/python/a0lite")]

from core import config
from extensions import android, agent, llm
from a0lite_android import boot


class GatewayHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def answer(self, post=False):
        server = self.server
        server.calls.append((self.command, self.path, dict(self.headers)))
        header = {"bearer": "Authorization", "x-api-key": "x-api-key", "api-key": "api-key"}[server.method]
        expected = "Bearer test-token" if server.method == "bearer" else "test-token"
        authorized = self.headers.get(header) == expected
        self.send_response(200 if authorized else 401)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        if authorized:
            payload = {"ok": True} if post else {"data": [{"id": "test-model"}]}
        else:
            # Even a server echoing a credential must not expose it in the error UI.
            payload = {"code": "INVALID_API_KEY", "message": self.headers.get(header, "")}
        self.wfile.write(json.dumps(payload).encode())

    def do_GET(self):
        self.answer()

    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        self.answer(post=True)


class GatewayRequestsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.saved = config.local, config.layers, config.settings, android._loop
        config.local, config.layers, config.settings = Path(self.tmp.name), {}, {}
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), GatewayHandler)
        self.server.method, self.server.calls = "bearer", []
        self.server_thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.server_thread.start()
        self.url = f"http://127.0.0.1:{self.server.server_port}/v1"
        self.loop = asyncio.new_event_loop()
        self.thread = threading.Thread(target=self.loop.run_forever, daemon=True)
        self.thread.start()
        android._loop = self.loop
        self.env = patch.dict(os.environ)
        self.env.start()
        self.note = patch.object(agent, "note")
        self.idle = patch.object(agent, "idle")
        self.note.start()
        self.idle.start()

    def tearDown(self):
        self.loop.call_soon_threadsafe(self.loop.stop)
        self.thread.join(5)
        self.loop.close()
        self.server.shutdown()
        self.server.server_close()
        self.server_thread.join(5)
        self.note.stop()
        self.idle.stop()
        self.env.stop()
        config.local, config.layers, config.settings, android._loop = self.saved
        self.tmp.cleanup()

    def add(self, key="test-token", method="bearer", suffix=""):
        result = json.loads(boot.gateway_add("Test gateway", self.url + suffix, "chat", key, method))
        self.assertTrue(result.get("ok"), result)
        return llm.providers()["test-gateway"]

    def test_model_and_completion_requests_use_selected_auth(self):
        for method in ("bearer", "x-api-key", "api-key"):
            with self.subTest(method=method):
                self.server.method = method
                if method == "bearer":
                    self.add(key=' "Bearer test-token" ', suffix="/chat/completions/")
                else:
                    result = json.loads(boot.provider_apply("test-gateway", json.dumps({"auth": method})))
                    self.assertTrue(result["ok"])
                provider = llm.providers()["test-gateway"]
                result = json.loads(boot.models_list(provider.name))
                self.assertEqual(result["models"], ["test-model"])
                with llm.fetch(provider, "/chat/completions", {"model": "test-model"}) as response:
                    self.assertTrue(json.load(response)["ok"])
                fields = json.loads(boot.provider_fields(provider.name))["fields"]
                self.assertEqual(next(f["value"] for f in fields if f["field"] == "auth"), method)
        self.assertEqual({path for _, path, _ in self.server.calls}, {"/v1/models", "/v1/chat/completions"})
        self.assertNotIn("test-token", (config.local / "config.json").read_text())
        # Simulate process restart: reload the key and config from their persisted files.
        os.environ.pop("TEST_GATEWAY_API_KEY")
        os.environ.update(config.variables(config.local))
        config.settings = config.read(config.local / "config.json")
        self.assertEqual(llm.auth(llm.providers()["test-gateway"]), {"api-key": "test-token"})

    def test_auth_failure_is_not_retried_or_replaced_by_manual_model_entry(self):
        self.add(key="wrong-secret")
        result = json.loads(boot.models_list("test-gateway"))
        self.assertTrue(result["auth_error"])
        self.assertIn("401", result["error"])
        self.assertIn("INVALID_API_KEY", result["error"])
        self.assertIn("x-api-key", result["error"])
        self.assertNotIn("wrong-secret", json.dumps(result))
        self.assertEqual(len(self.server.calls), 1)
        # Editing the key replaces the live value; next list works without restarting.
        result = json.loads(boot.provider_apply("test-gateway", json.dumps({"key": "Bearer test-token"})))
        self.assertTrue(result["ok"])
        self.assertEqual(json.loads(boot.models_list("test-gateway"))["models"], ["test-model"])

    def test_url_prefixes_and_auth_validation(self):
        for prefix in ("/v1", "/api/v1", "/openai/v1"):
            for suffix in ("/", "/models", "/messages", "/responses", "/chat/completions/"):
                self.assertEqual(llm.gateway_url("https://example.com" + prefix + suffix),
                                 "https://example.com" + prefix)
        self.assertEqual(llm.gateway_url("https://example.com"), "https://example.com")
        for bad in ("https://example.com?key=secret", "https://user:secret@example.com", "file:///x"):
            with self.assertRaises(ValueError):
                llm.gateway_url(bad)
        self.add()
        before = config.load()
        result = json.loads(boot.provider_apply("test-gateway", json.dumps({"auth": "bad", "key": "changed"})))
        self.assertFalse(result["ok"])
        self.assertEqual(before, config.load())
        self.assertEqual(os.environ["TEST_GATEWAY_API_KEY"], "test-token")

    def test_freellmapi_preset_discovers_models_with_bearer_and_rejects_remote_http(self):
        config.settings = {"providers": {
            "freellmapi": {
                "title": "FreeLLMAPI (Experimental)",
                "description": "Experimental: may be unreliable; prompts go to a third-party router/provider. Self-hosted OpenAI-compatible router with automatic failover",
                "url": self.url,
                "ask": ["url"],
            }
        }}
        os.environ["FREELLMAPI_API_KEY"] = "test-token"
        provider = llm.providers()["freellmapi"]
        result = json.loads(boot.models_list(provider.name))
        self.assertEqual(result["models"], ["test-model"])
        self.assertEqual(self.server.calls[-1][2].get("Authorization"), "Bearer test-token")

        rejected = json.loads(boot.provider_apply(
            "freellmapi", json.dumps({"url": "http://router.example/v1"})))
        self.assertFalse(rejected["ok"])
        self.assertIn("must use https://", rejected["error"])


if __name__ == "__main__":
    unittest.main()
