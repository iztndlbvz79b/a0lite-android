"""Android: the user interface is the app's views instead of a terminal.

Replaces reading and writing before any other extension sees them, so nothing tries to
draw boxes or set terminal modes: everything degrades to plain text in the app's views.
`fcntl` does not exist here, and the session socket machinery stays off: the app runs
a0lite in one process, and nothing outside it attaches to a session.
"""

from contextlib import nullcontext
import os
import stat
import tempfile
from pathlib import Path

from a0lite_android import bridge
from core import paths
from core.extensions import wrap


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
