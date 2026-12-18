"""Tips: a tip under the line of a running answer, a new one every few seconds, and `/tips`, which lists them all."""

import textwrap
import time

from core import paths, plugins, ui
from core.commands import command
from core.extensions import Call, after, extensible

from extensions import progress

EVERY = 10  # seconds a tip is shown
found: list[str] | None = None  # the tips, once they were read


@extensible
def tips() -> list[str]:
    """All tips: the lines of `tips.txt` in every config root and in every plugin that is on, each once.
    Read at first use and kept."""
    global found
    if found is None:
        places = [*paths.roots(), *(plugin.path for plugin in plugins.loaded)]
        files = [file for place in places if (file := place / "tips.txt").is_file()]
        lines = [" ".join(line.split()) for file in files for line in file.read_text(encoding="utf-8").splitlines()]
        found = list(dict.fromkeys(filter(None, lines)))
    return found


@after("extensions.progress.rows")
def under(call: Call) -> None:
    """The tip of this moment under what a running answer shows, on two rows at most. It is not written to the scrollback."""
    if not call.exception and call.result and (known := tips()):
        tip = known[int(time.time() / EVERY) % len(known)]
        lines = textwrap.wrap(f"Tip: {tip}", max(1, progress.width() - 3))[:2]
        call.result += [ui.paint(lead + line, "muted") for lead, line in zip((" └ ", "   "), lines)]


@command("tips", "List all tips")
def show(args: str = "") -> None:
    ui.write("\n".join(tips()) or "No tips")
