"""Regression tests for stable Android conversation IDs (no device or user data)."""

import asyncio
import json
import os
import sys
import tempfile
import threading
import time
import unittest
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "app" / "src" / "main" / "python"))
sys.path.insert(0, str(ROOT / "app" / "src" / "main" / "python" / "a0lite"))

# Imports read these once; each test changes HOME for the Android archive path.
_BOOT_HOME = tempfile.mkdtemp(prefix="a0lite-history-ids-boot-")
os.environ["HOME"] = _BOOT_HOME
os.environ["A0LITE_HOME"] = _BOOT_HOME

from extensions import agent, chat  # noqa: E402
import extensions.android as android_mod  # noqa: E402
import extensions.android_history as history  # noqa: E402
from a0lite_android import history as store  # noqa: E402


@contextmanager
def isolated(home):
    """Keep process-global extension state and the real profile out of the test."""
    old_home = os.environ.get("HOME")
    old_meta = dict(chat.meta)
    old_messages = list(agent.messages)
    old_saved = chat.saved
    old_identifier = chat.identifier
    old_enabled = history.history_enabled
    old_redact = history.bridge.redact
    os.environ["HOME"] = str(home)
    chat.meta.clear()
    agent.messages[:] = [{"role": "user", "content": "Test"}]
    chat.saved = False
    history.history_enabled = lambda: True
    history.bridge.redact = lambda text: text
    try:
        yield
    finally:
        if old_home is None:
            os.environ.pop("HOME", None)
        else:
            os.environ["HOME"] = old_home
        chat.meta.clear()
        chat.meta.update(old_meta)
        agent.messages[:] = old_messages
        chat.saved = old_saved
        chat.identifier = old_identifier
        history.history_enabled = old_enabled
        history.bridge.redact = old_redact


def conversation_files(home):
    base = Path(home) / "history"
    return sorted(base.glob("conv-*.json")) if base.is_dir() else []


class HistoryIdentityTest(unittest.TestCase):
    def test_id_less_boot_adopts_one_id_and_preserves_existing_chat(self):
        with tempfile.TemporaryDirectory(prefix="a0lite-history-ids-") as home:
            with isolated(home):
                base = Path(home) / "history"
                base.mkdir(parents=True)
                sentinel = base / "conv-existing.json"
                sentinel.write_text('{"schema":1,"conversation":{"id":"existing","messages":[]}}',
                                    encoding="utf-8")
                before = sentinel.read_bytes()
                allocated = iter(("stable00001", "unused00002"))
                chat.identifier = lambda: next(allocated)

                first = history.history_autosave()
                second = history.history_autosave()

                self.assertEqual(first, "stable00001")
                self.assertEqual(second, first)
                self.assertEqual(chat.meta["id"], first)
                self.assertEqual([p.name for p in conversation_files(home)],
                                 ["conv-existing.json", "conv-stable00001.json"])
                self.assertEqual(sentinel.read_bytes(), before)
                index = json.loads((base / "index.json").read_text(encoding="utf-8"))
                self.assertIn("existing", {row["id"] for row in index["conversations"]})

    def test_concurrent_autosaves_allocate_only_once(self):
        with tempfile.TemporaryDirectory(prefix="a0lite-history-race-") as home:
            with isolated(home):
                allocated = []

                def identifier():
                    allocated.append(len(allocated) + 1)
                    time.sleep(0.05)  # widen the old check-then-act race
                    return "race%05d" % len(allocated)

                chat.identifier = identifier
                threads = [threading.Thread(target=history.history_autosave) for _ in range(2)]
                for thread in threads:
                    thread.start()
                for thread in threads:
                    thread.join(timeout=5)
                self.assertTrue(all(not thread.is_alive() for thread in threads))
                self.assertEqual(len(allocated), 1, allocated)
                self.assertEqual(len(conversation_files(home)), 1)
                self.assertEqual(chat.meta["id"], "race00001")

    def test_startup_identity_hook_is_idempotent(self):
        with tempfile.TemporaryDirectory(prefix="a0lite-history-start-") as home:
            with isolated(home):
                chat.identifier = lambda: "start00001"
                history.ensure_chat_identity(None)
                first = chat.meta["id"]
                history.ensure_chat_identity(None)
                self.assertEqual(first, "start00001")
                self.assertEqual(chat.meta["id"], first)

    def test_replay_clear_does_not_start_a_new_chat(self):
        source = (ROOT / "app" / "src" / "main" / "java" / "ai" / "agentzero" /
                  "a0lite" / "MainActivity.java").read_text(encoding="utf-8")
        start = source.index("public void clearView()")
        body = source[start:source.index("\n        }", start)]
        self.assertIn("clearAndStart(false)", body)
        self.assertNotIn("clearAndStart()", body)
        self.assertNotIn("new_chat", body)
        self.assertIn("clearAndStart(true)", source)

    def test_typed_resume_uses_archive_instead_of_process_restart(self):
        class Call:
            def __init__(self, text):
                self.args, self.result = (text,), object()

        old_write = android_mod.ui.write
        old_open = history.history_open
        opened, written = [], []
        android_mod.ui.write = lambda text, *args, **kwargs: written.append(str(text))
        history.history_open = lambda cid: opened.append(cid) or '{"ok": true}'
        try:
            call = Call("/resume resume00001")
            android_mod.keep_app_commands(call)
            self.assertIsNone(call.result)
            self.assertEqual(opened, ["resume00001"])
            self.assertIn("Resuming chat resume00001", "".join(written))

            # Missing or extra arguments must not fall through to commands.resume either.
            for text in ("/resume", "/resume resume00001 echo hi"):
                opened.clear()
                call = Call(text)
                android_mod.keep_app_commands(call)
                self.assertIsNone(call.result)
                self.assertEqual(opened, [])
        finally:
            android_mod.ui.write = old_write
            history.history_open = old_open

    def test_drawer_resume_keeps_archive_id_and_messages(self):
        with tempfile.TemporaryDirectory(prefix="a0lite-history-resume-") as home:
            with isolated(home):
                target = {
                    "id": "resume00001", "title": "Test", "created": "2026-01-01 00:00:00",
                    "updated": "2026-01-01 00:01:00", "messages": [
                        {"role": "user", "content": "earlier"},
                        {"role": "assistant", "content": "reply"},
                    ],
                }
                store.save_conversation(history.history_dir(), target, redact=lambda text: text)
                chat.meta["id"] = "current00001"
                agent.messages[:] = [{"role": "user", "content": "current"}]
                history.history_autosave()

                import extensions.subagent as subagent

                old_restart = agent.restart
                old_save = chat.save
                old_schedule = history.schedule_on_loop
                old_clear = history.bridge.clear_view
                old_replay = history._replay
                old_restore = subagent.restore
                old_replay_subagent = subagent.replay
                old_thinking = history.set_thinking
                old_mode = history.set_mode
                old_interrupted = store.interrupted_note
                cleared = []

                def restart(messages):
                    # The real extension hook archives the old chat before replacement.
                    history.saved_before_restart(None)
                    agent.messages[:] = messages

                agent.restart = restart
                chat.save = lambda: None
                history.bridge.clear_view = lambda: cleared.append(chat.meta.get("id"))
                history._replay = lambda conv: None
                subagent.restore = lambda saved: ([], False)
                subagent.replay = lambda restored: None
                history.set_thinking = lambda level: None
                history.set_mode = lambda mode: None
                store.interrupted_note = lambda conv: False
                loop = asyncio.new_event_loop()
                try:
                    async def scenario():
                        # Run the scheduled job on a live loop, as the Android session does.
                        history.schedule_on_loop = lambda job: (loop.call_soon(job), True)[1]
                        result = json.loads(history.history_open(target["id"]))
                        self.assertTrue(result.get("ok"), result)
                        for _ in range(100):
                            if chat.meta.get("resumed"):
                                break
                            await asyncio.sleep(0.01)

                    loop.run_until_complete(scenario())
                    self.assertEqual(chat.meta["id"], target["id"])
                    self.assertEqual(agent.messages, target["messages"])
                    self.assertEqual(cleared, [target["id"]])
                    history.history_autosave()
                    self.assertEqual(chat.meta["id"], target["id"])
                    self.assertEqual({p.name for p in conversation_files(home)},
                                     {"conv-current00001.json", "conv-resume00001.json"})
                finally:
                    loop.close()
                    agent.restart = old_restart
                    chat.save = old_save
                    history.schedule_on_loop = old_schedule
                    history.bridge.clear_view = old_clear
                    history._replay = old_replay
                    subagent.restore = old_restore
                    subagent.replay = old_replay_subagent
                    history.set_thinking = old_thinking
                    history.set_mode = old_mode
                    store.interrupted_note = old_interrupted


if __name__ == "__main__":
    unittest.main(verbosity=2)
