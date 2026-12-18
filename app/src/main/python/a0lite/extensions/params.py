"""Request parameters: what a provider and each of its models are sent with every request, and `/params` to set them."""

import json
import re

from core import config, ui
from core.commands import command
from core.extensions import Call, after

from . import agent, llm

USAGE = "A parameter is set as <path>=<value>, such as temperature=0.7"


def sent(body: dict) -> dict:
    """A body without what is set to null, which takes back a value of a config further away, and without an object that leaves empty."""
    found = {key: sent(value) if isinstance(value, dict) else value for key, value in body.items() if value is not None}
    return {key: value for key, value in found.items() if value != {}}


@after("extensions.llm.current")
def merged(call: Call) -> None:
    """The current provider's body with that of the current model merged over it."""
    if not call.exception:
        provider, model = call.result
        own = config.load()["providers"][provider.name].get("models", {}).get(model, {}).get("body", {})
        provider.body = sent(config.merge(provider.body, own))


def keys(path: str) -> list[str]:
    """The config keys a path names: a full one from `providers/`, any other inside the body of the current model.

    A model id may hold slashes itself, so it ends where `/body/` begins.
    """
    if not path.startswith("providers/"):
        provider, model = llm.current()
        return ["providers", provider.name, "models", model, "body", *path.split("/")]
    head, found, rest = path.partition("/body/")
    name, _, model = head.removeprefix("providers/").partition("/models/")
    if not (found and name and rest):
        raise ValueError("A full path is providers/<name>/body/<parameter> or providers/<name>/models/<id>/body/<parameter>")
    return ["providers", name, *(["models", model] if model else []), "body", *rest.split("/")]


@command("params", "Parameters sent with every request: params, or params <path>=<value> ...")
def params(args: str) -> None:
    for pair in re.split(r"\s+(?=[^\s=]+=)", args.strip()) if args else []:  # a value may hold spaces
        path, equals, value = pair.partition("=")
        if not (path and equals):
            raise ValueError(USAGE)
        try:
            value = json.loads(value) if value else None  # nothing behind the `=` takes the parameter back
        except ValueError:
            pass  # a plain text
        for key in reversed(keys(path)):
            value = {key: value}
        config.save(value)
    result = json.dumps(llm.current()[0].body, indent=2)
    agent.note(f"/params {args}", result) if args else ui.write(result)
