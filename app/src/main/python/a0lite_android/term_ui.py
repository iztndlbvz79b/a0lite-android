"""The Terminal page's shell, routed through TerminalEngine's proot Alpine session.

The app's Java code calls these functions from its own threads. Commands are never
run with the Android /system/bin/sh: TerminalEngine.beginTerminal starts Alpine's
/bin/sh under proot, pollTerminal streams its output and cwd, and inputTerminal feeds
stdin. If the engine is unavailable, busy or not ready, the request is refused with
an explicit error and nothing is silently launched in its place.

Transcript entries are {"i": <number>, "k": "cmd"|"out"|"err"|"note"|"in", "t": <text>};
the numbers only grow, also across `term_clear` and trimming. Bounds: the transcript
keeps at most 4000 entries and 400_000 characters (oldest entries dropped first), and
one command's output keeps at most 200_000 characters: what comes after that is dropped
and one `[output truncated]` note marks where.
"""

import json
import re
import threading
import time
from collections import deque
from contextlib import suppress

CODES = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b[@-Z\\-_]|[\x00-\x08\x0b-\x0c\x0e-\x1f\x7f]")

_KEEP_CHARS = 400_000
_KEEP_ENTRIES = 4000
_CMD_CAP = 200_000
_ENTRY_CAP = 200_000
_STOP_WAIT = 5.0

_lock = threading.RLock()
_cwd: str | None = None
_entries: deque[dict] = deque()
_chars = 0
_seq = 0
_running = False
_stop_requested = False
_cmd_out = 0
_cmd_cut = False
_test_engine = None


def set_engine_for_tests(engine) -> None:
    """Inject a host test engine; production leaves this unset and uses the Java singleton."""
    global _test_engine
    _test_engine = engine


def _engine():
    if _test_engine is not None:
        return _test_engine
    try:
        from java import jclass

        return jclass("ai.agentzero.a0lite.TerminalEngine").active()
    except Exception:
        return None


def _workspace(engine=None) -> str:
    if engine is not None:
        try:
            found = str(engine.workspacePath() or "")
            if found:
                return found
        except Exception:
            pass
    return "/root/workspace"


def _cwd_now(engine=None) -> str:
    if _cwd:
        return _cwd
    return _workspace(engine if engine is not None else _engine())


def _clean(text: str) -> str:
    return "\n".join(line.rstrip("\r").rsplit("\r", 1)[-1] for line in CODES.sub("", text).split("\n"))


def _append_locked(kind: str, text: str) -> int:
    global _seq, _chars
    if len(text) > _ENTRY_CAP:
        text = text[:_ENTRY_CAP]
    _seq += 1
    _entries.append({"i": _seq, "k": kind, "t": text})
    _chars += len(text)
    while _entries and (_chars > _KEEP_CHARS or len(_entries) > _KEEP_ENTRIES):
        _chars -= len(_entries.popleft()["t"])
    return _seq


def _append(kind: str, text: str) -> int:
    with _lock:
        return _append_locked(kind, text)


def _append_out_locked(text: str) -> None:
    global _cmd_out, _cmd_cut
    if not text or _cmd_cut:
        return
    room = _CMD_CAP - _cmd_out
    if room <= 0:
        _cmd_cut = True
        _append_locked("note", "[output truncated]")
        return
    cut = len(text) > room
    if cut:
        text = text[:room]
    _cmd_out += len(text)
    _append_locked("out", text)
    if cut:
        _cmd_cut = True
        _append_locked("note", "[output truncated]")


def _not_running_error(engine) -> str:
    if engine is None:
        return "Terminal backend is not available"
    try:
        if bool(engine.terminalRunning()):
            return "Terminal backend is busy running another command"
    except Exception:
        pass
    reason = ""
    with suppress(Exception):
        reason = str(engine.readinessReason() or "")
    return "Terminal backend is not ready" + (": " + reason if reason else "")


def _drain_locked() -> None:
    global _running, _cwd, _stop_requested
    if not _running:
        return
    engine = _engine()
    if engine is None:
        _running = False
        _stop_requested = False
        _append_locked("note", "[Terminal backend is not available]")
        return
    try:
        state = json.loads(str(engine.pollTerminal()))
    except Exception as e:
        _running = False
        _stop_requested = False
        _append_locked("note", f"[Terminal backend poll failed: {type(e).__name__}: {e}]")
        return
    output = str(state.get("output") or "")
    if output:
        _append_out_locked(_clean(output))
    cwd = str(state.get("cwd") or "")
    if cwd:
        _cwd = cwd
    if not bool(state.get("running")):
        _running = False
        stopped, _stop_requested = _stop_requested, False
        if stopped:
            _append_locked("note", "[stopped]")
        elif state.get("timed_out"):
            _append_locked("note", "[timed out]")
        else:
            try:
                code = int(state.get("exit") if state.get("exit") is not None else 0)
            except (TypeError, ValueError):
                code = -1
            if code != 0:
                _append_locked("note", f"[exit {code}]")


def _exec_now(command) -> dict:
    global _running, _stop_requested, _cmd_out, _cmd_cut
    text = "" if command is None else str(command)
    if text.endswith("\r\n"):
        text = text[:-2]
    elif text.endswith("\n"):
        text = text[:-1]
    if not text.strip():
        return {"ok": False, "error": "empty command"}
    with _lock:
        if _running:
            return {"ok": False, "error": "a command is still running"}
        engine = _engine()
        if engine is None:
            return {"ok": False, "error": "Terminal backend is not available"}
        cwd = _cwd_now(engine)
        try:
            started = bool(engine.beginTerminal(text, cwd, 600_000))
        except Exception as e:
            return {"ok": False, "error": f"{type(e).__name__}: {e}"}
        if not started:
            return {"ok": False, "error": _not_running_error(engine)}
        # A refused command was never executed; do not leave a false cmd transcript row.
        _append_locked("cmd", text)
        _running = True
        _stop_requested = False
        _cmd_out = 0
        _cmd_cut = False
    return {"ok": True}


def _stop_now() -> dict:
    global _running, _stop_requested
    with _lock:
        if not _running:
            return {"ok": False}
        _stop_requested = True
        engine = _engine()
        if engine is not None:
            with suppress(Exception):
                engine.cancelTerminal()
    deadline = time.monotonic() + _STOP_WAIT
    while time.monotonic() < deadline:
        with _lock:
            if not _running:
                break
            _drain_locked()
            if not _running:
                break
        time.sleep(0.03)
    with _lock:
        if _running:
            _running = False
            _stop_requested = False
            _append_locked("note", "[stopped]")
    return {"ok": True}


def _input_now(text) -> dict:
    payload = "" if text is None else str(text)
    shown = payload[:-1] if payload.endswith("\n") else payload
    with _lock:
        if not _running:
            return {"ok": False, "error": "nothing is running"}
        engine = _engine()
        if engine is None:
            return {"ok": False, "error": "Terminal backend is not available"}
        try:
            sent = bool(engine.inputTerminal(payload + "\n"))
        except Exception as e:
            return {"ok": False, "error": f"{type(e).__name__}: {e}"}
        if not sent:
            return {"ok": False, "error": "the command's input is closed"}
        _append_locked("in", shown)
        return {"ok": True}


def _reset_now() -> dict:
    global _cwd
    with _lock:
        running = _running
    if running:
        _stop_now()
    with _lock:
        engine = _engine()
        _cwd = _workspace(engine) if engine is not None else "/root/workspace"
        _append_locked("note", "[new session]")
        return {"ok": True, "cwd": _cwd}


def _clear_now() -> dict:
    global _chars
    with _lock:
        _entries.clear()
        _chars = 0
        return {"ok": True, "seq": _seq}


def _poll_now(since) -> dict:
    try:
        cursor = int(str(since or 0))
    except (TypeError, ValueError):
        cursor = 0
    with _lock:
        if _running:
            _drain_locked()
        engine = _engine()
        return {"running": _running, "cwd": _cwd_now(engine), "seq": _seq,
                "entries": [entry for entry in _entries if entry["i"] > cursor]}


def term_exec(command) -> str:
    """Start a command in the Alpine engine; JSON {"ok": true} or {"ok": false, "error": "..."}."""
    try:
        return json.dumps(_exec_now(command))
    except Exception as e:
        return json.dumps({"ok": False, "error": f"{type(e).__name__}: {e}"})


def term_input(text) -> str:
    """Type a line into the running command; JSON {"ok": true} or {"ok": false, "error": "..."}."""
    try:
        return json.dumps(_input_now(text))
    except Exception as e:
        return json.dumps({"ok": False, "error": f"{type(e).__name__}: {e}"})


def term_stop() -> str:
    """Stop the running command through the engine; JSON {"ok": bool}."""
    try:
        return json.dumps(_stop_now())
    except Exception:
        return json.dumps({"ok": False})


def term_reset() -> str:
    """Stop what runs, return to the Alpine workspace and note a new session."""
    try:
        return json.dumps(_reset_now())
    except Exception as e:
        return json.dumps({"ok": False, "cwd": "", "error": f"{type(e).__name__}: {e}"})


def term_clear() -> str:
    """Empty the transcript, keeping a running command and the entry numbers."""
    try:
        return json.dumps(_clear_now())
    except Exception as e:
        return json.dumps({"ok": False, "seq": 0, "error": f"{type(e).__name__}: {e}"})


def term_poll(since=0) -> str:
    """The state and the transcript entries newer than `since`."""
    try:
        return json.dumps(_poll_now(since))
    except Exception:
        return json.dumps({"running": False, "cwd": "", "seq": 0, "entries": []})
