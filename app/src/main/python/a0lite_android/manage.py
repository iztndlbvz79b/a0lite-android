"""Skills and instructions, managed from the app's tabs.

Everything here works on the folders a0lite already reads: installed skills are
`~/.agents/skills/<name>/SKILL.md` (always discovered, no trust needed), a disabled skill
sits in `~/.agents/skills-off/`, which nothing scans, and the user instructions are the
`AGENTS.md` of the user's own config for the workspace, re-read from disk on every turn.
After every change `refresh()` re-scans, so the agent sees the new state with its next
message; no restart, no vendored file is touched.
"""

import json
import os
import re
import shutil
from contextlib import suppress
from pathlib import Path


def _skill_roots() -> tuple[Path, Path]:
    """Where installed (enabled) skills live, and where disabled ones wait.

    `HOME` is read here, not at import: this module is imported by the Activity before
    the boot thread has set `HOME` to the app's files directory, and the roots must be
    the app's own folders at the moment they are used.
    """
    base = Path(os.environ.get("HOME") or Path.home()) / ".agents"
    return base / "skills", base / "skills-off"


def _find(name: str) -> tuple[Path, bool]:
    """The folder of a skill by name, and whether it is enabled. ValueError names the miss."""
    enabled, disabled = _skill_roots()
    for folder, on in ((enabled / name, True), (disabled / name, False)):
        if (folder / "SKILL.md").is_file():
            return folder, on
    raise ValueError(f"No skill named '{name}' is installed.")


def _meta(folder: Path) -> tuple[str, str]:
    """Name and description of a skill folder, as the skill extension reads them."""
    from extensions.skills import frontmatter

    meta = frontmatter((folder / "SKILL.md").read_text(encoding="utf-8"))
    return meta.get("name") or folder.name, meta.get("description", "")


def _validate(text: str) -> str:
    """The SKILL.md a new skill must have; the specific reason it does not, else the name."""
    if not text.startswith("---"):
        raise ValueError("A skill file must start with '---' front matter: a first line '---', then 'name:' and 'description:', then a closing '---'.")
    parts = text.split("---", 2)
    if len(parts) < 3:
        raise ValueError("The front matter never closes: a second '---' line is missing after name and description.")
    from extensions.skills import frontmatter

    meta = frontmatter(text)
    if not meta.get("name"):
        raise ValueError("The front matter has no 'name:' line: add 'name: <skill name>'.")
    if not meta.get("description"):
        raise ValueError("The front matter has no 'description:' line: add 'description: <what it is for>'.")
    return meta["name"]


def ensure_setup() -> None:
    """The folders skills live in, made early at boot so discovery finds them."""
    enabled, disabled = _skill_roots()
    for folder in (enabled, disabled):
        try:
            folder.mkdir(parents=True, exist_ok=True)
        except OSError:
            pass


def refresh() -> None:
    """Re-scan the skill folders now: the agent sees additions and removals with its next message.

    Discovery reads only files and runs on the calling thread; the update of the skills
    the agent iterates is scheduled on the session's loop, so it cannot land mid-turn.
    """
    try:
        from extensions import skills

        found = skills.discover()
        try:
            from extensions.android import schedule_on_loop

            if not schedule_on_loop(lambda: skills.skills.update(found)):
                skills.skills.update(found)  # no session loop: nothing iterates yet
        except ImportError:
            skills.skills.update(found)
    except Exception:
        pass  # before the extensions are up there is nothing to refresh


def listing() -> str:
    """The installed skills as JSON: name, description, and whether it is enabled."""
    enabled, disabled = _skill_roots()
    found = []
    for root, on in ((enabled, True), (disabled, False)):
        for file in sorted(root.glob("*/SKILL.md")):
            try:
                title, description = _meta(file.parent)
            except Exception as e:
                title, description = file.parent.name, f"(unreadable: {type(e).__name__}: {e})"
            found.append({"name": file.parent.name, "description": description, "enabled": on})
    return json.dumps(found)


def read(name: str) -> str:
    """The full SKILL.md of one skill."""
    folder, _ = _find(str(name))
    return (folder / "SKILL.md").read_text(encoding="utf-8")


def add(name: str, text: str) -> str:
    """Install a skill from SKILL.md text; the reason it is rejected, or the name it got."""
    text = str(text)
    skill_name = _validate(text)
    folder_name = re.sub(r"[^A-Za-z0-9._-]+", "-", str(name) or skill_name).strip("-.")
    if not folder_name:
        folder_name = re.sub(r"[^A-Za-z0-9._-]+", "-", skill_name).strip("-.")
    if not folder_name:
        raise ValueError("The skill needs a name of letters, digits, dots, dashes or underscores.")
    enabled, _ = _skill_roots()
    target = enabled / folder_name
    if target.exists():
        raise ValueError(f"A skill named '{folder_name}' is installed already: delete it first, or use another name.")
    target.mkdir(parents=True)
    (target / "SKILL.md").write_text(text, encoding="utf-8")
    refresh()
    return folder_name


def add_file(name: str, picked_path: str) -> str:
    """Install a skill from a file the user picked in the app; read here, validated like pasted text."""
    path = Path(str(picked_path))
    try:
        text = path.read_text(encoding="utf-8")
    except OSError as e:
        raise ValueError(f"The picked file could not be read: {type(e).__name__}: {e}") from None
    except UnicodeDecodeError:
        raise ValueError("The picked file is not text (or not UTF-8): a skill must be a SKILL.md text file.") from None
    return add(str(name), text)


def toggle(name: str, on: bool) -> None:
    """Move a skill between the installed and the disabled folder: nothing scans the latter."""
    folder, was_on = _find(str(name))
    enabled, disabled = _skill_roots()
    target = (enabled if on else disabled) / folder.name
    if target.exists():
        raise ValueError(f"A {'skill' if on else 'disabled skill'} named '{folder.name}' is there already: delete one of them first.")
    shutil.move(str(folder), str(target))
    refresh()


def delete(name: str) -> None:
    """Remove a skill for good, enabled or disabled."""
    folder, _ = _find(str(name))
    shutil.rmtree(folder)
    refresh()


# --- The user instructions: the workspace's own AGENTS.md ---------------------------------------

_instructions: Path | None = None
_migrated = False


def _instructions_file() -> Path:
    """Where the user instructions live: `<workspace>/.a0lite/AGENTS.md`, the documented place.

    The workspace carries its instructions itself, and the folder is marked trusted at
    boot, so the agent reads them from the system prompt's <context> section from the
    first message. The installation is untouched.
    """
    global _migrated
    file = Path.cwd() / ".a0lite" / "AGENTS.md"
    if not _migrated:
        _migrated = True
        try:  # an instructions file of an earlier build moves to the documented path
            from core import paths

            old = paths.personal(Path.cwd()) / "AGENTS.md"
            if old.is_file() and not file.exists():
                file.parent.mkdir(parents=True, exist_ok=True)
                shutil.move(str(old), str(file))
        except Exception:
            pass
    return file


def instructions_read() -> str:
    """The user instructions as they are, or '' when none are set."""
    file = _instructions_file()
    try:
        return file.read_text(encoding="utf-8")
    except OSError:
        return ""


def instructions_write(text: str) -> None:
    """Keep the user instructions; they apply with the next message, no restart."""
    file = _instructions_file()
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(str(text), encoding="utf-8")


def instructions_reset() -> None:
    """Back to no user instructions: the file is deleted, the core prompt is untouched."""
    with suppress(OSError):
        _instructions_file().unlink()


def ensure_workspace() -> None:
    """The workspace is a trusted project folder, and the terminal knows its way around.

    Runs after the installation is importable: trust and the `$A0LITE` variables come
    from a0lite itself. `.a0lite` exists so the workspace qualifies as a project, and
    AGENTS.md in it is the user's instructions, read by the agent every turn.
    """
    try:
        from core import paths

        project = Path.cwd()
        (project / ".a0lite").mkdir(parents=True, exist_ok=True)
        if paths.trust(project) is not True:
            paths.set_trust(project, True)
        os.environ.setdefault("A0LITE", str(paths.ROOT))
    except Exception:
        pass
    try:
        from extensions.session import folder

        os.environ.setdefault("A0LITE_SESSION", str(folder()))
    except Exception:
        os.environ.setdefault("A0LITE_SESSION", str(Path(os.environ.get("A0LITE_HOME", "/tmp")) / "session"))
