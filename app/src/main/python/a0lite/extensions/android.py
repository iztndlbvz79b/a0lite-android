"""Android: the user interface is the app's views instead of a terminal.

Replaces reading and writing before any other extension sees them, so nothing tries to
draw boxes or set terminal modes: everything degrades to plain text in the app's views.
`fcntl` does not exist here, and the session socket machinery stays off: the app runs
a0lite in one process, and nothing outside it attaches to a session.
"""

from contextlib import nullcontext, suppress
import asyncio
import codecs
import json
import os
import re
import shlex
import shutil
import signal
import stat
import subprocess
import tempfile
import threading
import time
from pathlib import Path

from a0lite_android import bridge
from core import paths, ui
from core.extensions import after, before, wrap

_OPEN = object()  # a dialog nobody completed yet
MENU_ROWS = 20  # rows of a choice menu shown at once, as the terminal does
# Compare completed calls, including short open/read cycles. Keep only hashes.
_recent_actions = []
_repeat_stop = "Repeated without progress. Stop repeating this action and try another approach."


@after("extensions.agent.turn")
def reset_repeats(call):
    _recent_actions.clear()


def _action_key(call):
    tool, args = call.args
    return (tool.name, hash(re.sub(r'g\d+:e', 'g:e', json.dumps(args, sort_keys=True, default=str))))


def _blocked_action():
    for width in range(1, len(_recent_actions) // 3 + 1):
        if _recent_actions[-3 * width:] == _recent_actions[-width:] * 3:
            return _recent_actions[-width][0]


@before("extensions.tools.invoke")
def prevent_repeat(call):
    from .tools import Result
    if _blocked_action() == _action_key(call):
        call.result = Result(_repeat_stop, False)


@after("extensions.tools.invoke")
def detect_repeat(call):
    from .tools import Result
    key = _action_key(call)
    text = getattr(call.result, 'text', call.result)
    if text == _repeat_stop:
        return
    if key[0] in ('browser_scroll', 'browser_key', 'browser_drag', 'browser_screenshot'):
        reset_repeats(call)
        return
    output = re.sub(r'g\d+:e|generation="\d+"', '', str(text))
    _recent_actions.append((key, hash(output)))
    del _recent_actions[:-12]
    if _blocked_action():
        bridge.note('Loop stopped. Trying another approach.')
        call.result = Result(_repeat_stop, False)



_loop: asyncio.AbstractEventLoop | None = None  # the session's loop, for the app's other threads
_terminal_fallback_noted = False


def _terminal_engine():
    """Return the Java TerminalEngine when the Android bridge is present."""
    try:
        from java import jclass
        return jclass("ai.agentzero.a0lite.TerminalEngine").active()
    except Exception:
        return None


class _EngineShell:
    """Persistent shell facade backed by TerminalEngine's proot command bridge."""

    def __init__(self, engine):
        self.engine = engine
        self.raw = self.pending = self.text = ""
        self.busy, self.status, self.code = False, "0", None
        self.turn = asyncio.Lock()
        self.started = True
        self.background = False
        self.command, self.since = "", 0.0
        self.cwd = "/root/workspace"
        self._closed = False

    def process_alive(self) -> bool:
        try:
            return bool(self.engine.agentRunning())
        except Exception:
            return False

    def absorb(self) -> bool:
        try:
            state = json.loads(str(self.engine.pollAgent()))
        except Exception as exc:
            self.raw += f"[Terminal bridge failed: {type(exc).__name__}: {exc}]\n"
            state = {"running": False, "exit": 127, "cwd": self.cwd}
        output = str(state.get("output") or "")
        if output:
            self.raw += output
        self.cwd = str(state.get("cwd") or self.cwd)
        if self.busy and not bool(state.get("running")):
            self.code = int(state.get("exit") if state.get("exit") is not None else -1)
            self.status = str(self.code)
            self.busy = False
        came, self.raw = self.raw, ""
        *lines, self.pending = (self.pending + came).split("\n")
        from extensions import tools, terminal

        self.text = terminal.shorten(self.text + "".join(terminal.clean(line) + "\n" for line in lines))
        if len(self.pending) > tools.LIMIT:
            self.pending = terminal.shorten(self.pending)
        return bool(came)

    def run(self, command: str) -> None:
        self.command = command
        if not self.engine.beginAgent(command, self.cwd, 600_000):
            try:
                reason = str(self.engine.readinessReason() or "unknown")
            except Exception as exc:
                reason = "bridge error: " + type(exc).__name__ + ": " + str(exc)
            self.raw += "Terminal not ready (" + reason + ")\n"

    def send(self, text: str) -> None:
        try:
            self.engine.inputAgent(text)
        except Exception:
            pass

    def exited(self) -> int | None:
        self.absorb()
        return self.code if self.code is not None and not self.busy else None

    def close(self) -> None:
        self._closed = True
        try:
            self.engine.closeAgent()
        except Exception:
            pass


@before("core.kernel.run", order=99)  # anything that runs, runs on the loop the session lives on
def _keep_loop(call) -> None:
    global _loop
    _loop = asyncio.get_running_loop()


def schedule_on_loop(fn) -> bool:
    """Run fn on the session's loop, between its tasks: never while the agent reads state.

    The app's tabs work on their own Java threads; state the agent iterates (the skills,
    say) may only be changed here, where a change cannot land mid-iteration.
    """
    loop = _loop
    if loop is None or loop.is_closed():
        return False
    try:
        loop.call_soon_threadsafe(fn)
        return True
    except RuntimeError:  # the loop is closing: nothing iterates anymore
        return False


_STEP = "\u2b22"  # the hexagon a tool call row begins with: what progress writes when a call ends
_STATUS = ("\u2714", "\u25a0", "\u25b2", "\u2016")  # how a response ended: Done, Interrupted, Failed, Paused

# a tool-call row may carry a parallel-call bracket in front of the hexagon: a backspace
# and a box-drawing glyph (progress.bracket), possibly painted (plain when not a tty)
_ROW_LEAD = re.compile(r"^(?:\x1b\[[0-9;]*m|\x08|[│┌└─\s])*")


def _is_call_row(line: str) -> bool:
    """Whether a printed line is a tool-call row: only the hexagon, after the bracket lead.

    The visible content must START with the hexagon - a message that merely contains it
    (mid-text) is not affected, the same condition the old startswith check had."""
    return _ROW_LEAD.sub("", line).startswith(_STEP)


@wrap("core.ui.write", order=-100)
def android_write(call, proceed) -> None:
    """Send what ui.write would have printed to the app's output view, as what it is.

    A reply arrives as markdown and is rendered by the app; a tool call is collapsed to
    one line the user can expand; a status line is quieter; everything else is plain.
    """
    args, kwargs = call.args, call.kwargs
    text = str(args[0]) if len(args) > 0 else str(kwargs.get("text", ""))
    error = args[1] if len(args) > 1 else kwargs.get("error", False)
    end = args[2] if len(args) > 2 else kwargs.get("end", "\n")
    mark = args[3] if len(args) > 3 else kwargs.get("mark", "")
    if not text.strip():
        bridge.write(text, error)  # empty lines keep the spacing of the terminal layout
        return
    if mark == "md":  # a piece of the reply, as the markdown it was written as
        bridge.write_md(text)
        return
    if any(_is_call_row(line) for line in text.splitlines()):
        return  # a tool-call row: the app draws the call as a card from the tool events instead
    if text.lstrip().startswith(_STATUS):  # how the response ended
        bridge.write_status(text)
        return
    bridge.write(f"{text}{end}", error)


@wrap("core.ui.read", order=-100)
async def android_read(call, proceed) -> str:
    """Wait for the next line typed into the app, and echo it once as the user's own line."""
    line = await bridge.read_async()
    bridge.echo(line)
    return line


@wrap("extensions.input.asking", order=-100)
def android_asking(call, proceed) -> bool:
    """The app can always be asked: its dialogs become plain text in the views."""
    return True


@wrap("extensions.input.draw", order=-100)
def android_draw(call, proceed) -> None:
    """The app renders boxes itself as text; drawing needs a terminal that does not exist here."""
    from extensions.input import on_terminal

    if on_terminal():
        proceed()


@wrap("extensions.input.run", order=-100)
async def android_run(call, proceed) -> str | None:
    """A dialog as plain text: the label, any choices numbered, then a line from the app.

    The menu is rendered on every turn, so a dialog whose choices are still loading (such as
    /model) shows its note first and its list as soon as it arrives. A line given to a dialog
    with an `on_key` goes to it first, as the terminal would: what it takes keeps the dialog
    open, what it leaves is matched against the choices, or, where the dialog says so, used as
    typed. An empty line leaves.
    """
    from extensions.input import on_terminal

    (box,) = call.args
    if on_terminal():  # a real terminal keeps its own drawing
        return await proceed()
    box.finished = asyncio.get_running_loop().create_future()  # another task may complete the dialog

    def taken():
        """The result when the dialog was completed by someone else, such as a sign-in; else the sentinel."""
        if box.finished.done():
            return box.finished.result()
        return _OPEN

    if box.keys_only:  # a dialog that takes any key: its label alone, any line as Enter
        bridge.write((box.label or "Press any key") + "\n")
        while True:
            line = await bridge.read_async()
            bridge.echo(line)
            if (result := taken()) is not _OPEN:
                return result
            if box.on_key:
                box.on_key(box, "enter")
            if box.done:
                return box.result

    if box.choices is None:  # a plain question
        prompt = box.label or "Input:"
        if box.text:
            prompt += f" [currently: {box.text}]"
        if box.secret:
            prompt += "\n(what you type is hidden here and in reports)"
        bridge.write(prompt + "\n")
        answer = await bridge.read_async()
        bridge.echo(answer, masked=bool(box.secret))
        if (result := taken()) is not _OPEN:
            return result
        if box.text and not answer.strip():
            return box.text  # empty keeps what was there
        return answer.strip() or None  # empty on a fresh input is a cancel

    typed_ok = box._extras.get("model.typed")  # the model dialog also takes an id not listed
    words: list[str] = []  # the filter: every word must appear in the entry, so lists of hundreds stay browsable
    pending: int | None = None  # the one filtered match, waiting for its confirmation
    reader = None  # one pending read at a time; created lazily so no line is ever eaten

    def matches_for() -> list[int]:
        """The indexes in the full list whose text carries every filter word, case-insensitively."""
        return [i for i, (text, _) in enumerate(box.choices) if all(w in text.lower() for w in words)]

    try:
        while True:
            if pending is not None:  # one match found: confirm before it selects
                text, desc = box.choices[pending]
                rows = [f"Exactly 1 match for '{' '.join(words)}':",
                        f"  {text}" + (f" - {desc}" if desc else ""),
                        "Press Enter or y to select it, anything else to refine the filter, 'cancel' to leave:"]
            else:
                matches = matches_for()
                rows = [box.label] if box.label else []
                numbered = matches[:MENU_ROWS]
                rows += [f"  {n}) {box.choices[i][0]}" + (f" - {box.choices[i][1]}" if box.choices[i][1] else "")
                         for n, i in enumerate(numbered, 1)]
                if len(matches) > MENU_ROWS:
                    rows.append(f"  ... and {len(matches) - MENU_ROWS} more: type words to narrow it down")
                if words and not matches:
                    rows.append(f"No matches for '{' '.join(words)}'."
                                + (" Force an exact id with =<id>, or" if typed_ok else "")
                                + " Type 'all' to reset (empty to cancel):")
                elif words:
                    rows.append(f"{len(matches)} matches for '{' '.join(words)}'."
                                " Type a number, refine the filter, or type 'all' to reset (empty to cancel):")
                elif not box.choices and box.note:
                    rows.append(box.note)
                if not words:
                    rows.append("Type a number, filter words, an id, or =<id> (empty to cancel):" if typed_ok
                                else "Type a number, filter words, or a name (empty to cancel):")
            bridge.write("\n".join(rows) + "\n")
            shown = (list(box.choices), box.note)
            while True:  # a line, or the dialog changing underneath (the list lands)
                if reader is None:
                    reader = asyncio.ensure_future(bridge.read_async())
                await asyncio.wait({reader}, timeout=0.25)
                if (result := taken()) is not _OPEN:
                    return result
                if reader.done() or (list(box.choices), box.note) != shown:
                    break
            if not reader.done():
                pending = None  # the fetch landed: the list changed, a confirmation is stale
                continue  # show it again, still waiting for a line
            answer = reader.result().strip()
            reader = None
            bridge.echo(answer, masked=bool(box.secret))  # one echo per line the dialog took
            if pending is not None:
                if not answer or answer.lower() in ("y", "yes"):
                    box.pick = pending
                    if box.on_key and box.on_key(box, "enter"):
                        pending = None
                        continue  # the dialog took the pick, such as a plugin toggled, and stays open
                    return box.choices[pending][0]
                if answer.lower() == "cancel":
                    return None
                pending = None  # anything else is tried as a fresh command, and refines the filter
            if not answer:
                return None
            if box.on_key and box.on_key(box, answer):
                continue  # the dialog took it, such as left/right, and stays open
            if answer.startswith("=") and len(answer) > 1:
                return answer[1:].strip()  # an exact id or name, forced past the list
            if answer.lower() == "all":
                words.clear()
                continue
            full = None  # the index in the full list of what the answer names
            if answer.isdecimal():
                n = int(answer)
                pool = matches_for() if words else list(range(len(box.choices)))
                if 1 <= n <= len(pool):
                    full = pool[n - 1]  # the numbers on screen number the filtered list
            else:
                for i, (text, _) in enumerate(box.choices):
                    if answer.lower() == text.lower():
                        full = i
                        break
                if full is None:  # not a listed name: the words refine the filter
                    words[:] = dict.fromkeys(words + answer.lower().split()).keys()
                    found = matches_for()
                    if len(found) == 1:
                        pending = found[0]
                    continue
            if full is None:
                limit = len(matches_for()) if words else len(box.choices)
                bridge.write(f"Pick a number between 1 and {limit}.\n", error=True)
                continue
            box.pick = full
            if box.on_key and box.on_key(box, "enter"):
                continue  # the dialog took the pick, such as a plugin toggled, and stays open
            return box.choices[full][0]
    finally:
        if reader is not None and not reader.done():
            reader.cancel()  # the bridge keeps a line sent meanwhile for the next read


@wrap("core.config.locked", order=-100)
def android_locked(call, proceed) -> nullcontext:
    """Serialize shared edits without fcntl: the app runs a0lite in one process."""
    paths.HOME.mkdir(parents=True, exist_ok=True)
    return nullcontext()


@wrap("extensions.session.folder", order=-100)
def android_folder(call, proceed) -> Path:
    """Session sockets live in the app's private temp directory: /tmp does not exist here."""
    path = Path(tempfile.gettempdir()) / "a0lite-android"
    path.mkdir(mode=0o700, exist_ok=True)
    info = path.lstat()
    if not stat.S_ISDIR(info.st_mode):
        raise PermissionError(f"Unsafe session directory: {path}")
    if os.name == "posix" and (info.st_uid != os.geteuid() or info.st_mode & 0o077):
        raise PermissionError(f"Unsafe session directory: {path}")
    return path


def _no_claim(id: str, *, check: bool = False) -> None:
    """The app is one process: no other session can hold a chat, and no shell attaches to one."""


import extensions.session as _session

_session.claim = _no_claim

from core import extensions as _ext

_start_hooks = _ext._after.get("core.kernel.start", [])
_ext._after["core.kernel.start"] = [
    entry for entry in _start_hooks if getattr(entry[1], "__name__", "") != "serve"
]  # nothing outside the app ever attaches to a session, so serving is skipped


# --- The terminal tool on a device without pseudo-terminals -------------------------------------
#
# An Android app cannot open /dev/ptmx, so `pty.fork()` dies with "out of pty devices" and
# every terminal session would fail at once. One probe decides at the first session: with a
# working pty the Shell of the terminal extension runs as upstream; without one, a session
# runs each command as its own `sh -c` process through pipes, which returns output, answers
# and exit codes but no terminal features. Timeouts stay the terminal extension's business:
# control comes back after the same 30s/240s as with a pty, and the session (and any command
# still in it) is ended with reset=true.

MAX_PROCESSES = 4  # terminal sessions that may hold a process at once: each holds pipes and a child
MAX_SESSIONS = 16  # sessions kept at all: older finished ones are dropped beyond this

_PTY: tuple[bool, str] | None = None  # whether a pseudo-terminal opens here, and if not, the real error


def _pts_facts() -> str:
    """One line of pty diagnostics: /dev/ptmx, how many /dev/pts entries, how many open fds."""
    try:
        ptmx = "yes" if os.path.exists("/dev/ptmx") else "no"
    except Exception:
        ptmx = "?"
    try:
        pts = len(os.listdir("/dev/pts")) if os.path.isdir("/dev/pts") else -1
    except Exception:
        pts = -1
    try:
        fds = len(os.listdir("/proc/self/fd"))
    except Exception:
        fds = -1
    return f"/dev/ptmx: {ptmx}, /dev/pts entries: {pts}, open fds: {fds}"


def _debug_log(message: str) -> None:
    """Low-level pty/fd diagnostics to logcat (tag a0lite-pty): never shown in the chat."""
    try:
        from android.util import Log  # Chaquopy's Java bridge

        Log.d("a0lite-pty", message)
    except Exception:
        pass  # a host bench without Android: the log line is simply dropped


def _pty() -> tuple[bool, str]:
    """Probe once, cached: what Shell needs (pty, termios, a pty device) or why it is missing.

    os.openpty is called directly on purpose: pty.openpty catches its real error and re-raises
    a generic "out of pty devices", which hides the actual cause (SELinux, a missing /dev/ptmx).
    """
    global _PTY
    if _PTY is None:
        try:
            import termios  # noqa: F401  imported for the probe: Shell needs it too
        except Exception as e:  # no termios: the pty Shell cannot work here at all
            _PTY = (False, f"termios unavailable: {type(e).__name__}: {e}")
            return _PTY
        try:
            master, slave = os.openpty()  # the real call: its errno is the truth
            os.close(master)
            os.close(slave)
            _PTY = (True, "")
        except Exception as e:
            errno = getattr(e, "errno", None)
            _PTY = (False, f"{type(e).__name__}: {e}" + (f" (errno {errno})" if errno is not None else ""))
        _debug_log(f"pty probe: {_PTY[1] or 'ok'}; {_pts_facts()}")
    return _PTY


def _load(shell) -> bool:
    """Whether a session holds a real process right now: a live shell, or a running command."""
    if shell.exited() is not None:
        return False
    probe = getattr(shell, "process_alive", None)
    return probe() if probe else True


@wrap("extensions.terminal.create_shell", order=-100)
def android_shell(call, proceed):
    """A session on a shell that works here: the pty one, or pipes when the device has no pty.

    Sessions whose shell or command died are reaped first, so descriptors never pile up;
    past a small cap of live processes a new session is refused with the reason.
    """
    from extensions import terminal

    engine = _terminal_engine()
    if engine is not None:
        try:
            if bool(engine.backendSelected()):
                engine.refreshState()
                if bool(engine.isReady()):
                    return _EngineShell(engine)
                global _terminal_fallback_noted
                if not _terminal_fallback_noted:
                    reason = str(engine.readinessReason() or "unknown")
                    bridge.note("Terminal not ready (" + reason + "), using the sandbox. Set up Terminal, then Retry the command.")
                    _terminal_fallback_noted = True
        except Exception as exc:
            if not _terminal_fallback_noted:
                bridge.note("Terminal not ready (bridge error: " + type(exc).__name__ + ": " + str(exc) + "), using the sandbox. Set up Terminal, then Retry the command.")
                _terminal_fallback_noted = True

    for number, shell in list(terminal.shells.items()):  # a shell that is gone only holds its number
        if shell.exited() is not None:
            shell.close()
            del terminal.shells[number]
    while len(terminal.shells) > MAX_SESSIONS:  # finished sessions beyond the cap make room, oldest first
        numbers = sorted(n for n, s in terminal.shells.items() if not _load(s))
        if not numbers:
            break
        terminal.shells.pop(numbers[0]).close()
    if sum(_load(s) for s in terminal.shells.values()) >= MAX_PROCESSES:
        raise RuntimeError(f"All {MAX_PROCESSES} terminal sessions hold a running command: wait for one, "
                           "or end one with terminal reset=true (session picks the number)")
    ok, why = _pty()
    if ok:
        try:
            return proceed()
        except Exception as e:  # the pty opened but the shell did not start: pipes still do
            return _PipeShell(f"{type(e).__name__}: {e}")
    return _PipeShell(why)


def _argv(command: str) -> list[str]:
    """What runs one command: the system shell where it lives, else cmd.exe on a test bench.

    Windows is decided first: its bash (Git's, MSYS) mangles `cmd /c …` into an
    interactive cmd that prints a banner and never exits, which would hang a session.
    """
    if os.name == "nt":
        return [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/s", "/c", command]
    for sh in ("/system/bin/sh", shutil.which("bash"), shutil.which("sh")):
        if sh and os.path.exists(sh):
            return [sh, "-c", command]
    return ["/bin/sh", "-c", command]


_RAW_CAP = 200_000  # characters of unread output kept: past that the middle is dropped, the tail kept


def _kill_tree(proc) -> None:
    """End a command and everything it started: an orphaned child keeps the pipes open,
    and a session whose pipes never close can never report itself done."""
    if proc is None or proc.returncode is not None:
        return
    if os.name == "nt":
        with suppress(Exception):
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(proc.pid)],
                           capture_output=True, timeout=5)
        return
    with suppress(Exception):
        os.killpg(os.getpgid(proc.pid), signal.SIGKILL)  # the group: children die with the shell
    with suppress(Exception):
        proc.kill()  # a no-op when the group kill worked: the process is gone already


class _PipeShell:
    """A terminal session without a pty: every command is one `sh -c` process through pipes.

    It answers everything the terminal extension asks of a Shell: output arrives in `raw`
    as it is printed, `absorb` hands whole lines on, `busy` lasts until the process ended
    and its output is read, `status` carries the exit code as text, and input goes to the
    running process by `send`. One session runs its commands in turn; what runs long hands
    control back through `follow` as with a pty, and goes on in the background.
    """

    def __init__(self, reason: str) -> None:
        self.reason = reason  # why there is no pty: the real exception, shown once
        self.raw = self.pending = self.text = ""
        self.busy, self.status, self.code = False, "0", None
        self.turn = asyncio.Lock()
        self.started = True  # no first prompt to wait for
        self.background = False
        self.command, self.since = "", 0.0
        self._proc = None  # the process of the command that runs now
        self._start = self._pump = None  # its launch, and the task reading its output
        self._pump_done = True
        self._closed = False  # set by close: the session then reports itself as exited
        self.decode = codecs.getincrementaldecoder("utf-8")("replace").decode

    def process_alive(self) -> bool:
        """Whether the command of this session still runs."""
        return self._proc is not None and self._proc.returncode is None

    def absorb(self) -> bool:
        """Take in what arrived; a command whose output is all read and that has ended is done."""
        came, self.raw = self.raw, ""
        *lines, self.pending = (self.pending + came).split("\n")
        from extensions import tools, terminal

        self.text = terminal.shorten(self.text + "".join(terminal.clean(line) + "\n" for line in lines))
        if len(self.pending) > tools.LIMIT:
            self.pending = terminal.shorten(self.pending)  # keep the tail, where a question may wait
        if self.busy and self._start is not None and self._start.done() and self._pump_done:
            self.busy, self.status = False, str(self.code)  # ended: the exit code is the status
            _debug_log(f"command ended ({self.status}): {_pts_facts()}")
        elif self.busy and self._start is None and self._proc is None:
            self.busy = False  # input arrived with nothing running: there is nothing to wait for
        return bool(came)

    def run(self, command: str) -> None:
        """Start one command as its own process; its output is pumped into `raw` as it prints."""
        self._start = asyncio.ensure_future(self._launch(command))

    async def _launch(self, command: str) -> None:
        _debug_log(f"command launch: fds {_pts_facts()}")
        try:
            proc = await asyncio.create_subprocess_exec(
                *_argv(command),
                stdin=asyncio.subprocess.PIPE,
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.STDOUT,
                start_new_session=os.name != "nt",  # its own group: a stop takes the children too
            )
        except Exception as e:
            self.code, self._pump_done = 127, True
            self.text += f"[Could not run the command: {type(e).__name__}: {e}]\n"
            return
        self._proc = proc
        if self._closed:  # the session was ended while the process was being made: kill it at once
            _kill_tree(proc)
        self._pump_done = False
        self._pump = asyncio.ensure_future(self._read_out(proc))
        self._arm_deadline()

    def _arm_deadline(self) -> None:
        """End a command that runs past the hard limit (android.command_timeout, 60s default):
        nothing may hang forever, and a tool call that never returns stops the whole turn. A
        command the agent sent to the background is left alone: that is the way to run longer."""
        limit = _limits()[1]
        if limit <= 0:
            return
        armed = self._proc  # the deadline answers for THIS command, not the session's next one

        async def deadline():
            await asyncio.sleep(limit)
            proc = self._proc
            if self._closed or self.background:
                return
            if proc is None or proc is not armed or proc.returncode is not None:
                return  # this command ended already; a newer one owns the session now
            _kill_tree(proc)
            self.text += (f"\n[Stopped: this command ran longer than {int(limit)}s. "
                          "For longer work the agent uses background=true.]\n")

        asyncio.ensure_future(deadline())

    async def _read_out(self, proc) -> None:
        try:
            while True:
                chunk = await proc.stdout.read(65536)
                if not chunk:
                    break
                self.raw += self.decode(chunk)
                if len(self.raw) > _RAW_CAP:  # bound the memory of a chatty process: keep the recent tail
                    self.raw = "…[output cut]…" + self.raw[-_RAW_CAP // 2:]
        except Exception as e:
            self.raw += f"\n[Reading the command's output failed: {type(e).__name__}: {e}]\n"
        finally:
            try:
                self.code = await asyncio.wait_for(proc.wait(), 10)
            except Exception:  # a child may hold the process: end the tree, then wait once more
                _kill_tree(proc)
                try:
                    self.code = await asyncio.wait_for(proc.wait(), 5)
                except Exception:
                    self.code = -1
                    self.raw += "\n[Waiting for the command to end failed; it was stopped.]\n"
            with suppress(Exception):
                if proc.stdin:
                    proc.stdin.close()
            with suppress(Exception):
                proc.stdout.close()
            self._pump_done = True

    def send(self, text: str) -> None:
        """Type into the command that runs; there is nothing else input could go to.

        An interrupt (`\\x03`, what a cancelled turn sends) cannot be typed into a pipe:
        the command is killed instead, as Ctrl+C would have killed it.
        """
        proc = self._proc
        if text == "\x03":
            if proc is not None and proc.returncode is None:
                _kill_tree(proc)
                self.text += "[The command was stopped.]\n"
            return
        if proc is None or proc.returncode is not None or proc.stdin is None:
            self.text += "[Nothing is running to receive that: the command already ended.]\n"
            return
        try:
            proc.stdin.write(text.encode())
        except Exception as e:
            self.text += f"[Could not send that: {type(e).__name__}: {e}]\n"

    def exited(self) -> int | None:
        """The session is gone only once it is closed: a command ending does not end it."""
        if self._closed:
            return self.code if self.code is not None else 0
        return None

    def close(self) -> None:
        """End the session: the command and its children are killed, its readers are stopped."""
        self._closed = True
        proc, self._proc = self._proc, None
        if proc is not None and proc.returncode is None:
            _kill_tree(proc)
        for task in (self._start, self._pump):
            if task is not None and not task.done():
                task.cancel()


@before("extensions.tools.start")
def pty_note_before_card(call) -> None:
    """The no-pty note goes out before the first terminal card exists, so it can never be
    mistaken for that command's output or its error. After it, every command runs the same
    pipe path; no pty is attempted again (the probe is cached for the whole process)."""
    global _note_shown
    if _note_shown:
        return
    args = call.args or ()
    tool = args[1] if len(args) > 1 else ""
    if tool and tool != "terminal":  # a note only makes sense where a shell would be used
        return
    _note_shown = True
    ok, why = _pty()
    if ok:
        return  # a pseudo-terminal works here: nothing to announce
    bridge.note(f"This device has no pseudo-terminal ({why}; {_pts_facts()}): commands run through pipes, "
                "one process per command. Output, answers and exit codes work; full-screen programs "
                "and programs that read keys without Enter do not.")


_note_shown = False  # the no-pty note goes out once, before the first terminal card of the process


# --- What the model is told about this device, ahead of the conversation ------------------------

_TOOL_KEEP = 8  # tool results of the current request kept near-full: the newest ones
_TOOL_FULL_CAP = 8_000  # even a newest tool result longer than this gets its head and its tail
_TOOL_CAP = 2_000  # characters of an older tool result that stay: its head and its tail
_TOOL_DROP = 25  # tool results older than this become one line: what they said is long gone
_IMG_KEEP = 1  # user messages that carry images and stay in full on the wire: the newest one
_IMG_NOTE = "[image from earlier in this chat was here]"


@after("extensions.agent.sections")
def android_env(call) -> None:
    """A section about this device: where the user's instructions stand, which skills are
    installed, and what the terminal can do. It is in the system prompt from the first
    turn, so the model never has to search for any of it."""
    from pathlib import Path

    from extensions import skills as skills_mod

    workspace = Path.cwd()
    instructions = workspace / ".a0lite" / "AGENTS.md"
    home = os.environ.get("HOME") or str(Path.home())
    lines = ["This A0 Lite runs as an Android app.",
             f"- The workspace is {workspace}. Your file tools start here.",
             "- Your user instructions are in the <context> section above; follow them from the first message, without searching the filesystem for them.",
             f"- The instructions live in the file {instructions} — the same file the app's Instructions tab edits. When the user asks you to change their instructions, edit that exact file with the file tools (create it if missing); the change applies from their next message. Never search for it and never ask for the path."]
    # skills are listed once, in the <skills> section; repeating them here doubled every skill's tokens
    lines.append("- Installed skills, if any, are listed in the <skills> section; read a skill's SKILL.md (path there) when it is relevant.")
    lines += [f"- Skills are installed under {home}/.agents/skills, one folder per skill with a SKILL.md (front matter: name, description); disabled skills wait in {home}/.agents/skills-off. Add or edit SKILL.md files there when the user asks, and tell them to switch tabs if they want to see the change.",
              "- $A0LITE is this installation's folder, $A0LITE_SESSION the session folder.",
              "- Slash commands (/model, /provider, ...) are typed in the chat input by the user; they cannot be run from the terminal.",
              "- Loopback HTTP servers on this device are reachable from the terminal (curl http://127.0.0.1:PORT/ works); web_fetch is HTTPS-only and refuses private/local URLs by design."]
    call.result["android"] = "\n".join(lines)


def _shorten_output(content: str, age: int) -> str:
    """An old tool result as the model still needs it: the newest near-full (long ones cut
    to head and tail), older ones cut, the long-gone ones one line."""
    if age >= _TOOL_DROP and len(content) > _TOOL_CAP:
        return "…[old tool output dropped to save context]"
    cap = _TOOL_FULL_CAP if age < _TOOL_KEEP else _TOOL_CAP
    if len(content) <= cap:
        return content
    head, tail = cap * 3 // 4, cap // 4
    return (content[:head] + "\n…[old tool output cut to save context; it is kept in full in the chat history]…" + content[-tail:])


def _has_image(message: dict) -> bool:
    content = message.get("content")
    return isinstance(content, list) and any(
        isinstance(part, dict) and part.get("type") == "image_url" for part in content)


def _shorten_images(messages: list) -> bool:
    """All but the newest image-bearing user message lose their image parts on the wire:
    the pixels stay in the chat history, but an attachment must not be re-billed every turn."""
    newest = next((index for index in range(len(messages) - 1, -1, -1)
                   if messages[index].get("role") == "user" and _has_image(messages[index])), None)
    changed = False
    for index, message in enumerate(messages):
        if index == newest or message.get("role") != "user" or not _has_image(message):
            continue
        rebuilt = [{"type": "text", "text": _IMG_NOTE}
                   if isinstance(part, dict) and part.get("type") == "image_url" else part
                   for part in message["content"]]
        messages[index] = {**message, "content": rebuilt}
        changed = True
    return changed


@wrap("extensions.llm.complete", order=-100)
async def android_complete(call, proceed):
    """Send the request with old tool results and old images made small.

    The chat history keeps everything; only what goes over the wire is shortened, so
    a turn that repeats old output or carries an old attachment no longer pays for
    it every round.
    """
    args, kwargs = call.args, call.kwargs
    messages = list(args[0]) if args else list(kwargs.get("messages", []))
    total = sum(1 for message in messages if message.get("role") == "tool")
    seen = 0  # tool results so far, oldest first
    changed = False
    for index, message in enumerate(messages):
        if message.get("role") != "tool" or not isinstance(message.get("content"), str):
            continue
        age = total - 1 - seen  # 0: the newest tool result
        seen += 1
        shorter = _shorten_output(message["content"], age)
        if shorter != message["content"]:
            messages[index] = {**message, "content": shorter}
            changed = True
    if _apply_images(messages):  # the images the app staged for this turn's message
        changed = True
    if _shorten_images(messages):  # only the newest image rides the wire; history keeps them all
        changed = True
    if changed:
        call.args = (messages, *args[1:])
        kwargs.pop("messages", None)
        call.kwargs = kwargs
    return await proceed()





# --- Mode: Build or Plan ------------------------------------------------------------------------

_mode = "build"  # what the agent may do: "build" edits and runs, "plan" reads and plans only


def set_mode(mode: str) -> None:
    """The app's Build/Plan toggle. Reaching the model needs no pushing: the section below
    is re-sent on the first turn whose text changed, which `agent.renew` does every turn."""
    global _mode
    _mode = "plan" if str(mode).strip().lower() == "plan" else "build"


def get_mode() -> str:
    return _mode


@after("extensions.agent.sections")
def mode_section(call) -> None:
    """Which mode the agent is in, in the system prompt of the first turn and again whenever it flips."""
    if _mode == "plan":
        call.result["mode"] = (
            "Mode: PLAN (read-only). You may research and read files via terminal commands "
            "(ls, cat, grep, find, head, tail, wc, pwd, echo, date, env, which, stat, du, df, "
            "sort, uniq, cut, tr, basename, dirname; nothing else runs). You must NOT write or edit "
            "files, install anything, or run state-changing commands: the app blocks them and returns "
            "[Plan mode: blocked ...]. Work out a numbered plan and present it, then stop and wait. "
            "Do not attempt to work around a block; the user switches to Build when the plan is agreed.")
    else:
        call.result["mode"] = ("Mode: BUILD. The user agreed to changes: you may create and edit files "
                               "and run commands as they asked.")


# What Plan mode allows, before anything runs: an ALLOWLIST of read-only commands. Every
# part of a command line (across ; | && || and newlines) must start with an allowlisted
# name, and the shapes that let one command smuggle another in are refused outright:
# redirection, command substitution, sh -c, eval, xargs, source, and find with -delete or
# -exec. This is a guard, not a sandbox: it may refuse a harmless oddity, never allow harm.
_PLAN_ALLOW = frozenset((
    "ls", "cat", "head", "tail", "grep", "find", "wc", "pwd", "echo", "date", "env",
    "which", "stat", "du", "df", "sort", "uniq", "cut", "tr", "basename", "dirname"))
_PLAN_BANNED_NAMES = frozenset((
    "sh", "bash", "ash", "eval", "xargs", "source", "tee", "exec", "nohup", "setsid",
    "awk", "sed", "perl", "python", "python3", "timeout"))
_ASSIGN = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*=")
_PLAN_FIND_WRITE = re.compile(r"-(?:delete|exec|execdir|ok|okdir|fprintf|fprint)\b", re.I)


def _plan_segments(command: str) -> list[str] | None:
    """The command split on unquoted ; | && || and newlines; None when refused outright.

    None means Plan mode rejects the line: unbalanced quotes, or one of the smuggling
    shapes — an unquoted > or < (redirection), a backtick or $( (command substitution).
    """
    segments, current, quote, i = [], [], "", 0
    while i < len(command):
        ch = command[i]
        if quote:
            current.append(ch)
            if ch == quote:
                quote = ""
            elif quote == '"' and (ch == "`" or command.startswith("$(", i)):
                return None  # real sh expands these inside double quotes too
            i += 1
            continue
        if ch in "'\"":
            quote = ch
            current.append(ch)
            i += 1
            continue
        if ch in "<>":
            return None  # redirection: `echo without redirection` is the rule
        if ch == "`" or command.startswith("$(", i):
            return None  # command substitution
        if ch in ";|&\n":
            if command[i:i + 2] in ("&&", "||"):
                i += 2
            else:
                i += 1
            segments.append("".join(current))
            current = []
            continue
        current.append(ch)
        i += 1
    if quote:
        return None
    segments.append("".join(current))
    return segments


def _plan_segment_reason(segment: str) -> str | None:
    """Why this one segment is not read-only, or None when it is."""
    try:
        tokens = [t for t in shlex.split(segment) if t]
    except ValueError:
        return "unbalanced quoting"
    while tokens and _ASSIGN.match(tokens[0]):
        tokens = tokens[1:]  # VAR=value prefixes change nothing
    if not tokens:
        return None
    if "/" in tokens[0] or "\\" in tokens[0]:
        return "path-based command names are refused"  # a planted ./cat is not cat
    name = tokens[0].rsplit("/", 1)[-1]
    if name == "env":  # `env` alone prints; `env CMD` runs CMD: CMD must be allowlisted too
        rest = tokens[1:]
        while rest and (_ASSIGN.match(rest[0]) or rest[0].startswith("-")):
            rest = rest[1:]
        if not rest:
            return None
        if "/" in rest[0] or "\\" in rest[0]:
            return "path-based command names are refused"
        name = rest[0].rsplit("/", 1)[-1]
    if name in _PLAN_BANNED_NAMES:
        return f"{name} is not read-only"
    if name not in _PLAN_ALLOW:
        return f"{name} is not on the read-only allowlist"
    if name == "find" and _PLAN_FIND_WRITE.search(segment):
        return "find with -delete/-exec is not read-only"
    return None


def _plan_allow_reason(command: str) -> str | None:
    """Why Plan mode refuses this command, or None when every part of it is read-only."""
    segments = _plan_segments(str(command or ""))
    if segments is None:
        return "redirection or command substitution is refused"
    for segment in segments:
        reason = _plan_segment_reason(segment)
        if reason:
            return reason
    if not any(segment.strip() for segment in segments):
        return "empty command"
    return None


@before("extensions.tools.invoke")
def plan_guard(call) -> None:
    """In Plan mode nothing state-changing runs: the tool call is answered with the reason instead."""
    if _mode != "plan":
        return
    from .tools import Result

    tool, arguments = call.args
    name = getattr(tool, "name", str(tool))
    if name in ("terminal", "bash"):
        command = str(arguments.get("command", ""))
        why = _plan_allow_reason(command)
        if why:
            shown = command if len(command) <= 80 else command[:80] + "…"
            call.result = Result(f"[Plan mode: blocked {shown} — {why}; switch to Build to run it.]", False)
    elif name in ("file_search", "list_dir", "web_search", "web_fetch", "tool_search"):
        pass  # read-only by construction: allowed in Plan mode
    elif name in ("text_editor", "memory"):  # only their `view` command is read-only: the tool itself blocks the rest
        pass
    else:  # the app's other tools write nothing, but Plan mode reads only
        call.result = Result(f"[Plan mode: blocked {name} — read-only mode.]", False)


# --- The thinking level: how much the model reasons ----------------------------------------------


def thinking() -> str:
    """The level of the current model, read at the provider's reasoning field: default when none is set.

    A body that still carries the legacy `reasoning.effort` / `reasoning.max_tokens`
    shape is read as before, when the configured field says nothing.
    """
    body = None
    try:
        from extensions import llm

        provider, _ = llm.current()
        body = provider.body  # the merged body: params.merged puts the model's level into it
        level = body
        for key in reasoning_field(provider):
            level = level.get(key) if isinstance(level, dict) else None
            if level is None:
                break
        if isinstance(level, str) and level:
            return level
    except Exception:
        return "default"
    found = body.get("reasoning") if isinstance(body, dict) else None  # legacy shape
    if not isinstance(found, dict):
        return "default"
    if found.get("max_tokens"):
        return "max"
    return found.get("effort") or "default"


def reasoning_param(level: str):
    """The provider-body `reasoning` value a thinking level maps to: None for default.

    Pure and host-testable: the app's host tests pin this mapping, so the parameter the
    provider is sent for each sheet row can be verified without a device. The request
    itself is built field-aware instead (`field_value`, `reasoning_field`), so a gateway
    whose level rides `reasoning_effort` and the Messages API's `output_config/effort`
    are written where the provider reads them.
    """
    level = str(level).strip().lower()
    if level not in ("default", "low", "medium", "high", "max"):
        raise ValueError(f"No thinking level '{level}'. They are: default, low, medium, high, max")
    if level == "default":
        return None  # no reasoning parameter at all: the model decides
    # `effort: max` is a value OpenRouter itself takes; effort and reasoning.max_tokens are
    # mutually exclusive, so "max" rides on effort alone, where the gateway gives it the
    # biggest share of the answer budget.
    return {"effort": "max" if level == "max" else level}


def reasoning_field(provider) -> list[str]:
    """The body path, as `/params` parts, the provider takes the thinking level at.

    The provider level decides (`providers.<name>.reasoning.field`, a "/"-separated
    path, said where the provider is defined); `reasoning_effort` is where most
    providers, gateways included, take it.
    """
    from core import config

    said = config.load()["providers"].get(provider.name, {}).get("reasoning", {})
    return str(said.get("field") or "reasoning_effort").split("/")


def field_value(level: str) -> str | None:
    """The value the reasoning field itself is sent for a thinking level: None for default.

    The field-aware counterpart of `reasoning_param`, which keeps the legacy
    body.reasoning.effort object the host tests pin: this is the bare level saved at
    whatever path the provider reads (`reasoning_effort`, `reasoning/effort`,
    `output_config/effort`), so "max" is sent as "max" and nothing else moves.
    """
    level = str(level).strip().lower()
    if level not in ("default", "low", "medium", "high", "max"):
        raise ValueError(f"No thinking level '{level}'. They are: default, low, medium, high, max")
    return None if level == "default" else level


def thinking_supported() -> str:
    """Whether the current model takes a reasoning level: yes / no / unknown.

    The Connectors-style sheet shows a dim line when it does not, but keeps the rows and
    still saves the choice. Only an explicit `reasoning.supported: false` in the provider
    config counts as a no: nothing else is knowable from here.
    """
    try:
        from core import config
        from extensions import llm

        said = config.load()["providers"].get(llm.current()[0].name, {}).get("reasoning", {})
        return "no" if said.get("supported") is False else "unknown"
    except Exception:
        return "unknown"


def set_thinking(level: str) -> str:
    """Set the level for the current model, at the provider's reasoning field; a note when the provider may not take it.

    "default" saves null at the field path, which `params.sent` takes back out of the
    request, and forgets the `body.reasoning` an older version of the app may have left
    at the provider level; any other level is saved model-level, where `/reasoning`
    keeps levels too, so `params.merged` puts it into the body every request is sent.
    A level is never written to `reasoning/effort` of a provider whose field is
    `reasoning_effort`, and the other way round.
    """
    from core import config
    from extensions import llm, params

    provider, model = llm.current()  # raises the reason when none is set: the app shows it
    value = field_value(level)  # validates the level name itself
    field = reasoning_field(provider)
    try:  # the model-level path /params keeps levels at, as the reasoning command saves them
        keys = params.keys("/".join(field))
    except Exception:  # no model set (a replay before one is chosen): the provider level still merges
        keys = ["providers", provider.name, "body", *field]
    if value is None:
        config.save(_nested(keys, None))  # null at the closer root takes the level back, as params.sent reads it
        try:  # the provider-level shape an older app version saved for the same switch
            config.forget("providers", provider.name, "body", "reasoning")
        except Exception:
            pass
        _debug_log(f"reasoning param for default: {'/'.join(field)} unset")
        return ""
    config.save(_nested(keys, value))
    # What goes out, logged so the parameter is checkable in the debug log (no secrets: a level name).
    _debug_log(f"reasoning param for {level}: field {'/'.join(field)}")
    try:  # whether the level actually landed in the body requests merge
        body = llm.current()[0].body
        for key in field:
            body = body.get(key) if isinstance(body, dict) else None
        if body != value:
            return f"The level was not saved for {provider.title or provider.name}: it may be ignored."
    except Exception:
        return f"The level was not saved for {provider.title or provider.name}: it may be ignored."
    return ""


def _nested(keys: list, value) -> dict:
    for key in reversed(keys):
        value = {key: value}
    return value


# --- A new chat: the + button and /new, /clear ----------------------------------------------------

def chat_busy() -> bool:
    """Whether a turn is being answered: the app asks before stopping one."""
    try:
        from core import kernel

        return bool(kernel.busy())
    except Exception:
        return False


def new_chat() -> None:
    """Stop a running turn, end every terminal session, archive the old conversation, open a fresh one.

    Kept are the provider, model, thinking level, mode, instructions, skills and settings; the
    old chat stays on disk (its `messages.jsonl` copied to `messages.<n>.jsonl`, its meta
    stamped `archived`), so /resume can bring it back. Runs on the session's loop."""
    def job() -> None:
        async def run():
            from core import kernel
            from extensions import agent, input as input_mod, subagent, terminal
            from extensions import chat as chat_mod

            turn = kernel.turn
            if turn is not None and not turn.done():
                subagent.cancel_all()
                turn.cancel()
                with suppress(Exception):
                    await asyncio.wait([turn], timeout=15)
            for number, shell in list(terminal.shells.items()):  # a fresh terminal: no processes or folders carry over
                with suppress(Exception):
                    shell.close()
                terminal.shells.pop(number, None)
            if agent.messages:
                with suppress(Exception):
                    chat_mod.update("archived", time.strftime("%Y-%m-%d %H:%M:%S"))
            agent.restart([])  # the old conversation is archived here, the new one starts empty
            chat_mod.new(chat_mod.identifier())
            chat_mod.events.clear()
            chat_mod.saved = False
            input_mod.box.history[:] = []
        asyncio.ensure_future(run())

    if not schedule_on_loop(job):
        raise RuntimeError("The session is not running; close and reopen the app.")


@before("core.kernel.handle")
def keep_app_commands(call) -> None:
    """Keep process-replacing commands out of Android's in-process session.

    `/clear` and `/new` have app-side handling. `/resume` uses the archive instead of
    `chat.load`/`os.execve`, which would replace the Python process and lose the app session.
    """
    first = str(call.args[0]).strip().split(" ")[0].lower() if call.args else ""
    if first in ("/clear", "/new"):
        call.result = None
        ui.write("Use the + button (or this command's app handling) to start a new chat.\n")
    elif first == "/reload":
        call.result = None
        ui.write("/reload would restart the whole process, which an app cannot do. Close and reopen the app instead.\n", True)
    elif first == "/resume":
        call.result = None
        parts = str(call.args[0]).strip().split()
        if len(parts) != 2:
            ui.write("Use the drawer to choose a saved chat, or type /resume <id>.\n")
            return
        try:
            from extensions.android_history import history_open

            result = json.loads(history_open(parts[1]))
            if result.get("ok"):
                ui.write(f"Resuming chat {parts[1]}...\n")
            else:
                ui.write("Could not resume that chat: "
                         + str(result.get("error") or "unknown error") + "\n", True)
        except Exception as e:
            ui.write(f"Could not resume that chat: {e}\n", True)


# --- What a tool call is as a card: it starts, streams, and ends -----------------------------------

_cards_live: dict[int, str] = {}  # steps whose output tail was sent last, by id(step)
_poller: asyncio.Task | None = None
_card_keys: dict = {}  # id(step) -> the card key the app knows. A plain id(step) would be
# reused by freed steps (CPython hands addresses back), so each call gets the next number.
_card_seq = iter(range(1, 1 << 62))


def _card_key(step) -> str:
    """The stable key for a step's card: `<tool>#<n>`, n counted once per call ever."""
    found = _card_keys.get(id(step))
    if found is None:
        found = f"{getattr(step, 'tool', 'tool')}#{next(_card_seq)}"
        _card_keys[id(step)] = found
    return found


@after("extensions.tools.start")
def card_start(call) -> None:
    """A call of a tool began: the app draws it as a card from now on."""
    step = call.result
    _cards_live.pop(id(step), None)
    bridge.tool_start(_card_key(step), step.tool, step.text)


@after("extensions.tools.finish")
def card_end(call) -> None:
    """A call ended: its whole output and how it went go to the card, which then settles."""
    step = call.args[0] if call.args else None
    ok = call.args[1] if len(call.args) > 1 else None
    if step is None:
        return
    key = _card_keys.pop(id(step), None)
    _cards_live.pop(id(step), None)
    if key:  # no key: no card was ever drawn for it, so there is nothing to settle
        bridge.tool_end(key, ok, step.took, step.output)


async def _poll_live() -> None:
    """While a terminal command runs, its growing output goes to the card every third of a second."""
    from extensions import progress, terminal

    while progress.steps:
        for step in list(progress.steps):
            if step.tool != "terminal":
                continue
            key = _card_keys.get(id(step))
            if key is None:  # its card_start has not run yet
                continue
            try:
                tails = [shell.text[-1500:] + getattr(shell, "pending", "")
                         for shell in terminal.shells.values() if getattr(shell, "busy", False)]
            except Exception:
                tails = []
            tail = "\n".join(tails)[-2000:]
            if tail and _cards_live.get(id(step)) != tail:
                _cards_live[id(step)] = tail
                bridge.tool_live(key, tail)
        await asyncio.sleep(0.3)


@after("extensions.progress.begin")
def poll_start(call) -> None:
    global _poller
    if _poller is None or _poller.done():
        _poller = asyncio.ensure_future(_poll_live())


@after("extensions.progress.end")
def poll_stop(call) -> None:
    global _poller
    if _poller is not None and not _poller.done():
        _poller.cancel()
    _poller = None
    _cards_live.clear()
    _card_keys.clear()


# --- What the model is thinking: shown as its own collapsible block --------------------------------

_thinking_shown = False  # a "Thinking" state is on screen: ended by the assistant's message
_reasoning_tokens = 0  # reasoning tokens of the response that is being made, as the provider counted


@after("extensions.agent.state")
def thinking_began(call) -> None:
    global _thinking_shown
    text = str(call.args[0]) if call.args else ""
    if text == "Thinking" and not _thinking_shown:
        _thinking_shown = True
        bridge.thinking_start()


@after("extensions.agent.keep")
def thinking_ended(call) -> None:
    global _thinking_shown
    message = call.args[0] if call.args else None
    for found in (message if isinstance(message, list) else [message]):
        if isinstance(found, dict) and found.get("role") == "assistant" and _thinking_shown:
            _thinking_shown = False
            reasoning = (found.get("_extras") or {}).get("llm.reasoning", "")
            bridge.thinking_end(reasoning)


@after("extensions.progress.begin")
def count_reset(call) -> None:
    global _reasoning_tokens
    _reasoning_tokens = 0


@after("extensions.agent.count")
def count_reasoning(call) -> None:
    global _reasoning_tokens
    usage = call.args[0] if call.args else {}
    details = usage.get("completion_tokens_details") or {} if isinstance(usage, dict) else {}
    _reasoning_tokens += details.get("reasoning_tokens") or 0


@after("extensions.progress.line")
def status_extras(call) -> None:
    """The status line carries the thinking level, and the reasoning tokens when the provider counted any."""
    from core import ui  # bound on every path: a conditional import left ui unbound when
    # reasoning tokens were 0 but a thinking level was set (UnboundLocalError at response end)

    line = call.result
    if not isinstance(line, str):
        return
    extras = []
    if _reasoning_tokens:
        extras.append(f"reasoning {ui.number(_reasoning_tokens)}")
    level = thinking()
    if level != "default":
        extras.append(level)
    if extras:
        call.result = line + "  " + ui.paint(" · ".join(extras), "muted")


# --- Stop: the STOP button ends the turn, its connection and its commands, now ---------------------
#
# Stop must land within about a second. Three things make that happen: the turn task is cancelled
# on the session's loop (the core keeps the reply as it stands and records the tool calls it cut
# off as interrupted, so the conversation stays consistent), every open model connection is closed
# (a thread waiting on a socket cannot be woken; closing the socket ends its wait at once), and
# the command that runs in the terminal is killed with its whole process group.

_stop_lock = threading.Lock()
_open_http: list = []  # model connections open right now, oldest first
_stop_limits: tuple[float, float] | None = None  # (model_timeout, command_timeout), seconds


def _limits() -> tuple[float, float]:
    """The hard timeouts, in seconds: one model call, one terminal command. Set in config.json as
    `"android": {"model_timeout": 120, "command_timeout": 60}`; these defaults end every wait."""
    global _stop_limits
    if _stop_limits is None:
        model, command = 120.0, 60.0
        try:
            from core import config

            own = config.load().get("android", {})
            if isinstance(own, dict):
                model = max(5.0, float(own.get("model_timeout", model)))
                command = max(5.0, float(own.get("command_timeout", command)))
        except Exception:  # unreadable config: the defaults still hold
            pass
        _stop_limits = (model, command)
    return _stop_limits


@wrap("extensions.llm.fetch", order=-60)
def cap_fetch_timeout(call, proceed):
    """Cap the socket timeout of a model connection at the model-call limit: a provider that
    takes the connection but never answers would hold its read thread for the full 600s else."""
    model, _ = _limits()
    args, kwargs = call.args, call.kwargs
    try:
        if len(args) >= 4:
            call.args = (*args[:3], min(float(args[3]), model))
        else:
            current = float(kwargs.get("timeout", 600))
            if current > model:
                kwargs["timeout"] = int(model)
                call.kwargs = kwargs
    except Exception:  # odd arguments: the call goes through as it was made
        pass
    return proceed()


@wrap("extensions.llm.fetch", order=-50)
def track_model_connection(call, proceed):
    """Remember every model connection that is open, so Stop can close it. One that ended on
    its own is dropped from the list: only what is really open is closed when Stop asks."""
    response = proceed()
    if response is not None:
        with _stop_lock:
            _open_http[:] = [r for r in _open_http if not getattr(r, "closed", True)]
            _open_http.append(response)
    return response


def _close_model_connections() -> int:
    """Close every open model connection; returns how many. This is what makes a streaming
    answer or a stuck model list end at once instead of at the next packet from the provider."""
    with _stop_lock:
        open_now = list(_open_http)
        _open_http.clear()
    closed = 0
    for response in open_now:
        try:
            if not getattr(response, "closed", True):
                response.close()
                closed += 1
        except Exception:  # a connection that refuses to close costs nothing to ignore
            pass
    return closed


def _kill_terminal_commands() -> int:
    """Kill what runs in every terminal session, the sessions themselves kept for the next message."""
    killed = 0
    try:
        from extensions import terminal

        shells = list(getattr(terminal, "shells", {}).items())
    except Exception:
        return 0
    for _, shell in shells:
        proc = getattr(shell, "_proc", None)
        if proc is not None and getattr(proc, "returncode", 1) is None:
            _kill_tree(proc)
            killed += 1
    return killed


def stop() -> str:
    """The STOP button: end the running answer now, whatever it is doing.

    Cancels the turn, closes the model connection so its read thread ends at once, and kills
    the command that runs in the terminal with its whole process group. Safe to call when
    nothing runs; a dim note says what was stopped when something was."""
    from core import kernel

    with suppress(Exception):  # browser futures settle, loading stops, and the cursor hides
        from java import jclass

        engine = jclass("ai.agentzero.a0lite.BrowserBridge").active()
        if engine is not None:
            engine.cancelAll()
    with suppress(Exception):  # a running subagent ends with the answer it belongs to
        from extensions import subagent

        schedule_on_loop(subagent.cancel_all)
    killed = _kill_terminal_commands()
    closed = _close_model_connections()
    turn = kernel.turn
    running = turn is not None and not turn.done()
    if running:
        schedule_on_loop(turn.cancel)
    parts = []
    if closed:
        parts.append(f"{closed} model connection{'s' if closed != 1 else ''} closed")
    if killed:
        parts.append(f"{killed} command{'s' if killed != 1 else ''} killed")
    if running:
        parts.append("the answer was cancelled")
    note = "Stopped" + (": " + ", ".join(parts) if parts else "")
    if running or parts:
        bridge.note(note)
    return note


@wrap("core.kernel.answer", order=-50)
async def answer_busy_signal(call, proceed):
    """Tell the app when an answer runs, so Send can be the STOP button while it does."""
    bridge.busy(True)
    try:
        return await proceed()
    finally:
        bridge.busy(False)


@wrap("core.kernel.attempt", order=-50)
async def attempt_busy_signal(call, proceed):
    """The same signal for a slash command: `/model` and its dialogs run through attempt."""
    bridge.busy(True)
    try:
        return await proceed()
    finally:
        bridge.busy(False)


@wrap("extensions.llm.complete", order=-50)
async def model_deadline(call, proceed):
    """End a model call that outlives its limit (android.model_timeout, 120s default). Stop cuts
    one sooner; this ends it even when nobody is watching. Not a retryable loss: the turn fails
    with the reason, so a silent provider cannot keep the session hanging."""
    model, _ = _limits()
    try:
        return await asyncio.wait_for(proceed(), model)
    except asyncio.TimeoutError:
        _close_model_connections()
        raise RuntimeError(
            f"the model gave no answer in {int(model)}s"
            " (raise android.model_timeout in config.json to wait longer)"
        ) from None


# --- Attachments: the images of one message, and what the workspace holds --------------------------

_staged_images: list = []  # data URLs of the images the NEXT user message carries, set by the app
_modalities_cache: dict = {}  # provider name -> {model id: (kind, value) capability probe}, kept for the session


def stage_images(urls) -> str:
    """The app hands over the images of the message it is about to send (data URLs, small:
    already downscaled and re-encoded by the app). The next model call for a user message
    turns them into image parts; later rounds send only the text, so tokens are paid once."""
    _staged_images.clear()
    import json as _json

    try:
        urls = _json.loads(urls) if isinstance(urls, str) else urls
    except Exception:
        urls = []
    for url in urls or []:
        if isinstance(url, str) and url.startswith("data:image/"):
            _staged_images.append(url)
    return str(len(_staged_images))


def _apply_images(messages: list) -> bool:
    """The staged images into the newest user message, as image parts (OpenAI shape, which
    the OpenAI-compatible providers and OpenRouter all take). One message, one turn."""
    if not _staged_images:
        return False
    urls = list(_staged_images)
    _staged_images.clear()
    for index in range(len(messages) - 1, -1, -1):
        message = messages[index]
        if message.get("role") == "user" and isinstance(message.get("content"), str):
            parts = [{"type": "text", "text": message["content"] or "(image)"}]
            parts += [{"type": "image_url", "image_url": {"url": url}} for url in urls]
            messages[index] = {**message, "content": parts}
            return True
    return False


def model_accepts_images() -> str:
    """Whether the current model takes image input, per the provider's model list: "yes",
    "no", or "unknown: <why>". The list is fetched once per provider and kept for the
    session; a model the list does not name stays unknown, and the app then warns but sends.
    Gateway entries say it with capabilities.vision (a bool), OpenRouter ones with
    architecture.input_modalities; an entry that carries neither is never read as a no."""
    try:
        from extensions import llm

        provider, model = llm.current()
    except Exception as e:
        return "unknown: " + str(e)
    try:
        known = _modalities_cache.get(provider.name)
        if known is None:
            import json as _json

            response = llm.fetch(provider, "/models", timeout=25)
            try:
                known = {}
                for entry in _json.load(response).get("data", []):
                    if not isinstance(entry, dict):
                        continue
                    caps = entry.get("capabilities")
                    arch = entry.get("architecture")
                    if isinstance(caps, dict) and isinstance(caps.get("vision"), bool):
                        known[entry.get("id", "")] = ("vision", caps["vision"])
                    elif isinstance(arch, dict) and "input_modalities" in arch:
                        known[entry.get("id", "")] = ("modalities", arch.get("input_modalities"))
                    else:  # no metadata at all: unknown, never a no
                        known[entry.get("id", "")] = (None, None)
            finally:
                with suppress(Exception):
                    response.close()
            _modalities_cache[provider.name] = known
        found = known.get(model)
        if found is None:
            return "unknown: the model is not in the provider's list"
        kind, value = found
        if kind == "vision":
            return "yes" if value else "no"
        if kind == "modalities":
            return "yes" if isinstance(value, (list, tuple)) and "image" in value else "no"
        return "unknown: the provider's list carries no metadata for the model"
    except Exception as e:
        return "unknown: " + str(e)


def workspace_files() -> str:
    """A JSON list of the files the workspace holds of its own: path relative to the
    workspace, size, mtime. The app diffs this across a turn to show what the agent created
    or changed. Config, hidden files, caches and the app's own folders are never listed.
    Walked with os.scandir (no `find` on the phone, and scandir needs no extra stat)."""
    import json as _json

    root = Path.cwd()
    skip_dirs = {".a0lite", "attachments", "node_modules", "__pycache__", ".git", ".gradle", "build"}
    skip_names = {"config.json", "crash.properties", "a0lite.log"}
    out = []

    def walk(directory: Path) -> None:
        try:
            with os.scandir(directory) as entries:
                for entry in entries:
                    name = entry.name
                    if entry.is_dir(follow_symlinks=False):
                        if name not in skip_dirs and not name.startswith("."):
                            walk(Path(entry.path))
                        continue
                    if name in skip_names or name.startswith(".") or name.endswith((".log", ".tmp", "~")):
                        continue
                    try:
                        stat_result = entry.stat(follow_symlinks=False)
                        out.append({"path": str(Path(entry.path).relative_to(root)), "size": stat_result.st_size,
                                    "mtime": stat_result.st_mtime})
                    except OSError:
                        continue
        except OSError:
            return  # unreadable folder: skip it, never crash the listing

    walk(root)
    return _json.dumps(out)


def workspace_path() -> str:
    """The session's workspace: where the agent's file tools start, and where the app copies
    the files and photos it attaches (under attachments/)."""
    return str(Path.cwd())


# --- Tools on this device: probe once per install, tell the model, never retry a miss ---------------
# The phone is a toybox shell, not a desktop: python3, lsof and friends do not exist, and
# ps/timeout/pm/am may be missing or restricted. Probe before use, cache per install, keep
# the model on an available alternative from the first try, and never rerun a known miss.


DEVICE_TOOLS = ["sh", "bash", "mksh", "ls", "cat", "grep", "find", "head", "tail", "sed", "awk", "curl", "wget",
                "tar", "unzip", "ps", "kill", "sleep", "timeout", "which", "env", "mkdir", "cp",
                "mv", "rm", "date", "pm", "am", "python3"]

_probe_cache: dict | None = None   # {"version", "available", "missing", "pty"} as cached on disk
_missing_tools: set[str] = set()   # what the phone answered "not found" for, this session

_NOT_FOUND = re.compile(r"(?:\b(?:sh|bash|toybox)\b[: ]\s*)?(\S+?): (?:not found|command not found)")


def set_app_version(version: str) -> None:
    """The app's versionName, for the probe cache's once-per-install-or-update refresh."""
    os.environ["A0LITE_VERSION"] = str(version)


def probe_device_tools() -> dict:
    """Which of the common shell tools exist here, probed from this process.

    Runs at app start, once per install or update: the result is cached as JSON in the
    app's files dir and reused while the version is unchanged. Everything is in
    try/except: "can't read /proc" and "probe failed" are valid outcomes, never crashes.
    """
    global _probe_cache
    files_dir = os.environ.get("HOME") or str(Path.cwd().parent)
    cache_file = Path(files_dir) / "device_tools.json"
    version = os.environ.get("A0LITE_VERSION", "")
    try:
        if cache_file.is_file():
            data = json.loads(cache_file.read_text() or "{}")
            if data.get("version") == version and isinstance(data.get("available"), list):
                _probe_cache = data
                _missing_tools.update(data.get("missing", []))
                return data
    except Exception:
        pass  # unreadable cache: probe again
    available, missing = [], []
    for name in DEVICE_TOOLS:
        found = bool(shutil.which(name))
        if not found:
            # An applet may exist off PATH (toybox links): settle it with a direct spawn.
            try:
                subprocess.run([name], capture_output=True, timeout=3)
                found = True  # any exit code means the binary ran
            except FileNotFoundError:
                found = False
            except Exception:
                found = False  # blocked, nonexistent or hung: count it missing
        (available if found else missing).append(name)
    data = {"version": version, "available": available, "missing": missing,
            "pty": bool(_PTY[0]) if _PTY is not None else None,
            "probed": time.strftime("%Y-%m-%dT%H:%M:%S")}
    _probe_cache = data
    _missing_tools.update(missing)
    try:
        cache_file.write_text(json.dumps(data))
    except Exception:
        pass
    _debug_log(f"device tool probe: {len(available)} available, missing: {', '.join(missing) or 'none'}")
    return data


@after("extensions.agent.sections")
def device_tools_section(call) -> None:
    """'Tools on this device' in the system prompt, from the cached probe (under ~150 tokens)."""
    probe = _probe_cache or probe_device_tools()
    available, missing = probe.get("available") or [], probe.get("missing") or []
    lines = ["Tools on this device (Android toybox; probed once at start):"]
    lines.append("Available: " + (", ".join(available) if available else "sh builtins only"))
    if missing:
        lines.append("Missing, do not call: " + ", ".join(missing))
        if "python3" in missing:
            lines.append("No python3: use sh/awk/sed or the built-in file tools.")
    if probe.get("pty") is False:
        lines.append("No PTY: commands run through pipes.")
    lines.append("No PDF/office extractor: offer plain-text files only.")
    call.result["device_tools"] = "\n".join(lines)


@before("extensions.tools.invoke")
def missing_tool_guard(call) -> None:
    """Never rerun a command this device answered 'not found' to: answer at once instead."""
    from .tools import Result

    tool, arguments = call.args
    if getattr(tool, "name", str(tool)) != "terminal":
        return
    words = str(arguments.get("command", "")).split()
    if not words:
        return
    base = words[0].rsplit("/", 1)[-1]
    if words[0] in _missing_tools or base in _missing_tools:
        call.result = Result(f"command not found: {base} (not on this device; it already failed once - use another tool or an available command)", False)


@after("extensions.tools.invoke")
def missing_tool_learn(call) -> None:
    """A terminal result saying '<name>: not found' puts the name on the session's missing list."""
    result = call.result
    text = getattr(result, "text", "") if not isinstance(result, str) else result
    if text and "not found" in text:
        for name in _NOT_FOUND.findall(text[:2000]):
            if name and name in DEVICE_TOOLS:
                _missing_tools.add(name)
                _debug_log(f"missing tool learned: {name}")


def model_line() -> str:
    """The provider and model in use, for the app's empty screen: "provider / model"."""
    try:
        from extensions import llm

        provider, model = llm.current()
        name = provider.title or provider.name
        return f"{name} / {model}" if model else name
    except Exception:
        return "No provider set: open Settings to add one"
