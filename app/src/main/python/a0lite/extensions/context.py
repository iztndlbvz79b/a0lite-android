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


_cache: dict[str, tuple[int, int, str]] = {}  # path -> (mtime_ns, size, rendered tag)

CAP = 32_000  # characters of one instructions file that reach the prompt: the start, with a note


def _capped(name: str, text: str) -> str:
    """A huge instructions file is mostly stale notes: the start carries the rules, and the
    model can read the rest with its file tools when it truly needs it."""
    if len(text) <= CAP:
        return text
    return text[:CAP] + f"\n[truncated: {name} is {len(text):,} characters; showing the first {CAP:,} — read the file with the file tools if you need more]"


@extensible
def text() -> str:
    """The AGENTS.md files as one text for the system prompt, each in a tag with its path, the closest last.

    Files are re-read only when they changed on disk: the sections run every turn, and
    re-reading every AGENTS.md from storage each time was the prompt path's main disk cost.
    """
    tags = []
    for file in reversed(files()):
        try:
            stat = file.stat()
            key = (stat.st_mtime_ns, stat.st_size)
        except OSError:
            continue
        found = _cache.get(str(file))
        if found is None or found[:2] != key:
            rendered = '<file path="' + str(file) + '">' + chr(10) + _capped(file.name, file.read_text(encoding="utf-8").strip()) + chr(10) + "</file>"
            found = (key[0], key[1], rendered)
            _cache[str(file)] = found
        tags.append(found[2])
    return (chr(10) * 2).join(tags)


@after("extensions.agent.sections")
def prompt(call: Call) -> None:
    if found := text():
        call.result["context"] = config.prompt("context").replace("{files}", found)
    else:
        call.result["context"] = "No AGENTS.md found for this workspace or its parent folders: no user instructions loaded."
