"""Transport: text in and out of the app's views, and escape codes stripped from what goes out."""

import asyncio
import os
import queue
import re
import threading

sink = None  # the Java object the app handed us: sink.write(text, error), sink.ready()

_lines: queue.Queue[str] = queue.Queue()  # what the user sent from the app
received = 0  # how many lines arrived this session: 0 at the end means nobody could even type
MARK = re.compile(r"\x1b_[^\x1b]*\x1b\\")  # application command marks
ESC = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")  # any other ANSI escape
KEYS = re.compile(r"sk-[A-Za-z0-9_-]{8,}")  # provider keys of the sk-… shape
BEARER = re.compile(r"(?i)bearer[\s:]+[A-Za-z0-9._~+/=-]{8,}")  # Authorization headers
ASSIGNED = re.compile(  # any key, token or secret handed over as `name: value` or `name=value`
    r"(?i)(api[\s_-]?key|access[\s_-]?token|key|token|secret|password|authorization|credential)"
    r"s?[\s:=]+['\"]?[A-Za-z0-9._~+/=-]{8,}")
_secret_env = None  # compiled patterns for the values of *_API_KEY variables, rebuilt on change
_secret_env_sig = None  # fingerprint of those variables: a key saved later must be picked up
_exact_secrets: list[str] = []  # connector tokens: redacted as exact strings (item 20)


def _env_sig() -> int:
    """A fingerprint of this process's *_API_KEY/*TOKEN/*SECRET variables: their names and
    value lengths together. The user's provider key lands in os.environ when it is saved,
    after the first output has long been sent, so the pattern may never be built once."""
    return sum(len(name) + len(value) for name, value in os.environ.items()
               if name.upper().endswith(("API_KEY", "APIKEY", "TOKEN", "SECRET")) and value)


def redact(text: str) -> str:
    """Keys and secrets as bullets: provider keys of the sk- shape, bearer headers, any
    `key:`/`token=`-style assignment, and the values of this process's *_API_KEY variables.
    Everything shown in chat and everything reported passes through here."""
    global _secret_env, _secret_env_sig
    sig = _env_sig()
    if sig != _secret_env_sig:  # the environment changed: a key was saved, or one removed
        parts = [re.escape(value) for name, value in os.environ.items()
                 if name.upper().endswith(("API_KEY", "APIKEY", "TOKEN", "SECRET"))
                 and value and len(value) >= 8]
        _secret_env = re.compile("|".join(parts)) if parts else None
        _secret_env_sig = sig
    text = KEYS.sub("••••", text)
    text = BEARER.sub("Bearer ••••", text)
    text = ASSIGNED.sub(lambda m: m[1] + " ••••", text)
    if _secret_env is not None:
        text = _secret_env.sub("••••", text)
    for value in _exact_secrets:  # connector tokens and header values, as exact strings
        if value and len(value) >= 6 and value in text:
            text = text.replace(value, "••••")
    return text


def register_secrets(values) -> None:
    """Exact strings that must never be shown, logged or stored: connector credentials.

    The list is replaced, not grown: a deleted connector's token stops redacting nothing —
    the callers always pass the full current set."""
    fresh: list[str] = []
    seen: set[str] = set()
    for value in values or []:
        if isinstance(value, bytes):
            value = value.decode("utf-8", "replace")
        if isinstance(value, str) and len(value) >= 6 and value not in seen:
            fresh.append(value)
            seen.add(value)
    _exact_secrets[:] = fresh


def permission_request(request_id: str, connector: str, tool: str, arguments: str,
                       readonly: bool = False, approval_required: bool = False) -> None:
    """Show an Allow card; high-risk calls use the optional explicit approval flag."""
    if sink is None:
        return
    try:
        if approval_required:
            # Newer Android sink: keeps renamed GitHub connectors high-risk too.
            # Older host/test sinks retain the original five-argument call for
            # ordinary tools, so their behavior is unchanged.
            sink.permissionRequest(str(request_id), redact(str(connector)), redact(str(tool)),
                                   redact(str(arguments or "")), bool(readonly), True)
        else:
            sink.permissionRequest(str(request_id), redact(str(connector)), redact(str(tool)),
                                   redact(str(arguments or "")), bool(readonly))
    except Exception:
        pass  # no card possible: the ask times out and the call is denied


def _clean(text: str) -> str:
    return ESC.sub("", MARK.sub("", str(text)))


def write(text: str, error: bool = False) -> None:
    """Show text in the app's output view, keys and secrets taken out."""
    if sink is None:
        return
    text = _clean(text)
    if text:
        sink.write(redact(text), error)


def write_md(text: str) -> None:
    """Show a piece of the agent's reply as the markdown it is; the app renders it styled."""
    if sink is None:
        return
    text = _clean(text)
    if text.strip():
        try:
            sink.writeMd(redact(text))
        except AttributeError:
            write(text)


def write_echo(text: str) -> None:
    """A user message painted back from the archive, as its own echo line."""
    echo(text)


def clear_view() -> None:
    """Empty the app's chat view: a saved conversation is replayed into a clean view."""
    if sink is None:
        return
    try:
        sink.clearView()
    except AttributeError:
        pass  # an older sink without the method: the replay appends to what is there


def replay_done() -> None:
    """Finish an archive replay, including its single copy/retry/share action row."""
    if sink is None:
        return
    try:
        sink.replayDone()
    except AttributeError:
        pass  # host/test sinks predate the optional row


def write_tool(text: str) -> None:
    """Show a tool call as one collapsed line; the app keeps the whole text to expand it."""
    if sink is None:
        return
    text = _clean(text).strip()
    if text:
        try:
            sink.writeTool(redact(text))
        except AttributeError:
            write(text)


def write_status(text: str) -> None:
    """Show a status line, such as `Done`, quieter than the reply around it. The core's end
    marks (a check, a square, triangles) are pictographs: they become words here, and the
    app's status row carries the icon instead."""
    if sink is None:
        return
    text = _clean(text)
    # the core's end marks, as escapes so this file itself stays free of pictographs
    text = re.sub(r"\s*[\u2714\u2713\u25a0\u25b2\u25b6\u2016]\s*", " ", text).strip()
    if text.strip():
        try:
            sink.writeStatus(redact(text))
        except AttributeError:
            write(text)


def note(text: str) -> None:
    """A one-time system note (dim, its own line), never mixed into a command's output."""
    if sink is None:
        return
    text = _clean(text)
    if text.strip():
        try:
            sink.note(redact(text))
        except AttributeError:
            write(text)

_waiters: list[tuple[asyncio.Future, object]] = []  # loops waiting in read_async, with their futures
_lock = threading.Lock()  # submit runs on the app's thread, read_async on the loop's


def submit(line: str) -> None:
    """One line of user input, sent by the app."""
    global received
    received += 1
    with _lock:  # the whole claim is atomic: no line slips between queue check and waiter
        waiter = next((entry for entry in _waiters if not entry[0].done()), None)
        if waiter is not None:
            future, loop = waiter
            _waiters.remove(waiter)  # claimed by this one line: the next line cannot take it too
            try:
                loop.call_soon_threadsafe(_deliver, future, line)
                return
            except RuntimeError:  # the loop is closing: nothing waits anymore
                pass
        _lines.put(line)  # queued for the next read, in order


def _deliver(future: asyncio.Future, line: str) -> None:
    if not future.done():
        future.set_result(line)
    else:  # claimed, then the read was cancelled: keep the line for the next read
        _lines.put(line)


def echo(text: str, masked: bool = False) -> None:
    """Show what the user typed, as its own line in the accent color, at most once per line.

    `masked` shows bullets instead of the text: answers to secret prompts (API keys) are
    never displayed and never logged. Key-shaped text in an ordinary message is redacted
    too, and the app keeps the text out of crash reports either way.
    """
    if sink is None:
        return
    shown = "••••" if masked else redact(_clean(text).strip())
    if not shown:
        return
    try:
        sink.writeEcho(shown)
    except AttributeError:  # an older sink without the echo method
        write("› " + shown)


async def read_async() -> str:
    """Next line of user input, awaited without blocking the event loop.

    A read that is cancelled or abandoned leaves nothing behind: no thread stays
    blocked, and a line that arrives anyway is kept for the next read.
    """
    loop = asyncio.get_running_loop()
    with _lock:  # taking a queued line and registering as waiter is one atomic step
        try:
            return _lines.get_nowait()
        except queue.Empty:
            entry = (loop.create_future(), loop)
            _waiters.append(entry)
    try:
        return await entry[0]
    finally:
        with _lock:
            try:
                _waiters.remove(entry)
            except ValueError:
                pass  # a submit claimed and removed it already


def tool_start(id: str, tool: str, text: str) -> None:
    """A tool call began: the app draws it as a card, collapsed to its header line."""
    if sink is None:
        return
    # Browser arguments can contain typed passwords, URL query tokens, or other page
    # data. Never trust a caller (including history replay) to have sanitized them.
    if str(tool).startswith("browser_"):
        text = "Browser action"
    try:
        sink.toolStart(str(id), str(tool), redact(_clean(text)))
    except AttributeError:
        write(text)


def tool_live(id: str, tail: str) -> None:
    """The output a running terminal command has printed so far, for the open card."""
    if sink is None:
        return
    try:
        sink.toolLive(str(id), redact(_clean(tail)))
    except AttributeError:
        pass  # an older sink without cards: the output arrives with the result instead


def tool_end(id: str, ok, took: float, output: str) -> None:
    """A tool call ended: `ok` is how it went (None: it went to the background), with its output."""
    if sink is None:
        return
    try:
        sink.toolEnd(str(id), None if ok is None else bool(ok),
                     round(float(took or 0.0), 1), redact(_clean(output or "")))
    except AttributeError:
        write(output or "")


def thinking_start() -> None:
    """The model began to think: the app shows its live indicator."""
    if sink is None:
        return
    try:
        sink.thinkingStart()
    except AttributeError:
        pass


def thinking_end(reasoning: str) -> None:
    """The model's visible reasoning, as one collapsible block above its answer."""
    if sink is None:
        return
    try:
        sink.thinkingEnd(redact(_clean(reasoning or "")))
    except AttributeError:
        pass


def busy(on: bool) -> None:
    """Whether an answer or a slash command runs: the app turns Send into STOP while it does."""
    if sink is None:
        return
    try:
        sink.busy(bool(on))
    except AttributeError:  # an older sink without the stop button
        pass


def subagent_event(payload: str) -> None:
    """A subagent's card changed: `payload` is JSON with type (started/updated/finished/snapshot),
    id, task, status, summary, started, ended, turns."""
    if sink is None:
        return
    try:
        sink.subagentEvent(redact(_clean(str(payload))))
    except AttributeError:  # an older sink without subagent cards
        pass
