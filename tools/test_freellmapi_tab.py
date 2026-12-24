#!/usr/bin/env python3
"""Host checks for the dedicated FreeLLMAPI (Experimental) screen and its shared provider rules."""

import json
from pathlib import Path
import sys
import unittest
from types import SimpleNamespace
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT / "app/src/main/python"), str(ROOT / "app/src/main/python/a0lite")]

from extensions import llm


class FreeLLMApiTabTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.config = json.loads((ROOT / "app/src/main/python/a0lite/config.json").read_text(encoding="utf-8"))
        cls.main = (ROOT / "app/src/main/java/ai/agentzero/a0lite/MainActivity.java").read_text(encoding="utf-8")
        cls.layout = (ROOT / "app/src/main/res/layout/activity_main.xml").read_text(encoding="utf-8")
        cls.guide = (ROOT / "app/src/main/java/ai/agentzero/a0lite/FreeLLMApiGuide.java").read_text(encoding="utf-8") \
            if (ROOT / "app/src/main/java/ai/agentzero/a0lite/FreeLLMApiGuide.java").exists() else ""

    def test_preset_keeps_the_existing_default_and_openai_protocol(self):
        provider = self.config["providers"]["freellmapi"]
        self.assertEqual(provider["url"], "http://localhost:3001/v1")
        self.assertEqual(provider["ask"], ["url"])
        self.assertNotIn("key", provider)

    def test_experimental_label_and_warning_preserve_default(self):
        provider = self.config["providers"]["freellmapi"]
        self.assertEqual(provider["title"], "FreeLLMAPI (Experimental)")
        self.assertIn("may be unreliable", provider["description"])
        self.assertIn("third-party", provider["description"])
        self.assertNotEqual(self.config.get("provider"), "freellmapi")
        self.assertIn("freellmapi_experimental_note", self.layout)
        self.assertIn("freellmapi_experimental_note", self.guide)

    def test_url_normalization_matches_the_shared_gateway_rules(self):
        for suffix in ("/", "/models", "/chat/completions", "/responses", "/messages"):
            self.assertEqual(llm.gateway_url("https://router.example/v1" + suffix),
                             "https://router.example/v1")
        self.assertEqual(llm.gateway_url("http://localhost:3001/v1/"),
                         "http://localhost:3001/v1")
        for invalid in ("router.example/v1", "ftp://router.example/v1",
                        "https://user:secret@router.example/v1",
                        "https://router.example/v1?token=secret"):
            with self.assertRaises(ValueError):
                llm.gateway_url(invalid)

    def test_key_normalization_accepts_pasted_bearer_values_without_changing_tokens(self):
        self.assertEqual(llm.clean_key("  Bearer abc123  "), "abc123")
        self.assertEqual(llm.clean_key('"Bearer abc123"'), "abc123")
        self.assertEqual(llm.clean_key("'abc123'"), "abc123")
        self.assertEqual(llm.clean_key("abc 123"), "abc 123")

    def test_auth_error_classification_is_actionable_and_secret_free(self):
        error = llm.AuthenticationError(SimpleNamespace(name="FreeLLMAPI (Experimental)"), 401,
                                        '{"code":"INVALID_API_KEY","message":"secret"}')
        self.assertIn("401", str(error))
        self.assertIn("INVALID_API_KEY", str(error))
        self.assertIn("x-api-key", str(error))
        self.assertNotIn("secret", str(error))
        self.assertIn("auth_error", self.main)
        self.assertIn("Edit settings", self.main)
        self.assertIn("Retry", self.main)

    def test_auth_methods_and_transient_router_statuses_use_the_existing_gateway_path(self):
        provider = llm.Provider("freellmapi", "https://router.example/v1", "example-value")
        with patch.object(llm.config, "load", return_value={}):
            for method, expected in (("bearer", {"Authorization": "Bearer example-value"}),
                                     ("x-api-key", {"x-api-key": "example-value"}),
                                     ("api-key", {"api-key": "example-value"})):
                provider._extras["auth"] = method
                self.assertEqual(llm.auth(provider), expected)
        self.assertTrue(llm.passing(429))
        self.assertTrue(llm.passing(503))
        self.assertFalse(llm.passing(401))
        self.assertFalse(llm.passing(403))

    def test_tab_has_beginner_friendly_states_and_router_choices(self):
        source = self.main + self.layout
        for label in ("Connected", "Not connected", "Needs attention", "Send test message"):
            self.assertIn(label, source)
        for model_id in ("freellmapi/auto", "freellmapi/auto-smart"):
            self.assertIn(model_id, self.main)
        self.assertIn("FreeLLMApiGuide.show", self.main)
        self.assertTrue(self.guide, "the guide must be a separate source file")

    def test_tab_does_not_log_or_render_the_token(self):
        section = (self.main + self.layout).lower()
        self.assertNotIn("freellmapi_api_key", section)
        self.assertNotIn("getenv", section)
        self.assertIn("last 4", section)


if __name__ == "__main__":
    unittest.main()
