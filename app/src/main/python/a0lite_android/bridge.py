"""Transport: text in and out of the app's views, and escape codes stripped from what goes out."""

import asyncio
import queue
import re

sink = None  # the Java object the app handed us: sink.write(text, error), sink.ready()

_lines: queue.Queue[str] = queue.Queue()  # what the user sent from the app
received = 0  # how many lines arrived this session: 0 at the end means nobody could even type
MARK = re.compile(r"\x1b_[^\x1b]*\x1b\\")  # application command marks
ESC = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")  # any other ANSI escape


def submit(line: str) -> None:
    """One line of user input, sent by the app."""
    global received
    received += 1
    _lines.put(line)


def write(text: str, error: bool = False) -> None:
    """Show text in the app's output view."""
    if sink is None:
        return
    text = ESC.sub("", MARK.sub("", str(text)))
    if text:
        sink.write(text, error)


async def read_async() -> str:
    """Next line of user input, awaited without blocking the event loop."""
    loop = asyncio.get_running_loop()
    return await loop.run_in_executor(None, _lines.get)
