#!/usr/bin/env python3
"""Source-level regression checks for the GitHub and navy-glass Android UI."""

import os
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def read(relative):
    with open(os.path.join(ROOT, relative), encoding="utf-8") as handle:
        return handle.read()


def between(text, start, end):
    return text[text.index(start):text.index(end, text.index(start))]


class GithubUiTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.main = read("app/src/main/java/ai/agentzero/a0lite/MainActivity.java")
        cls.theme = read("app/src/main/java/ai/agentzero/a0lite/Theme.java")
        cls.md = read("app/src/main/java/ai/agentzero/a0lite/Md.java")
        cls.catalog = read("app/src/main/python/a0lite_android/catalog.py")
        cls.boot = read("app/src/main/python/a0lite_android/boot.py")

    def test_github_catalog_uses_device_flow_and_requested_scopes(self):
        self.assertIn('"scopes": ["repo", "workflow", "read:org", "gist", "user"]', self.catalog)
        self.assertIn('"registration": "device-flow"', self.catalog)
        self.assertIn('"deviceFlow": True', self.catalog)
        self.assertIn('"clientId": "Ov23liowfhgkfS1oNVES"', self.catalog)

    def test_github_screen_replaces_credentials_form_with_device_signin(self):
        self.assertIn("if (isGithubDevice(catalogEntry))", self.main)
        self.assertIn("boolean githubDeviceOAuth", self.main)
        self.assertIn("isGithubDevice(entry)", self.main)
        self.assertIn("addGithubAuth", self.main)
        self.assertIn("Sign in with GitHub", self.main)
        self.assertIn("No client secret or redirect URI is needed", self.main)
        self.assertIn("Connected as @", self.main)
        self.assertIn("connectors_oauth_disconnect", self.main)
        detail = between(self.main, "private void showConnectorDetail", "private void connectorForm")
        self.assertIn("if (isGithubDevice(catalogEntry))", detail)
        self.assertIn("else if (preRegisteredOauth(catalogEntry))", detail)

    def test_device_dialog_has_copy_open_poll_and_terminal_states(self):
        for text in ("Copy code", "Open github.com/login/device", "connectors_oauth_poll",
                     "authorization_pending", "slow_down", "access_denied", "expired",
                     "interval + 5", "connectors_oauth_cancel"):
            # The first three are Java; protocol names are checked in the Python file below.
            if text in ("authorization_pending", "access_denied"):
                continue
            self.assertIn(text, self.main)
        oauth = read("app/src/main/python/a0lite_android/oauth.py")
        for text in ("authorization_pending", "slow_down", "access_denied", "expired_token",
                     "device_code", "refresh_token"):
            self.assertIn(text, oauth)

    def test_navy_background_replaces_pure_black_mode(self):
        self.assertIn("BG = 0xFF11111B", self.theme)
        self.assertIn("GLASS_SCREEN_TOP = 0xB01A1626", self.theme)
        self.assertIn("GLASS_SCREEN_BOTTOM = 0xB00D0D16", self.theme)
        self.assertNotIn("0xFF000000", self.theme)
        self.assertNotIn("pure ?", self.theme)
        self.assertNotIn("Pure black:", self.main)

    def test_library_cards_are_compact_without_clipped_text(self):
        card = between(self.main, "private View libraryCard", "private void toggleLibraryDetail")
        self.assertIn("setMinimumHeight(dip(56))", card)
        self.assertIn("action.setTextSize(12)", card)
        self.assertNotIn("setMaxLines(2)", card)
        self.assertNotIn("setEllipsize", card)
        detail = between(self.main, "private View libraryDetail", "private TextView detailLine")
        self.assertIn("actions.setOrientation(LinearLayout.VERTICAL)", detail)
        self.assertIn("actions2.setOrientation(LinearLayout.VERTICAL)", detail)

    def test_markdown_rules_are_native_nonwrapping_views(self):
        self.assertNotIn('repeat(40)', self.md)
        self.assertIn("static Part rule()", self.md)
        self.assertIn("boolean isRule()", self.md)
        self.assertIn("part.isRule()", self.main)
        rule = between(self.main, "if (part.isRule())", "if (part.isCode())")
        self.assertIn("ViewGroup.LayoutParams.MATCH_PARENT, dip(1)", rule)

    def test_boot_exposes_device_poll_cancel_and_disconnect(self):
        for name in ("connectors_oauth_poll", "connectors_oauth_cancel", "connectors_oauth_disconnect"):
            self.assertIn("def " + name, self.boot)
            self.assertIn('"' + name + '"', self.boot)


if __name__ == "__main__":
    unittest.main(verbosity=2)
