"""Gemini as a provider, over the Gemini API of Google.

It brings the provider `gemini`, and serves any provider with `"api": "gemini"`.
"""

import asyncio
import json

from core import config
from core.extensions import Call, before

from extensions import llm


PRESET = {
    "title": "Google Gemini",
    "description": "Gemini models, Google AI Studio API",
    "url": "https://generativelanguage.googleapis.com/v1beta",
    "api": "gemini",
    "reasoning": {"field": "generationConfig/thinkingConfig/thinkingLevel", "levels": ["minimal", "low", "medium", "high"]},
}
KEPT = "gemini.parts"  # in the `_extras` of a reply the model signed: its parts as they came


@before("extensions.llm.auth")
def key(call: Call) -> None:
    """Google takes the key in a header of its own, and turns a bearer token that is a key down."""
    provider = call.args[0]
    if provider.api == "gemini":
        call.result = {"x-goog-api-key": config.resolve(provider.key)}


@before("extensions.llm.models")
async def models(call: Call) -> None:
    provider = call.args[0]
    if provider.api == "gemini":
        with await asyncio.to_thread(llm.fetch, provider, "/models?pageSize=1000") as response:
            found = [model for model in json.load(response)["models"] if "generateContent" in model.get("supportedGenerationMethods", ())]
        call.result = sorted(model["name"].removeprefix("models/") for model in found)


def part(piece: dict) -> dict:
    """A content part of a message the way the Gemini API names it."""
    if piece["type"] != "image_url":
        return {"text": piece["text"]}
    media, _, data = piece["image_url"]["url"].removeprefix("data:").partition(";base64,")
    return {"inlineData": {"mimeType": media, "data": data}}


def contents(messages: list[dict]) -> list[dict]:
    """The conversation behind its system prompt as contents of the API: user and model by turns, results with the user."""
    found, asked = [], {}  # asked: id of a tool call -> the function call it is at the API
    for message in messages:
        role, content = message["role"], message.get("content") or []
        parts = [{"text": content}] if isinstance(content, str) else [part(piece) for piece in content]
        if role == "assistant":
            calls = message.get("tool_calls") or []
            parts += [{"functionCall": {"name": c["function"]["name"], "args": json.loads(c["function"]["arguments"])}} for c in calls]
            role, parts = "model", message.get("_extras", {}).get(KEPT) or parts
            asked.update(zip((call["id"] for call in calls), (piece["functionCall"] for piece in parts if "functionCall" in piece)))
        if role == "tool":
            call = {key: value for key, value in asked[message["tool_call_id"]].items() if key != "args"}  # its name, and its id if it has one
            role, parts = "user", [{"functionResponse": {**call, "response": {"output": message.get("content") or ""}}}]
        if role == "system" or not parts:
            continue
        if found and found[-1]["role"] == role:
            found[-1]["parts"] = found[-1]["parts"] + parts
        else:
            found.append({"role": role, "parts": parts})
    return found


async def generate(provider: llm.Provider, model: str, messages: list[dict], on_text, tools) -> dict:
    """`POST /models/<model>:streamGenerateContent`. What the model signs is sent back as it came, which a call of a tool needs."""
    llm.usage.clear()
    system = "\n\n".join(message["content"] for message in messages if message["role"] == "system")
    asked = {"contents": contents(messages)}
    if system:
        asked["systemInstruction"] = {"parts": [{"text": system}]}
    if tools:
        functions = [tool["function"] for tool in tools]
        declared = [{"name": f["name"], "description": f.get("description", ""), "parametersJsonSchema": f["parameters"]} for f in functions]
        asked["tools"] = [{"functionDeclarations": declared}]
    reply, parts, thoughts = {"role": "assistant", "content": ""}, [], ""
    async for event in llm.events(provider, f"/models/{model}:streamGenerateContent?alt=sse", {**asked, **provider.body}):
        if error := event.get("error"):
            kind = llm.Unavailable if llm.passing(error.get("code")) else RuntimeError
            raise kind(f"{provider.name}: {error.get('message') or error}")
        if reason := (event.get("promptFeedback") or {}).get("blockReason"):
            raise RuntimeError(f"{provider.name} turned the request down: {reason}")
        if counted := event.get("usageMetadata"):
            sent, total = counted.get("promptTokenCount", 0), counted.get("totalTokenCount", 0)
            tokens = {"prompt_tokens": sent, "completion_tokens": total - sent, "total_tokens": total}
            llm.usage.update(tokens, prompt_tokens_details={"cached_tokens": counted.get("cachedContentTokenCount", 0)})
        for candidate in event.get("candidates", []):
            for piece in (candidate.get("content") or {}).get("parts", []):
                text = "" if piece.get("thought") else piece.get("text", "")
                thoughts += piece.get("text", "") * bool(piece.get("thought"))
                if text := text if reply["content"] else text.lstrip():  # a reply does not start with white space
                    reply["content"] += text
                    on_text(text)
                if call := piece.get("functionCall"):
                    calls = reply.setdefault("tool_calls", [])
                    function = {"name": call["name"], "arguments": json.dumps(call.get("args") or {})}
                    calls.append({"id": call.get("id") or f"call_{len(calls) + 1}", "type": "function", "function": function})
                if parts and piece.keys() == parts[-1].keys() == {"text"}:  # text that goes on
                    parts[-1]["text"] += piece["text"]
                elif not piece.get("thought"):  # a thought is read, not sent back
                    parts.append(piece)
    if any("thoughtSignature" in piece for piece in parts):
        reply["_extras"] = {KEPT: parts}
    return llm.thought(reply, thoughts)


llm.PRESETS["gemini"] = PRESET
llm.APIS["gemini"] = generate
