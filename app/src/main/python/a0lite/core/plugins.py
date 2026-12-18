"""Plugins: the `plugins/<author>/<repo>/` folders of all config roots, and which of them are turned on."""

import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from core import config, paths
from core.extensions import extensible


@dataclass
class Plugin:
    name: str  # `author/repo`, as its folder is named
    path: Path
    meta: dict  # its plugin.json: title, description, version, a0lite, dependencies, disabled
    _extras: dict[str, Any] = field(default_factory=dict)  # free space for extensions


loaded: list[Plugin] = []  # the plugins that are on, as `extensions.load` found them: fixed until the process starts again


def found() -> dict[str, Plugin]:
    """All plugins by name, in alphabetical order. Of one that several roots have, the closest root's is the plugin."""
    plugins = {}
    for folder in (d for root in reversed(paths.roots()) for d in (root / "plugins").glob("*/*") if d.is_dir()):
        file = folder / "plugin.json"
        meta = json.loads(file.read_text(encoding="utf-8")) if file.is_file() else {}
        name = f"{folder.parent.name}/{folder.name}"
        plugins[name] = Plugin(name, folder, meta)
    return dict(sorted(plugins.items()))


def enabled() -> list[Plugin]:
    """The plugins that are on: `plugins` in the config says so by name, and the plugin's own `disabled` where it does not."""
    toggles = config.load().get("plugins", {})
    if not isinstance(toggles, dict):
        raise ValueError("plugins must be a JSON object")
    return [plugin for plugin in found().values() if toggles.get(plugin.name, not plugin.meta.get("disabled"))]


@extensible
def folders(name: str) -> list[Path]:
    """The folders of this name that the loaded plugins bring, such as `skills` or `prompts`."""
    return [folder for plugin in loaded if (folder := plugin.path / name).is_dir()]
