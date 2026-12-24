"""The app-level chat archive: one redacted JSON file per conversation plus an index in
files_dir/history, outside the workspace, written atomically after each turn and when the
app goes to the background. Resume rebuilds agent.messages from the archived provider-format
messages, so the model gets the full context again, tool calls and (truncated) results
included. The store itself is a0lite_android.history.py."""

import asyncio
import json
import os
import threading
import time
from contextlib import suppress
from pathlib import Path

from a0lite_android import bridge
from core import config
from core.extensions import after, before
from extensions.android import (_debug_log, get_mode, schedule_on_loop, set_mode,
                                set_thinking, thinking)

_HISTORY_TOOL_CAP = 8_000  # characters of a tool result kept per call, at save time

_staged_image_names: list[str] = []
_turn_was_interrupted = False
_save_lock = threading.Lock()  # the app's onPause thread saves beside the loop's turn-end saves


def _conversation_id() -> str:
    """Return the current chat's stable id, adopting one for Android's id-less boot."""
    from extensions import chat as chat_mod

    cid = str(chat_mod.meta.get("id") or "")
    if not cid:
        cid = chat_mod.identifier()
        chat_mod.meta["id"] = cid
    chat_mod.meta.setdefault("created", time.strftime("%Y-%m-%d %H:%M:%S"))
    chat_mod.meta.setdefault("cwd", str(Path.cwd()))
    return cid


@before("core.kernel.start")
def ensure_chat_identity(call) -> None:
    """Android has no terminal chat boot, but its first message still needs one identity."""
    _conversation_id()


@after("extensions.agent.turn")
def turn_saved(call) -> None:
    """The archive is written behind every finished turn; an interrupted one stays marked."""
    history_autosave()


@before("extensions.agent.restart")
def saved_before_restart(call) -> None:
    """New chat or resume: what the conversation holds now is archived before it is replaced."""
    history_autosave()


def history_dir() -> str:
    """The private folder the archive lives in: files_dir/history, outside the workspace."""
    return str(Path(os.environ.get("HOME") or str(Path.cwd().parent)) / "history")


def history_enabled() -> bool:
    """Whether the archive is written at all (Settings, History: default on).

    The key is `enabled` (what history_options writes); the older `save` spelling still wins
    when it is the only one set."""
    said = config.load().get("history", {})
    if "enabled" in said:
        return bool(said["enabled"])
    return bool(said.get("save", True))


def history_options(**fields) -> str:
    """Settings, History: save on/off, auto-delete days (0 = never), reasoning on/off.

    Returns the values as they stand now, so the app's screen can show them."""
    said = config.load().get("history", {})
    said.update({k: v for k, v in fields.items() if v is not None})
    config.save({"history": said})
    now = config.load().get("history", {})
    return json.dumps({"enabled": bool(now.get("enabled", True)),
                       "autodel_days": int(now.get("autodel_days", 0)),
                       "reasoning": bool(now.get("reasoning", True))})


def _trim_tool_results(messages: list, cap: int = _HISTORY_TOOL_CAP) -> list:
    """The provider-format messages with every tool result cut to the cap, for the archive."""
    trimmed = []
    for message in messages:
        row = dict(message)
        content = row.get("content")
        if row.get("role") == "tool" and isinstance(content, str) and len(content) > cap:
            row["content"] = content[:cap] + f"\n[truncated at {cap} characters]"
        extras = row.get("_extras")
        if isinstance(extras, dict):
            row["_extras"] = {k: v for k, v in extras.items() if k == "llm.reasoning"}
        trimmed.append(row)
    return trimmed


def _staged_names() -> list:
    """Names of the images staged for the next message (attachment metadata)."""
    return list(_staged_image_names)


def history_capture() -> dict:
    """The current conversation as the archive stores it: provider messages, state, reasoning."""
    from extensions import agent, chat as chat_mod, llm

    messages = [m for m in agent.messages if m.get("role") != "system"]
    title = ""
    for message in messages:
        if message.get("role") != "user":
            continue
        content = message.get("content", "")
        if isinstance(content, list):
            content = " ".join(str(part.get("text", "")) for part in content
                               if isinstance(part, dict) and part.get("text"))
        candidate = " ".join(str(content).split())
        if candidate and not candidate.startswith("/"):
            title = candidate
            break
    try:
        from extensions.input import box

        if not title:
            for text in box.history:
                if not text.startswith("/"):
                    title = text.strip()
                    break
    except Exception:
        pass
    reasonings = []
    for index, message in enumerate(messages):
        extras = message.get("_extras")
        said = str(extras.get("llm.reasoning") or "") if isinstance(extras, dict) else ""
        if said:
            reasonings.append({"index": index, "text": said})
    said_config = config.load().get("history", {})
    keep_reasoning = said_config.get("reasoning", True)
    busy = False
    with suppress(Exception):
        from core import kernel

        busy = bool(kernel.busy())  # saved while a turn runs (app paused): it was cut off
    model = ""
    try:
        provider, model_name = llm.current()
        model = f"{provider.title or provider.name} / {model_name}"
    except Exception:
        pass
    conv = {
        "id": _conversation_id(),
        "title": (title[:40] + "…") if len(title) > 40 else title,
        "created": str(chat_mod.meta.get("created") or time.strftime("%Y-%m-%d %H:%M:%S")),
        "updated": time.strftime("%Y-%m-%d %H:%M:%S"),
        "model": model,
        "thinking": thinking(),
        "mode": get_mode(),
        "messages": _trim_tool_results(messages),
        "attachments": _staged_names(),
        "interrupted": bool(_turn_was_interrupted or busy),
    }
    try:
        from extensions import subagent

        conv["subagents"] = subagent.records()
    except Exception:
        conv["subagents"] = []
    if keep_reasoning:
        conv["reasoning"] = reasonings
    return conv


def history_autosave() -> str:
    """Save the conversation now: after each finished turn and when the app goes to the
    background. Nothing is written when the user turned history off."""
    if not history_enabled():
        return ""
    try:
        from a0lite_android import history as store

        with _save_lock:
            conv = history_capture()
            if conv["messages"] or conv["title"]:
                store.save_conversation(history_dir(), conv, redact=bridge.redact)
        return conv["id"]
    except Exception as e:
        _debug_log(f"history autosave failed: {e!r}")
        return ""


def _group_of(updated: str) -> str:
    """Which drawer section a conversation belongs to: Today, Yesterday, Previous 7 days, Older."""
    from datetime import datetime

    try:
        when = datetime.strptime(updated, "%Y-%m-%d %H:%M:%S")
        days = (datetime.now() - when).days
    except Exception:
        return "Older"
    if days <= 0:
        return "Today"
    if days == 1:
        return "Yesterday"
    if days <= 7:
        return "Previous 7 days"
    return "Older"


def history_list(query: str = "") -> str:
    """The drawer's rows as JSON: groups in order, each with id, title, subtitle, pinned."""
    from a0lite_android import history as store

    base = history_dir()
    try:
        from extensions import chat as chat_mod

        current = str(chat_mod.meta.get("id") or "")
    except Exception:
        current = ""
    if query.strip():
        found = store.search(base, query.strip())
        rows = [{"id": row["id"], "title": row.get("title") or "(untitled)",
                 "subtitle": row.get("snippet") or row.get("updated", ""), "pinned": False,
                 "current": row["id"] == current}
                for row in found]
        return json.dumps({"groups": [{"section": "Search", "rows": rows}]})
    groups: dict[str, list] = {}
    for entry in store.list_index(base):
        row = {"id": entry["id"], "title": entry.get("title") or "(untitled)",
               "subtitle": f"{entry.get('updated', '')}  {entry.get('model', '')}".strip(),
               "pinned": bool(entry.get("pinned")), "current": entry["id"] == current}
        groups.setdefault("Pinned" if row["pinned"] else _group_of(entry.get("updated", "")), []).append(row)
    order = ["Pinned", "Today", "Yesterday", "Previous 7 days", "Older"]
    return json.dumps({"groups": [{"section": name, "rows": groups[name]}
                                  for name in order if groups.get(name)]})


def _replay(conv: dict) -> None:
    """Paint a saved conversation back into the app's views, in order, cards closed."""
    replay_tool_names = {}
    for index, message in enumerate(conv.get("messages", [])):
        role, content = message.get("role"), message.get("content")
        if role == "user":
            text = content if isinstance(content, str) else json.dumps(content)
            bridge.write_echo(text)
        elif role == "assistant":
            calls = message.get("tool_calls") or []
            body = content if isinstance(content, str) else ""
            if body.strip():
                bridge.write_md(body)
            for call in calls:
                function = call.get("function") or {}
                key = f"h{index}"
                name = function.get("name") or "tool"
                if call.get("id") is not None:
                    replay_tool_names[str(call.get("id"))] = name
                if str(name).startswith("browser_"):
                    from extensions import browser
                    shown = browser.replay_title(name, function.get("arguments"))
                else:
                    shown = str(function.get("arguments") or "")[:400]
                bridge.tool_start(key, name, shown)
                bridge.tool_end(key, True, 0.0, "")
        elif role == "tool" and isinstance(content, str):
            # The result settles the card of the assistant message before it. Never
            # replay a typed browser value from an older archive into a visible card.
            tool_name = replay_tool_names.get(str(message.get("tool_call_id") or ""), "")
            if tool_name == "browser_type":
                content = "Browser typing completed"
            bridge.tool_end(f"h{max(0, index - 1)}", True, 0.0, content[:2000])
    said_by_index = {row["index"]: row["text"] for row in conv.get("reasoning") or []}
    for index, said in said_by_index.items():
        if said:
            bridge.thinking_end(said)


def history_open(cid: str, summarize: bool = False) -> str:
    """Resume a saved conversation: full context for the model, replayed views for the app.

    The archive's provider-format messages (tool calls and truncated results included)
    become the conversation again; thinking level and mode come back with it. A long chat
    is summarized first when `summarize` says so and the resend would pass ~20K tokens.
    """
    from a0lite_android import history as store
    from extensions import agent, chat as chat_mod

    conv = store.load_conversation(history_dir(), str(cid))
    if conv.get("error"):
        return json.dumps({"error": conv["error"]})
    saved_messages = [m for m in conv.get("messages", [])
                      if m.get("role") in ("user", "assistant", "tool")]
    global _turn_was_interrupted
    _turn_was_interrupted = False
    if summarize:
        total = sum(len(json.dumps(m)) for m in saved_messages)
        if total > 80_000:  # roughly 20K tokens: keep the tail that fits, label the head
            saved_messages = store.rebuild_context(
                {"messages": saved_messages, "summary": conv.get("summary", "")}, 80_000)

    def job() -> None:
        async def run():
            from extensions import browser

            # Do not block the session loop in Java, and do not resume into a page owned
            # by the old chat if destruction failed.
            closed = await asyncio.to_thread(browser.close)
            if closed.startswith("Error:"):
                bridge.note("Could not close the previous browser page: " + closed)
                return
            agent.restart(saved_messages)  # archives the empty current chat, starts from the archive
            chat_mod.meta.update({"id": conv["id"], "created": conv.get("created", ""),
                                  "resumed": time.strftime("%Y-%m-%d %H:%M:%S")})
            chat_mod.meta.pop("sections", None)  # the archive carries no system message: renew() must re-attach every section (the built-in instructions included) on the next turn
            chat_mod.meta.pop("builtin", None)  # playbooks attached before the resume are not kept: a dev-intent message attaches them again
            from extensions import subagent

            restored, changed = subagent.restore(conv.get("subagents"))
            if changed:  # a child still marked running was killed with the app: now interrupted
                conv["subagents"] = restored
                store.save_conversation(history_dir(), conv, redact=bridge.redact)
            chat_mod.save()
            with suppress(Exception):
                set_thinking(conv.get("thinking") or "default")  # no provider set yet: the level stays saved
            set_mode("plan" if conv.get("mode") == "plan" else "build")
            try:
                bridge.clear_view()
                _replay(conv)
                subagent.replay(restored)  # the subagent cards of the chat, drawn again
                if store.interrupted_note(conv):
                    bridge.note("The last turn was interrupted")
                resend = sum(len(json.dumps(m)) for m in agent.messages) // 4
                if resend > 20_000:
                    bridge.note(f"Resuming resends about {resend // 1000}K tokens of context")
            finally:
                with suppress(Exception):
                    bridge.replay_done()  # always release the replay motion gate
        asyncio.ensure_future(run())

    if not schedule_on_loop(job):
        raise RuntimeError("The session is not running; close and reopen the app.")
    return json.dumps({"ok": True})


def history_size(cid: str) -> str:
    """The approximate token cost of resuming this chat, for the app's ask-first dialog."""
    from a0lite_android import history as store

    conv = store.load_conversation(history_dir(), str(cid))
    if conv.get("error"):
        return json.dumps({"error": conv["error"]})
    total = sum(len(json.dumps(m)) for m in conv.get("messages", []))
    return json.dumps({"tokens": total // 4})


def history_delete(cid: str) -> str:
    """Remove a conversation: its file, its photos and its index entry. Workspace files the
    agent made are never touched (they live in the workspace, not in the archive)."""
    from a0lite_android import history as store

    base = history_dir()
    gone = store.delete_conversation(base, str(cid))
    store.delete_photos(base, str(cid))
    return json.dumps({"deleted": bool(gone)})


def history_rename(cid: str, title: str) -> str:
    from a0lite_android import history as store

    conv = store.load_conversation(history_dir(), str(cid))
    if conv.get("error"):
        return json.dumps({"error": conv["error"]})
    conv["title"] = str(title)[:80]
    store.save_conversation(history_dir(), conv, redact=bridge.redact)
    return json.dumps({"ok": True})


def history_pin(cid: str, pinned: bool) -> str:
    from a0lite_android import history as store

    conv = store.load_conversation(history_dir(), str(cid))
    if conv.get("error"):
        return json.dumps({"error": conv["error"]})
    conv["pinned"] = bool(pinned)
    store.save_conversation(history_dir(), conv, redact=bridge.redact)
    return json.dumps({"ok": True})


def history_export(cid: str, fmt: str = "md") -> str:
    """The conversation as Markdown or JSON for the share sheet, through redaction."""
    from a0lite_android import history as store

    conv = store.load_conversation(history_dir(), str(cid))
    if conv.get("error"):
        return json.dumps({"error": conv["error"]})
    text = json.dumps(conv, indent=2) if fmt == "json" else _markdown_of(conv)
    return json.dumps({"text": bridge.redact(text), "title": conv.get("title") or "chat"})


def _markdown_of(conv: dict) -> str:
    out = [f"# {conv.get('title') or 'Chat'}", ""]
    for message in conv.get("messages", []):
        role = message.get("role")
        content = message.get("content")
        if role == "user":
            out += ["## You", "", str(content), ""]
        elif role == "assistant":
            if isinstance(content, str) and content.strip():
                out += ["## A0 Lite", "", content, ""]
            for call in message.get("tool_calls") or []:
                function = call.get("function") or {}
                out += [f"- tool: `{function.get('name', 'tool')}`", ""]
    return "\n".join(out)


def history_storage() -> str:
    from a0lite_android import history as store

    return json.dumps({"bytes": store.storage_used(history_dir())})


def history_clear() -> str:
    """Delete all history: every conversation file, photo folder and the index."""
    import shutil as _shutil

    base = history_dir()
    removed = 0
    try:
        if os.path.isdir(base):
            for entry in os.scandir(base):
                if entry.is_dir():
                    _shutil.rmtree(entry.path, ignore_errors=True)
                    removed += 1
                else:
                    os.remove(entry.path)
                    removed += 1
    except Exception as e:
        _debug_log(f"history clear failed: {e!r}")
    return json.dumps({"removed": removed})


def history_interrupted() -> None:
    """The app marks the conversation interrupted when it is killed mid-turn: the flag goes
    into the NEXT save (item 54)."""
    global _turn_was_interrupted
    _turn_was_interrupted = True
