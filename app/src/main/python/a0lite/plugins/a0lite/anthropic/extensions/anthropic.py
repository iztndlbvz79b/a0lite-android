"""Claude as a provider, over the Messages API of Anthropic.

It brings the provider `anthropic`, and serves any provider with `"api": "anthropic"`.
"""

import asyncio
import json

from core.extensions import Call, before

from extensions import llm


PRESET = {
    "title": "Anthropic API",
    "description": "Claude models, pay-as-you-go API",
    "url": "https://api.anthropic.com/v1",
    "api": "anthropic",
    "headers": {"anthropic-version": "2026-10-21"},
    "reasoning": {"field": "output_config/effort", "levels": ["low", "medium", "high", "xhigh", "max"]},
}
KEPT = "anthropic.content"  # in the `_extras` of a reply the model thought for: its content as it came
PIECES = {"text": "text", "thinking": "thinking", "signature": "signature", "partial_json": "input"}  # field of a delta -> the field it goes on with
PASSING = ("overloaded_error", "api_error", "rate_limit_error")  # errors inside a stream that another try can get past
VERSION = "2023-06-01"  # the API version a Messages provider gets when it names none; the bundled preset keeps its own
FALLBACK = 8192  # max_tokens when the model's metadata says nothing and the provider's body has none
limits: dict[tuple[str, str], int] = {}  # (provider, model) -> the most tokens a reply of it can have


@before("extensions.llm.fetch")
def api_version(call: Call) -> None:
    """A provider on the Messages API that names no anthropic-version gets the stable one; explicit headers win."""
    provider = call.args[0]
    if provider.api != "anthropic" or any(name.lower() == "anthropic-version" for name in provider.headers):
        return
    provider.headers = {"anthropic-version": VERSION, **provider.headers}


@before("extensions.llm.models")
async def models(call: Call) -> None:
    """The model ids of a Messages provider: `GET /models?limit=1000`, a plain `GET /models` behind it.

    A gateway that takes no limit parameter, or answers a shape the first read cannot
    use, is asked plainly and read tolerantly; a provider that says nothing usable
    raises, so the model dialog falls back to typed ids.
    """
    provider = call.args[0]
    if provider.api != "anthropic":
        return
    try:
        with await asyncio.to_thread(llm.fetch, provider, "/models?limit=1000") as response:
            call.result = sorted(model["id"] for model in json.load(response)["data"])
        return
    except llm.AuthenticationError:
        raise  # correcting the key/header is required; another list request cannot help
    except Exception:
        pass  # the limit parameter refused, or the shape is not the list it should be: ask plainly
    try:
        with await asyncio.to_thread(llm.fetch, provider, "/models") as response:
            data = json.load(response).get("data") or []
        call.result = sorted(model["id"] for model in data if isinstance(model, dict) and model.get("id"))
    except llm.AuthenticationError:
        raise
    except Exception as e:
        raise RuntimeError(f"{provider.name} listed no models ({e}): type the model id instead") from None
    if not call.result:
        raise RuntimeError(f"{provider.name} listed no models: type the model id instead")


async def max_tokens_of(provider: llm.Provider, model: str) -> int:
    """The most tokens a reply of the model can have: its metadata, else the provider's body, else 8192.

    Asked once per (provider, model) and kept in `limits`. A lookup that fails, or that
    names neither max_tokens nor max_output_tokens, is never cached: a metadata failure
    never blocks sending.
    """
    key = (provider.name, model)
    if key in limits:
        return limits[key]
    found = 0
    try:
        with await asyncio.to_thread(llm.fetch, provider, f"/models/{model}") as response:
            said = json.load(response)
        found = int(said.get("max_tokens") or said.get("max_output_tokens") or 0)
    except Exception:
        found = 0
    if found > 0:
        limits[key] = found
        return found
    try:
        fallback = int(provider.body.get("max_tokens") or FALLBACK)
    except Exception:
        fallback = FALLBACK
    return fallback


def given(arguments: str) -> dict:
    """The arguments of a tool call as the object the API wants; empty when the model wrote none that can be read."""
    try:
        found = json.loads(arguments or "{}")
    except ValueError:
        return {}
    return found if isinstance(found, dict) else {}


def block(part: dict) -> dict:
    """A content part of a message the way the Messages API names it."""
    if part["type"] != "image_url":
        return part
    media, _, data = part["image_url"]["url"].removeprefix("data:").partition(";base64,")
    return {"type": "image", "source": {"type": "base64", "media_type": media, "data": data}}


def turns(messages: list[dict]) -> list[dict]:
    """The conversation behind its system prompt as messages of the API: user and assistant by turns, results with the user."""
    found = []
    for message in messages:
        role, content = message["role"], message.get("content") or []
        blocks = [{"type": "text", "text": content}] if isinstance(content, str) else [block(part) for part in content]
        if role == "tool":
            role, blocks = "user", [{"type": "tool_result", "tool_use_id": message["tool_call_id"], "content": blocks}]
        for call in message.get("tool_calls") or []:
            function = call["function"]
            blocks.append({"type": "tool_use", "id": call["id"], "name": function["name"], "input": given(function["arguments"])})
        blocks = message.get("_extras", {}).get(KEPT) or blocks
        if role == "system" or not blocks:
            continue
        if found and found[-1]["role"] == role:
            found[-1]["content"] = found[-1]["content"] + blocks
        else:
            found.append({"role": role, "content": blocks})
    return found


async def ask(provider: llm.Provider, model: str, messages: list[dict], on_text, tools) -> dict:
    """`POST /messages`, streamed."""
    llm.usage.clear()
    asked = {"model": model, "max_tokens": await max_tokens_of(provider, model), "messages": turns(messages), "stream": True}
    system = "\n\n".join(message["content"] for message in messages if message["role"] == "system")
    if system:
        asked["system"] = system
    if tools:
        functions = [tool["function"] for tool in tools]
        asked["tools"] = [{"name": f["name"], "description": f.get("description", ""), "input_schema": f["parameters"]} for f in functions]
    body = {**asked, "cache_control": {"type": "ephemeral"}, **provider.body}  # what was sent before is read from the cache
    reply, blocks, counted = {"role": "assistant", "content": ""}, [], {}
    async for event in llm.events(provider, "/messages", body):
        kind, delta = event["type"], event.get("delta") or {}
        if kind == "error":
            kind = llm.Unavailable if event["error"]["type"] in PASSING else RuntimeError
            raise kind(f"{provider.name}: {event['error']['message']}")
        if delta.get("stop_reason") == "refusal":
            raise RuntimeError(f"{provider.name}: the model declined to answer")
        counted.update((event.get("message") or event).get("usage") or {})
        if kind == "content_block_start":
            blocks.append(event["content_block"] | ({"input": ""} if event["content_block"]["type"] == "tool_use" else {}))
        if kind == "content_block_delta":
            if "partial_json" in delta:
                llm.calling()
            for key in PIECES.keys() & delta.keys():
                blocks[-1][PIECES[key]] = blocks[-1].get(PIECES[key], "") + delta[key]
            text = delta.get("text", "")
            if text := text if reply["content"] else text.lstrip():  # a reply does not start with white space
                reply["content"] += text
                on_text(text)
    for found in blocks:
        if found["type"] == "tool_use":
            function = {"name": found["name"], "arguments": found["input"] or "{}"}
            reply.setdefault("tool_calls", []).append({"id": found["id"], "type": "function", "function": function})
            found["input"] = given(found["input"])
    if any("thinking" in found["type"] for found in blocks):
        reply["_extras"] = {KEPT: blocks}
    if counted:  # the API counts what it read from the cache and what it wrote there apart from the rest
        read = counted.get("cache_read_input_tokens") or 0
        sent = counted["input_tokens"] + read + (counted.get("cache_creation_input_tokens") or 0)
        tokens = {"prompt_tokens": sent, "completion_tokens": counted["output_tokens"], "total_tokens": sent + counted["output_tokens"]}
        llm.usage.update(tokens, prompt_tokens_details={"cached_tokens": read})
    return llm.thought(reply, "\n\n".join(found.get("thinking", "") for found in blocks))


async def claude(provider: llm.Provider, model: str, messages: list[dict], on_text, tools) -> dict:
    """The reply of the Messages API. The model's thinking is sent back as it came, and holds only for the conversation
    it came from: once the API turns it down, as after a compaction, the conversation goes on without it."""
    try:
        return await ask(provider, model, messages, on_text, tools)
    except RuntimeError as e:
        if "`thinking` block" not in str(e):
            raise
    for message in messages:
        message.get("_extras", {}).pop(KEPT, None)
    return await ask(provider, model, messages, on_text, tools)


llm.PRESETS["anthropic"] = PRESET
llm.APIS["anthropic"] = claude
