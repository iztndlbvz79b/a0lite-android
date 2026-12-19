"""The Terminal page's shell: one user-facing shell session, one command at a time.

The app's Java code calls these functions from its own threads. Each command is one
`sh -c` process through pipes (like the agent's terminals on a phone without a pty),
in a session that keeps its working directory between commands: the script ends by
writing its `$?` and its `pwd` to a temp file that the reader reads back when the
process ends. Output lands in an in-memory transcript that the app polls; nothing is
pushed through the bridge, and the agent's own terminals (extensions/terminal.py) are
never touched.

Transcript entries are {"i": <number>, "k": "cmd"|"out"|"err"|"note"|"in", "t": <text>};
the numbers only grow, also across `term_clear` and trimming. Bounds: the transcript
keeps at most 4000 entries and 400_000 characters (oldest entries dropped first), and
one command's output keeps at most 200_000 characters: what comes after that is dropped
and one `[output truncated]` note marks where.
"""

import codecs
import json
import os
import re
import shlex
import shutil
import signal
import subprocess
import tempfile
import threading
import time
from collections import deque
from contextlib import suppress

CODES = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b[@-Z\\-_]|[\x00-\x08\x0b-\x0c\x0e-\x1f\x7f]")

_KEEP_CHARS = 400_000  # characters of transcript kept: the oldest entries go first
_KEEP_ENTRIES = 4000  # transcript entries kept
_CMD_CAP = 200_000  # characters of one command's output kept: the rest is dropped
_ENTRY_CAP = 200_000  # characters of one entry kept
_STOP_GRACE = 1.5  # seconds a command gets to end after Ctrl+C before it is killed
_JOIN_GRACE = 2.0  # seconds stop and reset wait for the reader to record the end

_lock = threading.RLock()
_cwd: str | None = None  # where the next command runs: the workspace until a `cd`
_proc: subprocess.Popen | None = None  # the command that runs now
_reader: threading.Thread | None = None  # the thread reading its output
_entries: deque[dict] = deque()  # the transcript, oldest first
_chars = 0  # characters held in _entries
_seq = 0  # the number of the last entry: counts on across clear and reset
_stop_requested = False  # term_stop asked: the reader notes `[stopped]`
_cmd_out = 0  # characters of the running command's output kept so far
_cmd_cut = False  # the running command's output hit _CMD_CAP, the note was added


# --- Places, text and the transcript ------------------------------------------------------------

def _workspace() -> str:
    """The session workspace: the app's own, else a workspace folder in HOME, else this process's cwd."""
    try:
        from extensions.android import workspace_path

        found = str(workspace_path() or "")
        if found:
            return found
    except Exception:
        pass
    home = os.path.join(os.environ.get("HOME", ""), "workspace")
    try:
        if home and os.path.isdir(home):
            return home
    except OSError:
        pass
    return os.getcwd()


def _cwd_now() -> str:
    """The directory the next command runs in, settled on the workspace the first time."""
    global _cwd
    if not _cwd:
        _cwd = _workspace()
    return _cwd


def _clean(text: str) -> str:
    """Terminal output as plain text: no escape sequences or control codes, and of a line that
    was redrawn with `\\r` only its last state (the same rule as extensions/terminal.clean)."""
    return "\n".join(line.rstrip("\r").rsplit("\r", 1)[-1] for line in CODES.sub("", text).split("\n"))


def _append_locked(kind: str, text: str) -> int:
    """Add an entry to the transcript (the lock is held), dropping the oldest past the bounds."""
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


def _append_out(text: str) -> None:
    """Add a command's output, up to _CMD_CAP characters in all: the rest is dropped, once noted."""
    global _cmd_out, _cmd_cut
    with _lock:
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


# --- Running one command ------------------------------------------------------------------------

def _argv(command: str, script: str) -> list[str]:
    """What runs one command: the device shell on a phone, bash on a test host, cmd.exe without one."""
    if os.name == "nt":
        bash = shutil.which("bash")
        if bash:
            return [bash, "-c", script]
        return [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/s", "/c", command]
    name = ""
    try:
        from extensions import terminal as agent_terminal

        name = str(agent_terminal.shell_name() or "")
    except Exception:
        name = ""
    found: list[str | None] = []
    if name == "sh" and os.path.exists("/system/bin/sh"):
        found.append("/system/bin/sh")
    if name:
        found.append(shutil.which(name))
    found.extend((shutil.which("bash"), shutil.which("sh")))
    if os.path.exists("/system/bin/sh"):
        found.append("/system/bin/sh")
    shell = next((path for path in found if path), "/bin/sh")
    return [shell, "-c", script]


def _script(command: str, target: str) -> str:
    """The command plus the capture of its exit code and final working directory for the next one.

    An `exit` inside the command ends the shell before the tail runs: the old directory stays.
    """
    where, path = "pwd", target
    if os.name == "nt":  # Git bash prints /c/... for pwd; pwd -W prints the Windows path
        where, path = "(pwd -W 2>/dev/null || pwd)", target.replace("\\", "/")
    return f"{command}\n__a0_rc=$?\n{where} > {shlex.quote(path)}\nexit $__a0_rc\n"


def _read_cwd(tmpfile: str, old: str) -> str:
    """The directory a command ended in, read back from its temp file; `old` when it wrote none."""
    try:
        with open(tmpfile, "r", encoding="utf-8", errors="replace") as fh:
            found = fh.read().strip()
    except OSError:
        return old
    if not found:
        return old
    candidates = [found]
    if os.name == "nt" and re.match(r"^/[A-Za-z]/", found):  # an MSYS path such as /c/Users/...
        candidates.append(found[1].upper() + ":/" + found[3:])
    for candidate in candidates:
        try:
            if os.path.isdir(candidate):
                return os.path.abspath(candidate)
        except (OSError, ValueError):
            continue
    return old


def _read_output(proc: subprocess.Popen, tmpfile: str) -> None:
    """Read a running command's output into the transcript, then record how it ended."""
    global _cwd, _proc, _reader, _stop_requested
    code = -1
    try:
        decode = codecs.getincrementaldecoder("utf-8")("replace")
        pending = ""
        fd = proc.stdout.fileno()
        while True:
            try:
                chunk = os.read(fd, 4096)
            except (OSError, ValueError):
                chunk = b""
            if not chunk:
                break
            pending += decode.decode(chunk)
            if "\n" in pending:
                *lines, pending = pending.split("\n")
                _append_out("".join(_clean(line) + "\n" for line in lines))
        pending += decode.decode(b"", True)
        if pending:
            _append_out(_clean(pending))
    except Exception as e:  # whatever happened, the end of the command is recorded below
        _append("note", f"[reading the output failed: {type(e).__name__}: {e}]")
    finally:
        try:
            code = proc.wait()
        except Exception:
            code = -1
        with suppress(Exception):
            proc.stdout.close()
        with suppress(Exception):
            if proc.stdin is not None:
                proc.stdin.close()
        new_cwd = _read_cwd(tmpfile, "")
        with suppress(OSError):
            os.unlink(tmpfile)
        with _lock:
            stopped, _stop_requested = _stop_requested, False
            if new_cwd:
                _cwd = new_cwd
            if _proc is proc:
                _proc = None
                _reader = None
                _close_job()
            if stopped:
                _append_locked("note", "[stopped]")
            elif code != 0:
                _append_locked("note", f"[exit {code}]")


# --- Stopping a command -------------------------------------------------------------------------

def _group(proc: subprocess.Popen) -> int:
    """The command's process group: the shell leads its own (start_new_session), children may outlive it."""
    try:
        return os.getpgid(proc.pid)
    except (OSError, AttributeError):
        return proc.pid


# Windows (host tests only) has no process groups to signal. Git bash's children are re-parented to
# a short-lived fork helper, out of taskkill /T's reach, so every command gets a job object of its
# own there: membership is per job, not per parent, and TerminateJobObject ends the whole tree.

_win_api: tuple | None = None
_job: tuple | None = None  # (job handle, process handle) of the command that runs on Windows


def _win_setup() -> tuple:
    """The kernel32 and ntdll calls the Windows job objects need, set up once."""
    global _win_api
    if _win_api is None:
        import ctypes
        from ctypes import wintypes

        k32 = ctypes.WinDLL("kernel32", use_last_error=True)
        ntdll = ctypes.WinDLL("ntdll")
        k32.CreateJobObjectW.restype = wintypes.HANDLE
        k32.CreateJobObjectW.argtypes = (wintypes.LPVOID, wintypes.LPCWSTR)
        k32.OpenProcess.restype = wintypes.HANDLE
        k32.OpenProcess.argtypes = (wintypes.DWORD, wintypes.BOOL, wintypes.DWORD)
        k32.AssignProcessToJobObject.restype = wintypes.BOOL
        k32.AssignProcessToJobObject.argtypes = (wintypes.HANDLE, wintypes.HANDLE)
        k32.TerminateJobObject.restype = wintypes.BOOL
        k32.TerminateJobObject.argtypes = (wintypes.HANDLE, wintypes.UINT)
        k32.CloseHandle.restype = wintypes.BOOL
        k32.CloseHandle.argtypes = (wintypes.HANDLE,)
        ntdll.NtResumeProcess.restype = ctypes.c_long
        ntdll.NtResumeProcess.argtypes = (wintypes.HANDLE,)
        _win_api = (k32, ntdll)
    return _win_api


def _spawn(argv: list[str], cwd: str, env: dict[str, str]) -> tuple[subprocess.Popen, tuple | None]:
    """Start one command: its own process group on POSIX, its own job object on Windows."""
    options = dict(stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                   cwd=cwd, env=env, bufsize=0)
    if os.name != "nt":
        return subprocess.Popen(argv, start_new_session=True, **options), None
    try:
        k32, ntdll = _win_setup()
        job = k32.CreateJobObjectW(None, None)
        proc = subprocess.Popen(argv, creationflags=0x00000004, **options)  # CREATE_SUSPENDED
        handle = k32.OpenProcess(0x1F0FFF, False, proc.pid)  # PROCESS_ALL_ACCESS
        if job and handle and k32.AssignProcessToJobObject(job, handle) and ntdll.NtResumeProcess(handle) == 0:
            return proc, (job, handle)
        with suppress(Exception):
            proc.kill()
        for close in (handle, job):
            with suppress(Exception):
                close and k32.CloseHandle(close)
    except Exception:
        pass
    return subprocess.Popen(argv, **options), None  # no job object: taskkill is all a stop has then


def _close_job() -> None:
    """Release the job object handles of the command that ended (the lock is held)."""
    global _job
    job, _job = _job, None
    if job is None:
        return
    k32 = _win_setup()[0]
    for handle in job:
        with suppress(Exception):
            k32.CloseHandle(handle)


def _kill_tree(proc: subprocess.Popen) -> None:
    """End the command and everything it started, without asking: SIGKILL to its group."""
    if os.name == "nt":
        ended = False
        with _lock:
            job = _job
        if job is not None:
            with suppress(Exception):
                ended = bool(_win_setup()[0].TerminateJobObject(job[0], 1))
        if not ended:
            with suppress(Exception):
                subprocess.run(["taskkill", "/F", "/T", "/PID", str(proc.pid)], capture_output=True, timeout=5)
        with suppress(OSError):
            proc.kill()
        return
    with suppress(OSError):
        os.killpg(_group(proc), signal.SIGKILL)
    with suppress(OSError):
        proc.kill()


def _interrupt(proc: subprocess.Popen) -> None:
    """Ctrl+C for the running command and what it started: SIGINT to its group (the job on Windows)."""
    if os.name == "nt":
        _kill_tree(proc)
        return
    with suppress(OSError):
        os.killpg(_group(proc), signal.SIGINT)
    if proc.poll() is None:
        with suppress(OSError):
            proc.send_signal(signal.SIGINT)


def _stop_now() -> dict:
    """End the running command like Ctrl+C, harder when it does not go in _STOP_GRACE: {"ok": bool}."""
    global _stop_requested
    with _lock:
        proc, reader = _proc, _reader
        if proc is None:
            return {"ok": False}
        _stop_requested = True  # the reader notes `[stopped]` when it sees the end
    _interrupt(proc)
    deadline = time.monotonic() + _STOP_GRACE
    while time.monotonic() < deadline and reader is not None and reader.is_alive():
        time.sleep(0.05)
    if reader is not None and reader.is_alive():
        _kill_tree(proc)
    if reader is not None and reader is not threading.current_thread():
        reader.join(_JOIN_GRACE)
    return {"ok": True}


# --- The six operations -------------------------------------------------------------------------

def _exec_now(command) -> dict:
    """Start one command as its own process: {"ok": true} or {"ok": false, "error": "..."}."""
    global _proc, _reader, _cwd, _stop_requested, _cmd_out, _cmd_cut, _job
    text = "" if command is None else str(command)
    if text.endswith("\r\n"):
        text = text[:-2]
    elif text.endswith("\n"):
        text = text[:-1]
    if not text.strip():
        return {"ok": False, "error": "empty command"}
    with _lock:
        if _proc is not None:
            return {"ok": False, "error": "a command is still running"}
        cwd = _cwd_now()
        if not os.path.isdir(cwd):
            cwd = _cwd = _workspace()
        _append_locked("cmd", text)
        try:
            handle, tmpfile = tempfile.mkstemp(prefix="a0term-", suffix=".cwd")
            os.close(handle)
        except OSError as e:
            _append_locked("note", f"[could not start: {type(e).__name__}: {e}]")
            return {"ok": False, "error": f"{type(e).__name__}: {e}"}
        script = _script(text, tmpfile)
        try:
            proc, job = _spawn(_argv(text, script), cwd, dict(os.environ, PWD=cwd))
        except Exception as e:
            with suppress(OSError):
                os.unlink(tmpfile)
            _append_locked("note", f"[could not start: {type(e).__name__}: {e}]")
            return {"ok": False, "error": f"{type(e).__name__}: {e}"}
        _job = job
        _proc, _stop_requested, _cmd_out, _cmd_cut = proc, False, 0, False
        reader = threading.Thread(target=_read_output, args=(proc, tmpfile), name="a0-term-reader", daemon=True)
        _reader = reader
        reader.start()
    return {"ok": True}


def _input_now(text) -> dict:
    """Type a line into the running command: {"ok": true} or {"ok": false, "error": "..."}."""
    payload = "" if text is None else str(text)
    shown = payload[:-1] if payload.endswith("\n") else payload
    with _lock:
        proc = _proc
    if proc is None:
        return {"ok": False, "error": "nothing is running"}
    error = None
    data = (payload + "\n").encode("utf-8", "replace")
    try:
        if proc.stdin is None:
            raise OSError("the command's input is closed")
        view = memoryview(data)
        while view:
            wrote = proc.stdin.write(view)
            if not wrote:
                raise OSError("the command's input is closed")
            view = view[wrote:]
    except Exception as e:
        error = f"{type(e).__name__}: {e}"
    _append("in", shown)
    return {"ok": True} if error is None else {"ok": False, "error": error}


def _reset_now() -> dict:
    """Stop what runs, go back to the workspace and note a new session; the transcript stays."""
    global _cwd
    with _lock:
        running, reader = _proc is not None, _reader
    if running:
        _stop_now()
        if reader is not None and reader is not threading.current_thread():
            reader.join(_JOIN_GRACE)
    with _lock:
        _cwd = _workspace()
        _append_locked("note", "[new session]")
        return {"ok": True, "cwd": _cwd}


def _clear_now() -> dict:
    """Empty the transcript; a running command goes on, and the entry numbers keep counting."""
    global _chars
    with _lock:
        _entries.clear()
        _chars = 0
        return {"ok": True, "seq": _seq}


def _poll_now(since) -> dict:
    """The running flag, the cwd, the last entry number and the entries newer than `since`."""
    try:
        cursor = int(str(since or 0))
    except (TypeError, ValueError):
        cursor = 0
    with _lock:
        return {"running": _proc is not None, "cwd": _cwd_now(), "seq": _seq,
                "entries": [entry for entry in _entries if entry["i"] > cursor]}


# --- What the app's Java code calls: JSON strings, never an exception ---------------------------

def term_exec(command) -> str:
    """Run a command in the user's terminal session; JSON {"ok": true} or {"ok": false, "error": "..."}."""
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
    """End the running command like Ctrl+C (SIGKILL after about 1.5 s); JSON {"ok": bool}."""
    try:
        return json.dumps(_stop_now())
    except Exception:
        return json.dumps({"ok": False})


def term_reset() -> str:
    """Stop what runs, return to the workspace and note a new session; JSON {"ok": true, "cwd": "..."}."""
    try:
        return json.dumps(_reset_now())
    except Exception as e:
        return json.dumps({"ok": False, "cwd": "", "error": f"{type(e).__name__}: {e}"})


def term_clear() -> str:
    """Empty the transcript, keeping a running command and the entry numbers; JSON {"ok": true, "seq": N}."""
    try:
        return json.dumps(_clear_now())
    except Exception as e:
        return json.dumps({"ok": False, "seq": 0, "error": f"{type(e).__name__}: {e}"})


def term_poll(since=0) -> str:
    """The state and the transcript entries newer than `since`; JSON {"running", "cwd", "seq", "entries"}."""
    try:
        return json.dumps(_poll_now(since))
    except Exception:
        return json.dumps({"running": False, "cwd": "", "seq": 0, "entries": []})
