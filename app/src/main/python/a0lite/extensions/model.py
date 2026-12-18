"""`/provider` and `/model`: choose who serves the model and which one, in dialogs or by name."""

import asyncio
import os
import sys
import traceback

from core import config, ui
from core.commands import command
from core.extensions import Call, after, extensible

from . import agent, llm
from .input import Box, asking, draw, run
from .statusline import Item

LABELS = {"url": "API URL", "key": "API key"}  # what the provider dialog calls a field; any other by its name
PLACES = {"first": -1, "last": 1}  # the group of the provider list a `placement` stands for
TYPED = "Not listed, use as typed"  # the description of the id as typed in the model dialog


def choice(label: str, choices: list[tuple[str, str]], current: str | None, groups: dict[str, int] = {}) -> Box:
    """A dialog over choices in alphabetical order, group by group where some have one, that opens with the current one highlighted."""
    choices = sorted(choices, key=lambda entry: (groups.get(entry[0], 0), entry[0].lower()))
    texts = [text for text, _ in choices]
    return Box(label=label, choices=choices, pick=texts.index(current) if current in texts else None)


async def enter(provider: llm.Provider, field: str) -> bool:
    """Ask for one field of a provider; False when left. A `$NAME` value is a secret, kept in `.env`; any other is edited and saved."""
    value, label = getattr(provider, field), f"{LABELS.get(field, field)} for {provider.title}"
    if not value.startswith("$"):
        answer = await run(Box(value, label=label, cursor=len(value)))
        if answer is not None:
            config.save({"providers": {provider.name: {field: answer.strip()}}})
        return answer is not None
    variable, answer = value[1:], "change"
    if os.environ.get(variable):
        choices = [("use", "Keep the value that is set"), ("change", "Enter another value")]
        answer = await run(Box(label=f"{variable} is set", choices=choices))
    if answer == "change":
        answer = await run(Box(label=label, secret=True))
        if answer is not None:  # nothing entered is no key, for a provider that needs none
            config.set_env(variable, answer.strip())
    return answer is not None


@extensible
async def choose_provider() -> str | None:
    """Ask for a provider, listed by title, then for the fields it asks for and its API key; the provider's name, or None when left."""
    known = llm.providers()
    names = {p.title: p.name for p in known.values()}
    choices = [(p.title, p.description or p.url) for p in known.values()]
    current = known.get(config.load().get("provider", ""))
    groups = {p.title: PLACES.get(p.placement, 0) for p in known.values()}
    if not (title := await run(choice("Provider", choices, current and current.title, groups))):
        return None
    provider = known[names[title]]
    for field in [*provider.ask, *(["key"] if provider.key.startswith("$") else [])]:
        if not await enter(provider, field):
            return None
    return provider.name


@extensible
async def choose_model(provider: llm.Provider) -> str | None:
    """Ask for one of the provider's models; its id, or None when left."""
    box = Box(label=f"Model from {provider.title}", choices=[], note="Loading models...", _extras={"model.typed": True})

    async def fill() -> None:  # the dialog is open while the list is fetched
        try:
            found = choice("", [(id, "") for id in await llm.models(provider)], config.load().get("model"))
            box.choices, box.pick = found.choices, (None if box.text else found.pick)  # what was typed meanwhile has its own first match
            box.note = "" if found.choices else "No models were listed. You can type a model id and press Enter."
        except Exception as e:
            box.note = f"Could not load models: {type(e).__name__}: {e}"
            print(f"[a0lite-android] model list of {provider.name} failed\n{traceback.format_exc()}", file=sys.stderr)
        draw(box)

    filling = asyncio.create_task(fill())
    try:
        return await run(box)
    finally:
        filling.cancel()


@after("extensions.input.completions")
def typed(call: Call) -> None:
    """The model dialog also offers the id as typed: a provider may serve a model it does not list."""
    box, id = call.args[0], call.args[0].text.strip()
    if box._extras.get("model.typed") and id and id not in (text for text, _ in box.choices):
        call.result = [*call.result, (id, TYPED)]


@command("provider", "Choose the provider: provider, or provider <name>")
async def provider(args: str) -> None:
    if not args and not asking():
        return ui.write(config.load().get("provider", "No provider is set"))
    agent.idle()
    if not (name := args or await choose_provider()):
        return None
    if name not in (known := llm.providers()):
        raise LookupError(f"Unknown provider: {name}")
    if name != config.load().get("provider"):
        config.save({"provider": name, "model": ""})  # the model belonged to the other provider
    config.save({"providers": {name: {"key": known[name].key}}})
    agent.note(f"/provider {name}", f"Provider changed to {name}")
    return await model("") if asking() else None


@command("model", "Choose the model: model, or model <id>")
async def model(args: str) -> None:
    if not args and not asking():
        return ui.write(config.load().get("model") or "No model is set")
    if not (current := llm.providers().get(config.load().get("provider", ""))):
        if not args and asking():
            return await provider("")  # which goes on to the model
        raise RuntimeError("No provider is set. Run /provider to choose one.")
    if not (id := args or await choose_model(current)):
        return None
    config.save({"model": id})
    agent.note(f"/model {id}", f"Model changed to {id}")


@after("extensions.statusline.items", order=-4)
def item(call: Call) -> None:
    model = config.load().get("model", "").rpartition("/")[2]
    call.result["model"] = Item(model and "✻ " + model, "Model")
