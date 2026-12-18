"""Android: the user interface is the app's views instead of a terminal.

Replaces reading and writing before any other extension sees them, so nothing tries to
draw boxes or set terminal modes: everything degrades to plain text in the app's views.
`fcntl` does not exist here, and the session socket machinery stays off: the app runs
a0lite in one process, and nothing outside it attaches to a session.
"""

from contextlib import nullcontext
import asyncio
import os
import stat
import tempfile
from pathlib import Path

from a0lite_android import bridge
from core import paths
from core.extensions import wrap

_OPEN = object()  # a dialog nobody completed yet
MENU_ROWS = 20  # rows of a choice menu shown at once, as the terminal does


@wrap("core.ui.write", order=-100)
def android_write(call, proceed) -> None:
    """Send what ui.write would have printed to the app's output view."""
    args, kwargs = call.args, call.kwargs
    text = args[0] if len(args) > 0 else kwargs.get("text", "")
    error = args[1] if len(args) > 1 else kwargs.get("error", False)
    end = args[2] if len(args) > 2 else kwargs.get("end", "\n")
    bridge.write(f"{text}{end}", error)


@wrap("core.ui.read", order=-100)
async def android_read(call, proceed) -> str:
    """Wait for the next line typed into the app."""
    return await bridge.read_async()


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
            await bridge.read_async()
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
            prompt += "\n(what you type is shown on screen, this is a debug build)"
        bridge.write(prompt + "\n")
        answer = await bridge.read_async()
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
