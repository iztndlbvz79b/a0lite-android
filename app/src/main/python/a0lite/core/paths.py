"""Where A0 Lite lives and which config roots apply to the current directory."""

import json
import os
import shutil
import sys
from pathlib import Path

from core.extensions import extensible

ROOT = Path(__file__).resolve().parent.parent  # the installation: the folder of core and the bundled extensions
HOME = Path(os.environ.get("A0LITE_HOME") or Path.home() / ".a0lite").absolute()  # the installation and chats, and in `config` all config that is the user's own; A0LITE_HOME names another, for an instance of its own


def launcher() -> str:
    """How a shell reaches this installation: `a0` or `a0lite` when that name leads here, else the full call."""
    entry = str(ROOT / "__main__.py")
    for name in ("a0", "a0lite"):
        if path := shutil.which(name):
            with open(path, errors="ignore") as file:
                text = file.read(4096)  # our launcher is a short script that names the entry point: as a file, or as pip wrote it
                if entry in text or (Path(path).parent == Path(sys.executable).parent and "a0lite.__main__" in text):
                    return name
    return f"{sys.executable} {entry}"


COMMAND = launcher()  # what to print wherever the user is told to run something


def personal(folder: Path = Path("/")) -> Path:
    """The user's own config root for a folder, `~/.a0lite/config/<the folder's path>/.a0lite`; without a folder the global one."""
    return HOME / "config" / folder.relative_to(folder.anchor) / ".a0lite"


def projects(cwd: Path | None = None) -> list[Path]:
    """Folders from CWD upwards that bring instructions, config or shared skills, closest first."""
    cwd, home = cwd or Path.cwd(), Path.home()
    return [
        d for d in (cwd, *cwd.parents)
        if (d / "AGENTS.md").is_file()
        or (d / ".a0lite" != HOME and (d / ".a0lite").is_dir())
        or (d != home and (d / ".agents/skills").is_dir())
    ]


def trust(project: Path) -> bool | None:
    """Whether the user trusts what a project folder brings, None when not asked yet. `~/.a0lite/trust.json` says so by path."""
    try:
        return json.loads((HOME / "trust.json").read_text(encoding="utf-8")).get(str(project))
    except (OSError, ValueError):
        return None


@extensible
def set_trust(project: Path, trusted: bool) -> None:
    """Keep the user's answer about a project folder in `~/.a0lite/trust.json`, where the folder cannot write it itself."""
    from core import config  # here, as it is built on this module

    file = HOME / "trust.json"
    with config.locked():
        known = config.read(file)
        known[str(project)] = trusted
        config.write(file, json.dumps(known, indent=2) + "\n")


def roots(cwd: Path | None = None, *, skills: bool = False) -> list[Path]:
    """Config roots, closest first. Only skill discovery includes .agents after .a0lite at each level."""
    cwd, home = cwd or Path.cwd(), Path.home()
    trusted = {d for d in projects(cwd) if trust(d)}
    found = []
    for d in (cwd, *cwd.parents):
        found.append(personal(d))
        if d in trusted:
            if d / ".a0lite" != HOME:
                found.append(d / ".a0lite")
            if skills and d != home:
                found.append(d / ".agents")
    if skills:
        found.append(home / ".agents")
    return [root for root in (*found, ROOT) if root.is_dir()]
