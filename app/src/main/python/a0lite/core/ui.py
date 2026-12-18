"""User interface: the only way text comes in and goes out. Core is plain stdin/stdout."""

import asyncio
import os
import re
import stat
import sys

from core.extensions import extensible

terminal = sys.stdout  # the real terminal, for what must not be recorded as scrollback: boxes, bars, control codes
MARK = re.compile(r"\x1b_(\w*)\x1b\\")  # a mark in output: a name in an application command, which a terminal ignores
CUT = "\x1b_\x1b\\"  # the mark without a name, inside a line: what is before it is cut to the window, what is behind it is kept
marked = False  # whether whoever takes the output lays it out: marks are written only then
midline = False  # whether the output ends inside a line
COLORS = {  # SGR codes by role, shared by all extensions
    "primary": "39",  # main text
    "highlight": "38;2;180;190;254",
    "muted": "2",  # secondary text
    "success": "38;2;166;227;161",  # the green of the palette
    "error": "38;2;243;139;168",  # its red
    "warning": "33",  # what the user should look at, and nothing has failed
    "red": "38;2;243;139;168",  # a palette of pastels, for telling the parts of something apart
    "orange": "38;2;250;179;135",
    "yellow": "38;2;249;226;175",
    "green": "38;2;166;227;161",
    "blue": "38;2;137;180;250",
    "purple": "38;2;203;166;247",
    "rule": "38;2;88;91;112",  # a line: a gray of its own, as dimmed glyphs that touch show lighter spots
    "userbg": "48;2;52;57;70",  # background of what the user types, a blue gray
    "bar": "48;5;243",  # a cell filled with a muted gray: terminals do not dim a reversed cell
}


@extensible
def number(count: int) -> str:
    """A count in at most three places before the suffix, rounded half up."""
    if count < 1000:
        return str(count)
    for power, unit in enumerate("KMBTQ", 1):
        scale = 1000 ** power
        whole = (count + scale // 2) // scale
        tenths = (10 * count + scale // 2) // scale
        if tenths < 100:
            return f"{tenths / 10:.1f}{unit}"
        if whole < 1000:
            return f"{whole}{unit}"
    return f"{count:.0e}"


@extensible
def paint(text: str, color: str, bold: bool = False) -> str:
    """Text in a color from COLORS, or in the SGR codes given in place of a name, plain when stdout is not a terminal."""
    if not sys.stdout.isatty():
        return text
    return f"\x1b[{'1;' * bold}{COLORS.get(color, color)}m{text}\x1b[0m"


@extensible
def write(text: str = "", error: bool = False, end: str = "\n", mark: str = "") -> None:
    """Show text to the user; `end=""` continues the line, for text that arrives in pieces.

    `mark` names how the whole text is laid out, as `md` for markdown. It goes out in one piece and on lines of its own.
    Where nobody lays output out, the text is written as it is, without marks.
    """
    global midline
    stream = sys.stderr if error else sys.stdout
    if not marked:
        text, mark = MARK.sub("", str(text)), ""
    if mark and midline:
        stream.write("\n")
    stream.write(f"\x1b_{mark}\x1b\\" * bool(mark) + f"{text}{end}")
    stream.flush()
    midline = not f"{text}{end}".endswith("\n")


@extensible
def fail(error: Exception) -> None:
    """Tell the user that what they asked for failed: `Error: <message>`."""
    write(f"Error: {error}", error=True)


@extensible
def clear() -> None:
    """Clear the screen and its scrollback."""
    terminal.write("\x1b[2J\x1b[3J\x1b[H")


async def readline() -> bytes:
    """Keep the loop responsive without reading past a line: a restart inherits the rest."""
    raw = sys.stdin.buffer.raw
    fd = raw.fileno()
    mode = os.fstat(fd).st_mode
    if not (stat.S_ISFIFO(mode) or stat.S_ISSOCK(mode)):
        return raw.readline()
    loop, ready = asyncio.get_running_loop(), asyncio.Event()
    line = bytearray()
    blocking = os.get_blocking(fd)
    while True:
        os.set_blocking(fd, False)
        try:
            while (byte := raw.read(1)) is not None:
                line.extend(byte)
                if not byte or byte == b"\n":
                    return bytes(line)
        finally:
            os.set_blocking(fd, blocking)

        loop.add_reader(fd, ready.set)
        try:
            await ready.wait()
            ready.clear()
        finally:
            loop.remove_reader(fd)


@extensible
async def read() -> str | None:
    """Next user input, None at end of input."""
    if sys.stdin is sys.__stdin__ and not sys.stdin.isatty():
        line = (await readline()).decode(sys.stdin.encoding, sys.stdin.errors)
    else:
        line = sys.stdin.readline()
    return line.removesuffix("\n").removesuffix("\r") if line else None
