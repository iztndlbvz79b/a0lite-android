#!/usr/bin/env python3
"""Host checks for the chat activity's copy/replay wiring (no Android runtime)."""

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app/src/main/java/ai/agentzero/a0lite/MainActivity.java"
BRIDGE = ROOT / "app/src/main/python/a0lite_android/bridge.py"
HISTORY = ROOT / "app/src/main/python/a0lite/extensions/android_history.py"


class ChatUiTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.main = MAIN.read_text(encoding="utf-8")
        cls.bridge = BRIDGE.read_text(encoding="utf-8")
        cls.history = HISTORY.read_text(encoding="utf-8")

    def test_tool_card_has_one_copy_menu_and_checks_content(self):
        self.assertIn("final ImageView copy;", self.main)
        self.assertNotIn("cmdCopy", self.main)
        self.assertNotIn("outCopy", self.main)
        self.assertIn("boolean hasOutput = st.hasOutput();", self.main)
        self.assertIn("boolean withButtons = !st.thinking() && open && !st.running() && st.canCopy();",
                      self.main)

    def test_reply_actions_are_one_replayable_segment(self):
        self.assertIn('K_REPLY_ACTIONS = "reply_actions"', self.main)
        self.assertIn("case K_REPLY_ACTIONS -> addBlock(replyActionBar(text), segment, false);", self.main)
        self.assertIn("private void removeReplyActionBar()", self.main)
        self.assertIn("public void replayDone()", self.main)
        self.assertIn("sink.replayDone()", self.bridge)
        self.assertIn("bridge.replay_done()", self.history)

    def test_reply_actions_have_direct_copy_and_regenerate_without_duplicates(self):
        start = self.main.index("private LinearLayout replyActionBar")
        end = self.main.index("private View iconAction", start)
        row = self.main[start:end]
        self.assertEqual(row.count("R.drawable.ic_copy"), 1)
        self.assertEqual(row.count("R.drawable.ic_retry"), 1)
        self.assertEqual(row.count("R.drawable.ic_more"), 1)
        self.assertIn('"Copy reply"', row)
        self.assertIn('"Regenerate reply"', row)
        self.assertNotIn('menu.getMenu().add("Copy reply")', row)
        self.assertNotIn('menu.getMenu().add("Retry")', row)
        self.assertIn('menu.getMenu().add("Share")', row)


if __name__ == "__main__":
    unittest.main(verbosity=2)
