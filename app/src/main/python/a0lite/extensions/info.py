"""`/info`: what this A0 Lite is and what applies here, for a person to look over and for the agent to find a fault with."""

import platform
from pathlib import Path

import core
from core import config, paths, plugins, ui
from core.commands import command
from core.extensions import extensible

from . import chat, context, header, session, skills


@extensible
def info() -> dict[str, list[str]]:
    """What is shown, by label, each with its lines. Extensions add theirs to the result."""
    settings, on = config.load(), [plugin.name for plugin in plugins.loaded]
    return {
        "A0 Lite": [f"{core.VERSION}, on Python {platform.python_version()}"],
        "Installation": [str(paths.ROOT)],
        "Command": [paths.COMMAND],
        "Working directory": [str(Path.cwd())],
        "Chat": [chat.meta.get("id", "")],
        "Session socket": [str(session.listening or "")],
        "Model": [" / ".join(filter(None, (settings.get("provider"), settings.get("model"))))],
        "Configs hierarchy, the last has the last word": header.hierarchy(full=True),
        "Not trusted": [str(folder) for folder in paths.projects() if not paths.trust(folder)],
        "Context files, closest first": [str(file) for file in context.files()],
        "Plugins": [f"{p.name} {p.meta.get('version', '')}".strip() + ("" if p.name in on else "  (off)") for p in plugins.found().values()],
        "Skills": [f"{name}  {skill.path}" for name, skill in skills.skills.items()],
    }


@command("info", "Show what this A0 Lite is and what applies here: version, session, config roots, plugins, skills")
def show(args: str) -> None:
    for label, lines in info().items():
        if lines == [""] or not lines:
            continue
        ui.write(ui.paint(f"{label}: ", "primary") + (lines[0] if len(lines) == 1 else ""))
        for line in lines if len(lines) > 1 else ():
            ui.write(f"  {line}")
