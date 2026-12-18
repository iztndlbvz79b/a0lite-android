"""Session header: version, working directory, where the config comes from, context files and skills."""

import sys
from pathlib import Path

import core
from core import config, paths, ui
from core.extensions import Call, after, extensible

from . import context, skills


def short(path: Path) -> str:
    """Path with the home directory as `~`."""
    home = Path.home()
    return f"~/{path.relative_to(home)}".rstrip("/.") if path.is_relative_to(home) else str(path)


UNTRUSTED = "Directory not trusted, run /trust to allow"


@extensible
def name(root: Path) -> str:
    """A config root as the header shows it: `~` for the global one, the folder the user's own one is for, or the path of one in a project."""
    mirror = paths.HOME / "config"
    if root == paths.personal():
        return "~"
    return short(Path("/", *root.parent.relative_to(mirror).parts) if root.is_relative_to(mirror) else root)


def shown(full: bool = False) -> list[Path]:
    """The config roots from the furthest to the closest, which has the last word; `full` with the installation. The one settings are saved to is among them, also while it is not created yet."""
    saved = config.closest()
    roots = [root for root in reversed(paths.roots()) if full or root != paths.ROOT]
    return roots + [saved] * (saved not in roots)


@extensible
def hierarchy(full: bool = False) -> list[str]:
    """A row for each config root with what A0 Lite does there: all are read, one is written to. `full` gives paths in place of names."""
    saved = config.closest()
    return [f"{root if full else name(root)} " + ui.paint("(read-write)" if root == saved else "(read)", "muted") for root in shown(full)]


@extensible
def version() -> str:
    """The version of this A0 Lite."""
    return core.VERSION


@extensible
def rows() -> dict[str, str]:
    """What the header says under the name, by label, each value in its colors. Extensions add theirs to the result."""
    saved, roots = config.closest(), shown()  # the config root settings are saved to is in bold
    files = [short(file) for file in reversed(context.files())]
    own = paths.personal(Path.cwd()).is_dir() or (Path.cwd() / ".a0lite").is_dir()
    hint = "" if own else "\n" + ui.paint("Run /init to give this folder a custom config", "muted")
    builtin = sum(skill.path.is_relative_to(paths.ROOT) for skill in skills.skills.values())
    return {
        "CWD": ui.paint(short(Path.cwd()), "muted") + ("" if all(map(paths.trust, paths.projects())) else "\n" + ui.paint("▲ ", "warning") + ui.paint(UNTRUSTED, "muted")),
        "Configs": ui.paint(", ", "muted").join(ui.paint(name(root), *(("primary", True) if root == saved else ("muted",))) for root in roots) + hint,
        "Context": ui.paint(", ".join(files) or "none", "muted"),
        "Skills": ui.paint(f"{builtin} built-in, {len(skills.skills) - builtin} custom", "muted"),
    }


@after("core.kernel.start")
def header(call: Call) -> None:
    if not sys.stdin.isatty():
        return
    ui.write()
    ui.write(ui.paint("ΛGENT ZERO", "highlight", bold=True) + ui.paint(" lite", "highlight") + ui.paint(f" v{version()}", "muted"))
    for label, value in rows().items():
        ui.write(ui.paint(f"{label}: ", "primary") + value)
    ui.write(ui.paint("Run /info for more information", "muted"))
