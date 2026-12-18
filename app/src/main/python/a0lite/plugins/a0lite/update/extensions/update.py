"""Updates: a newer A0 Lite is looked for in the background of a session, announced above the input box, and installed by its own installer."""

import asyncio
import contextlib
import json
import os
import shutil
import site
import subprocess
import sys
import tempfile
import tomllib
import urllib.request
from importlib import metadata
from pathlib import Path

import core
from core import config, paths, ui
from core.commands import command
from core.extensions import Call, after, extensible
from extensions import chat, commands, plugins
from extensions import input as box

REPO = "https://github.com/agent0ai/a0lite"
RAW = "https://raw.githubusercontent.com/agent0ai/a0lite"
PYPI = "https://pypi.org/pypi/a0lite/json"
MODES = {"on": "A start looks for an update and says when there is one", "off": "A start does not look for updates"}
OPTIONS = {"check": "Look for an update, install nothing", "-y": "Install an update without asking", **MODES}
UPDATE, LATER = "Update", "Not now"
USAGE = "update [-y | check | on | off]"

box.KEYS["\x1b[19~"] = "f8"
notice = ""  # what is shown above the input box, until F8
looking: asyncio.Task | None = None  # the look of this process


@extensible
def kind() -> str:
    """How this A0 Lite was installed: `script` by install.sh, `pypi` into a Python environment; empty for a checkout."""
    if paths.ROOT.parent == paths.HOME / "app":
        return "script"
    return "pypi" if paths.ROOT.parent.name in ("site-packages", "dist-packages") else ""


@extensible
def mode() -> str:
    """Whether a start looks for updates, one of MODES: `update` in the config, `off` for a checkout, which git updates."""
    return "off" if not kind() or config.load().get("update") == "off" else "on"


def get(url: str) -> bytes:
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "a0lite"}), timeout=30) as response:
        return response.read()


@extensible
def latest() -> dict:
    """The newest release: its `version`, and a `notice` for the user when updating to it needs one; blocks."""
    if kind() == "pypi":
        return {"version": json.loads(get(PYPI))["info"]["version"]}
    return json.loads(get(f"{REPO}/releases/latest/download/release.json"))


def newer(found: dict) -> bool:
    return plugins.satisfies(found["version"], ">" + core.VERSION)


def title(found: dict) -> str:
    return f"A0 Lite update available: v{core.VERSION} -> v{found['version']}"


@extensible
def package_install(version: str) -> None:
    """Upgrade the running Python installation with its installer. Blocks."""
    package = f"a0lite=={version}"
    prefix = Path(sys.prefix)
    env = os.environ.copy()
    dist = metadata.distribution("a0lite")
    if Path(dist.locate_file("a0lite")).resolve() != paths.ROOT:
        raise RuntimeError("Package metadata belongs to another installation")
    installer = (dist.read_text("INSTALLER") or "").strip()
    receipt = prefix / "uv-receipt.toml"
    if receipt.is_file():
        entries = tomllib.loads(receipt.read_text())["tool"]["entrypoints"]
        env["UV_TOOL_BIN_DIR"] = str(Path(entries[0]["install-path"]).parent)
        env["UV_TOOL_DIR"] = str(prefix.parent)
        args = ["uv", "tool", "upgrade", package]
    elif (prefix / "pipx_metadata.json").is_file():
        env["PIPX_HOME"] = str(prefix.parent.parent)
        # pipx also passes pip arguments to its shared environment. Constrain, never add a requirement.
        with tempfile.NamedTemporaryFile("w") as constraint:
            constraint.write(package)
            constraint.flush()
            return run_package(["pipx", "upgrade", prefix.name, f"--pip-args=--constraint={constraint.name}"], env, version)
    elif installer == "uv":
        args = ["uv", "pip", "install", "--python", sys.executable, package]
    elif installer == "pip":
        args = [sys.executable, "-P", "-m", "pip", "install", "--no-input", package]
        if paths.ROOT.parent == Path(site.getusersitepackages()).resolve():
            args.append("--user")
    else:
        raise RuntimeError("Unknown installer")
    run_package(args, env, version)


def run_package(args: list[str], env: dict, version: str) -> None:
    ran = subprocess.run(args, env=env, stdin=subprocess.DEVNULL, capture_output=True, text=True)
    if ran.returncode:
        raise RuntimeError((ran.stdout + ran.stderr).strip())
    check = [sys.executable, "-P", "-c", "from a0lite.core import VERSION; print(VERSION)"]
    if subprocess.check_output(check, text=True, stderr=subprocess.STDOUT).strip() != version:
        raise RuntimeError(f"Expected A0 Lite v{version} after the update")


@extensible
async def install(version: str) -> None:
    """Run the installer of that release, which puts it in place of this installation and keeps its environment."""
    if kind() == "pypi":
        try:
            return await asyncio.to_thread(package_install, version)
        except Exception as error:
            raise RuntimeError(
                f"The update failed: {error}\n"
                "Use the original installer: pip install -U a0lite, uv pip install -U a0lite, "
                "uv tool upgrade a0lite, or pipx upgrade a0lite"
            ) from error
    script = await asyncio.to_thread(get, f"{RAW}/v{version}/install.sh")
    path = f"{paths.HOME / 'bin'}{os.pathsep}{os.environ.get('PATH', '')}"  # where the installer put uv
    env = {**os.environ, "A0LITE_VERSION": version, "A0LITE_HOME": str(paths.HOME), "PATH": path}
    if launcher := shutil.which(paths.COMMAND):  # the launcher is written again where it is
        env["A0LITE_BIN"] = os.path.dirname(launcher)
    ran = await asyncio.to_thread(subprocess.run, ["sh", "-s"], input=script, env=env, capture_output=True)
    if ran.returncode:
        raise RuntimeError(f"The update failed:\n{(ran.stdout + ran.stderr).decode(errors='replace').strip()}")


@extensible
async def update(found: dict) -> None:
    """Install this release and start it in place of this session."""
    ui.write(f"Updating to v{found['version']}...")
    await install(found["version"])
    ui.write(f"A0 Lite v{found['version']} is installed")
    if chat.meta:  # in a session
        commands.reload("")


async def check() -> None:
    """Look for a newer release while the session runs, and say so above the input box. A look that fails says nothing: there may be no network."""
    global notice
    with contextlib.suppress(Exception):
        found = await asyncio.to_thread(latest)
        if newer(found):
            mark = ui.paint("▲", f"22;{ui.COLORS['warning']}")  # 22: not dimmed, as the row it stands in is
            notice = mark + box.paint("hint", f" Update available: v{core.VERSION} -> v{found['version']}, run /update (F8 dismiss)")
            box.refresh()


@after("core.kernel.start")
def started(call: Call) -> None:
    """The first start of a session looks for an update in the background."""
    global looking
    if mode() != "off" and box.asking() and not looking:
        looking = asyncio.create_task(check())


@after("extensions.input.notes")
def noted(call: Call) -> None:
    call.result += [notice] * bool(notice)


@box.on("f8")
def dismiss(target: box.Box, key: str) -> bool:
    """F8 takes the notice away. The key goes on to whoever else listens to it."""
    global notice
    notice = ""
    return False


@command("update", "Update A0 Lite, or set whether a start looks for updates", options=OPTIONS)
async def manage(args: str) -> None:
    if args in MODES:
        config.save({"update": args})
        return ui.write(f"Looking for updates at a start: {args}")
    if args not in ("", "-y", "check"):
        raise ValueError(f"Usage: {USAGE}")
    if not kind():
        raise RuntimeError("This A0 Lite runs from a checkout: update it with git")
    ui.write("Checking for updates...")
    found = await asyncio.to_thread(latest)
    if not newer(found):
        return ui.write(f"A0 Lite v{core.VERSION} is up to date")
    ui.write("\n".join(filter(None, [title(found), found.get("notice")])))
    if args == "check" or not (args or box.asking()):
        return ui.write(f"Install it with: {paths.COMMAND} update -y")
    if args or await box.run(box.Box(label="Update now?", choices=[(UPDATE, ""), (LATER, "")])) == UPDATE:
        await update(found)
