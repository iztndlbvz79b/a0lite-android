"""Subagents: one focused task in a child conversation, read-only by default, a summary back.

A child is given the built-in core instructions and the task, nothing else: no conversation
history, no system sections. It runs as an asyncio task of its own (the parent awaits it,
the event loop stays free), at most MAX_CONCURRENT at once per chat, for MAX_TURNS requests
or TIMEOUT seconds, and only its final summary (capped at SUMMARY_CAP characters) goes back
to the parent model: never the transcript. A child can call no subagent of its own.

Child tools: read-only by default (`file_search`, `list_dir`, `text_editor` view only,
`web_fetch`); `bash`, `apply_patch` and `terminal` only when the parent names them, and
then through the same per-chat approval card as the parent's tools (`ask_once`).

Records are kept in the chat's metadata (`subagents`), archived with the conversation and
deleted with it. A child still `running` when the app was killed is marked `interrupted`
when the chat is opened again; a child never resumes.
"""

import asyncio
import json
import secrets
import string
import time
from contextlib import suppress

from a0lite_android import bridge
from core.extensions import after, before

from . import chat, llm, tools

MAX_TURNS = 15
TIMEOUT = 120.0
MAX_CONCURRENT = 2
SUMMARY_CAP = 2_000
TRANSCRIPT_CAP = 20_000
READ_TOOLS = ("file_search", "list_dir", "text_editor", "web_fetch")
EXTRA_TOOLS = ("bash", "apply_patch", "terminal")  # only when the parent names them, approval asked first
STATUSES = ("running", "done", "stopped", "failed", "interrupted")

_running: dict[str, dict[str, asyncio.Task]] = {}  # chat id -> child id -> the child's task
_detached: list[dict] = []  # records when there is no chat at all (piped input)


def _identifier() -> str:
    return "s" + "".join(secrets.choice(string.ascii_lowercase + string.digits) for _ in range(8))


def _chat_id() -> str:
    return str(chat.meta.get("id") or "")


def _all() -> list[dict]:
    """The live record list of the current chat (or the detached one when there is no chat)."""
    if not chat.meta:
        return _detached
    current = chat.meta.get("subagents")
    if not isinstance(current, list):
        current = []
        chat.meta["subagents"] = current
    return current


def records() -> list[dict]:
    """The current chat's subagent records, oldest first, transcripts included."""
    return [dict(record) for record in _all()]


def public(record: dict) -> dict:
    """A record for events and listings: everything but the transcript (fetched when tapped)."""
    return {key: value for key, value in record.items() if key != "transcript"}


def _sync(record: dict | None = None) -> None:
    """Write the records to the chat's metadata; with `record`, only when it is still this chat's."""
    if not chat.meta:
        return
    current = _all()
    if record is not None:
        for index, stored in enumerate(current):
            if stored.get("id") == record.get("id"):
                current[index] = dict(record)
                break
        else:
            return  # the chat was switched: the child belongs to a chat that is no longer open
    chat.update("subagents", [dict(row) for row in current])


def _redact(text: str) -> str:
    try:
        return bridge.redact(str(text or ""))
    except Exception:
        return str(text or "")


def _emit(kind: str, record: dict) -> None:
    """Tell the app's views about a child: started, updated, finished or a replay snapshot."""
    try:
        bridge.subagent_event(json.dumps({"type": kind, **public(record)}))
    except Exception:
        pass


def _autosave() -> None:
    try:
        from . import android_history

        android_history.history_autosave()
    except Exception:
        pass


def _transcribe(record: dict, line: str) -> None:
    """Append a line to the child's transcript, capped at TRANSCRIPT_CAP characters (the tail kept)."""
    text = str(record.get("transcript") or "") + _redact(line).rstrip() + "\n"
    if len(text) > TRANSCRIPT_CAP:
        marker = "[... transcript trimmed ...]\n"
        text = marker + text[-(TRANSCRIPT_CAP - len(marker)):]
    record["transcript"] = text


def _cap(text: str) -> str:
    text = _redact(text).strip()
    return text if len(text) <= SUMMARY_CAP else text[:SUMMARY_CAP - 1].rstrip() + "…"


def _cap_stopped(text: str, marker: str = "stopped: limit") -> str:
    base = _redact(text).strip()
    room = SUMMARY_CAP - len(marker) - 2
    if len(base) > room:
        base = base[:room].rstrip() + "…"
    return f"{base}\n{marker}" if base else marker


# --- Child tools --------------------------------------------------------------------------------

def _tool_schema(name: str) -> dict | None:
    """The chat-completions schema of one child tool, or None when it cannot be used here."""
    from . import android_tools
    from .tools import list_tools

    found = list_tools().get(name)
    if found is None:
        return None
    if name in android_tools._CONFIG_DEFAULTS and not android_tools.enabled(name):
        return None
    if name == "text_editor":  # view only: a child reads files, it never writes them
        return {"type": "function", "function": {
            "name": name,
            "description": "View a workspace file (read-only).",
            "parameters": {"type": "object",
                           "properties": {"command": {"type": "string", "enum": ["view"]},
                                          "path": {"type": "string"},
                                          "view_range": {"type": "array", "description": "[first_line, last_line]"}},
                           "required": ["command", "path"]}}}
    return {"type": "function", "function": {"name": name, "description": found.description,
                                             "parameters": found.parameters}}


def _choose_tools(extra) -> tuple[list[str], str]:
    """The child's tool names, or the error when the parent named a tool it cannot have."""
    if extra is None or extra == "":
        wanted = []
    elif isinstance(extra, str):
        wanted = [part.strip() for part in extra.split(",") if part.strip()]
    else:
        wanted = [str(part).strip() for part in extra if str(part).strip()]
    bad = [name for name in wanted if name not in EXTRA_TOOLS]
    if bad:
        return [], (f"Error: unknown subagent tool(s): {', '.join(bad)}. "
                    f"Extra tools a subagent may be given: {', '.join(EXTRA_TOOLS)}.")
    names = [name for name in READ_TOOLS if _tool_schema(name) is not None]
    for name in EXTRA_TOOLS:
        if name in wanted and name not in names and _tool_schema(name) is not None:
            names.append(name)
    return names, ""


async def _invoke(record: dict, names: list[str], call: dict) -> str:
    """Run one tool call of a child inside the child's allowlist; returns text for the child."""
    from . import android_tools

    function = call.get("function") or {}
    name = str(function.get("name") or "")
    try:
        arguments = json.loads(function.get("arguments") or "{}")
        if not isinstance(arguments, dict):
            arguments = {}
    except Exception:
        arguments = {}
    if name not in names:
        return f"Error: the tool {name!r} is not available to a subagent. Available: {', '.join(names)}."
    if name == "text_editor":
        if str(arguments.get("command") or "view") != "view":
            return "Error: a subagent is read-only: text_editor takes only the view command."
        kept = {"command": "view", "path": str(arguments.get("path") or "")}
        if isinstance(arguments.get("view_range"), list):
            kept["view_range"] = arguments["view_range"]
        arguments = kept
    if name in EXTRA_TOOLS:  # the same approval card as the parent's tools, once per chat, one key per tool
        allowed = await android_tools.ask_once(
            android_tools.subagent_ask_key(name),
            {"subagent": record.get("id", ""), "tool": name,
             "arguments": json.dumps(arguments, ensure_ascii=True)[:1500]})
        if not allowed:
            return "Error: the user did not allow this tool for a subagent."
    found = tools.list_tools().get(name)
    if found is None:
        return f"Error: the tool {name!r} is not available."
    try:
        result = await tools.invoke(found, arguments)
    except asyncio.CancelledError:
        raise
    except Exception as e:
        return f"Error: {e}"
    text = result.text if isinstance(result, tools.Result) else str(result)
    return tools.shorten(text)


# --- One child ----------------------------------------------------------------------------------

def _calls_text(calls: list) -> str:
    parts = []
    for call in calls:
        function = call.get("function") or {}
        arguments = str(function.get("arguments") or "")
        parts.append(f"{function.get('name', '?')}({arguments[:200]})")
    return "; ".join(parts)


async def _converse(record: dict, names: list[str], messages: list[dict]) -> tuple[str, bool]:
    """Ask the model until it answers without tool calls.

    Returns the text of the last reply and whether the child stopped at MAX_TURNS with work
    still to do. Each child request counts toward the chat's usage.
    """
    from . import agent

    schemas = [schema for name in names if (schema := _tool_schema(name)) is not None]
    while True:
        if record["turns"] >= MAX_TURNS:
            return str(record.get("summary") or ""), True
        record["turns"] += 1
        _sync(record)
        _emit("updated", record)
        answer = await llm.complete(messages, lambda text: None, schemas)
        agent.count(llm.usage)
        content = str(answer.get("content") or "")
        messages.append(answer)
        calls = answer.get("tool_calls") or []
        if content.strip():
            record["summary"] = _cap(content)
            _transcribe(record, "assistant: " + content.strip()[:2000])
        if calls:
            _transcribe(record, "tool calls: " + _calls_text(calls))
        if not calls:
            return content.strip(), False
        for call in calls:
            result = await _invoke(record, names, call)
            messages.append({"role": "tool", "tool_call_id": str(call.get("id") or ""), "content": result})
            _transcribe(record, "tool result: " + result[:1000])
        _sync(record)


async def _child(record: dict, names: list[str]) -> str:
    """Run one child to its end; returns the summary text for the parent. Never raises."""
    from . import android_builtin

    messages = [{"role": "system", "content": android_builtin.CORE},
                {"role": "user", "content": str(record.get("task") or "")}]
    try:
        text, limited = await asyncio.wait_for(_converse(record, names, messages), TIMEOUT)
        if limited:
            record["status"] = "stopped"
            record["summary"] = _cap_stopped(text)
        else:
            record["status"] = "done"
            record["summary"] = _cap(text) if text else "(the subagent returned no text)"
    except asyncio.TimeoutError:
        record["status"] = "stopped"
        record["summary"] = _cap_stopped(str(record.get("summary") or ""))
    except asyncio.CancelledError:
        record["status"] = "stopped"
        record["summary"] = _cap_stopped(str(record.get("summary") or ""), "stopped")
    except Exception as e:
        record["status"] = "failed"
        record["summary"] = _redact(f"Subagent failed: {type(e).__name__}: {e}")[:300]
    finally:
        record["ended"] = time.time()
        _sync(record)
        _emit("finished", record)
        _autosave()
    return str(record.get("summary") or "")


# --- The tool's implementation ------------------------------------------------------------------

async def delegate(task: str, extra_tools=None) -> str | tools.Result:
    """Run one subagent for `task`: its final summary (capped) back, or a short error."""
    task_text = str(task or "").strip()
    if not task_text:
        return tools.Result("Error: subagent needs a task.", False)
    chat_id = _chat_id()
    running = {key: value for key, value in _running.get(chat_id, {}).items() if not value.done()}
    if running:
        _running[chat_id] = running
    else:
        _running.pop(chat_id, None)
    if len(running) >= MAX_CONCURRENT:
        return tools.Result(f"Error: {MAX_CONCURRENT} subagents are already running in this chat; "
                            "wait for one to finish or cancel it first.", False)
    names, error = _choose_tools(extra_tools)
    if error:
        return tools.Result(error, False)
    record = {"id": _identifier(), "task": _redact(task_text), "status": "running", "summary": "",
              "started": time.time(), "ended": 0.0, "turns": 0, "transcript": ""}
    current = _all()
    current.append(record)
    _sync()
    _emit("started", record)
    _autosave()
    child = asyncio.create_task(_child(record, names))
    _running.setdefault(chat_id, {})[record["id"]] = child
    try:
        summary = await child
    except asyncio.CancelledError:  # the parent's turn was cancelled: the child ends here too
        child.cancel()
        with suppress(Exception):
            await asyncio.wait([child], timeout=2.0)
        raise
    finally:
        slots = _running.get(chat_id)
        if slots is not None:
            slots.pop(record["id"], None)
            if not slots:
                _running.pop(chat_id, None)
    return tools.Result(str(summary), record.get("status") == "done")


def cancel(child_id: str) -> bool:
    """Cancel one running child of the current chat; True when it was running."""
    child = _running.get(_chat_id(), {}).get(str(child_id))
    if child is None or child.done():
        return False
    child.cancel()
    return True


def cancel_all(chat_id: str | None = None) -> int:
    """Cancel every running child (of one chat, or all): the Stop button, a new chat, exit."""
    cancelled = 0
    for key in ([str(chat_id)] if chat_id is not None else list(_running)):
        for child in list(_running.get(key, {}).values()):
            if not child.done():
                child.cancel()
                cancelled += 1
    return cancelled


# --- Persistence: archived with the chat, never resumed -----------------------------------------

def restore(saved) -> tuple[list[dict], bool]:
    """Load a chat's subagent records into the current chat.

    A child still `running` was cut off by the app being killed: it becomes `interrupted` and
    its end is stamped (it never resumes). Returns the records and whether any changed.
    """
    fresh: list[dict] = []
    changed = False
    for row in saved or []:
        if not isinstance(row, dict) or not row.get("id"):
            continue
        record = dict(row)
        record.setdefault("task", "")
        record.setdefault("status", "done")
        record.setdefault("summary", "")
        record.setdefault("started", 0.0)
        record.setdefault("ended", 0.0)
        record.setdefault("turns", 0)
        record.setdefault("transcript", "")
        if record["status"] == "running":
            record["status"] = "interrupted"
            record["ended"] = record.get("ended") or time.time()
            record["summary"] = _cap_stopped(str(record.get("summary") or ""), "interrupted")
            changed = True
        fresh.append(record)
    if chat.meta:
        chat.meta["subagents"] = fresh
    return fresh, changed


def replay(restored) -> None:
    """Tell the app's views about the restored records, so their cards are drawn again."""
    for record in restored or []:
        if isinstance(record, dict) and record.get("id"):
            _emit("snapshot", record)


def transcript(child_id: str) -> str:
    """The stored transcript of one child: from the open chat, else from the chat's archive."""
    wanted = str(child_id or "")
    for record in records():
        if record.get("id") == wanted:
            return str(record.get("transcript") or "")
    try:
        from a0lite_android import history as store
        from . import android_history

        conv = store.load_conversation(android_history.history_dir(), _chat_id()) if _chat_id() else {}
        for record in conv.get("subagents") or []:
            if isinstance(record, dict) and record.get("id") == wanted:
                return str(record.get("transcript") or "")
    except Exception:
        pass
    return ""


# --- Hooks --------------------------------------------------------------------------------------

@before("extensions.agent.restart")
def cancel_on_restart(call) -> None:
    """New chat or resume: no child of the old chat goes on running."""
    cancel_all()


@before("extensions.chat.change", order=-2)
def cancel_on_change(call) -> None:
    """Switching chats ends the running children of the one left."""
    cancel_all()


@after("extensions.chat.end")
def cancel_on_end(call) -> None:
    """Exit: nothing keeps running behind the session."""
    cancel_all()
