"""Transport: text in and out of the app's views, and escape codes stripped from what goes out."""

import asyncio
import queue
import re
import threading

sink = None  # the Java object the app handed us: sink.write(text, error), sink.ready()

_lines: queue.Queue[str] = queue.Queue()  # what the user sent from the app
received = 0  # how many lines arrived this session: 0 at the end means nobody could even type
MARK = re.compile(r"\x1b_[^\x1b]*\x1b\\")  # application command marks
ESC = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")  # any other ANSI escape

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


def write(text: str, error: bool = False) -> None:
    """Show text in the app's output view."""
    if sink is None:
        return
    text = ESC.sub("", MARK.sub("", str(text)))
    if text:
        sink.write(text, error)


def echo(text: str, masked: bool = False) -> None:
    """Show what the user typed, as its own line in the accent color, at most once per line.

    `masked` shows bullets instead of the text: answers to secret prompts (API keys) are
    never displayed and never logged. The app keeps the text out of crash reports either way.
    """
    if sink is None:
        return
    shown = "••••" if masked else ESC.sub("", MARK.sub("", str(text))).strip()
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
