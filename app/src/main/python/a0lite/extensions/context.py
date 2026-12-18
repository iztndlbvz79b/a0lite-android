"""Context: the AGENTS.md files that apply to the working directory."""

from pathlib import Path

from core import config, paths
from core.extensions import Call, after, extensible



@extensible
def files(cwd: Path | None = None) -> list[Path]:
    """AGENTS.md files, closest first: per folder from CWD up to `/` the user's own, then of a trusted folder its `.a0lite` and itself."""
    cwd = cwd or Path.cwd()
    trusted = [d for d in paths.projects(cwd) if paths.trust(d)]
    folders = [f for d in (cwd, *cwd.parents) for f in (paths.personal(d), *((d / ".a0lite", d) if d in trusted else ()))]
    return list(dict.fromkeys(file for folder in folders if (file := folder / "AGENTS.md").is_file()))


@extensible
def text() -> str:
    """The AGENTS.md files as one text for the system prompt, each in a tag with its path, the closest last."""
    return "\n\n".join(
        f'<file path="{file}">\n{file.read_text(encoding="utf-8").strip()}\n</file>' for file in reversed(files())
    )


@after("extensions.agent.sections")
def prompt(call: Call) -> None:
    if found := text():
        call.result["context"] = config.prompt("context").replace("{files}", found)
