"""Tool calls written as text, for models and providers without function calling.

The conversation is kept in the chat-completions tool format either way; this turns it into plain
messages on the way out and reads the calls out of the reply on the way back.
"""

import json
import re
import secrets

from core import config
from core.extensions import extensible


TAG = "<tool_call>"
CALL = re.compile(r"<tool_call>\s*(.*?)\s*(?:</tool_call>|$)", re.S)


@extensible
def prompt(tools: list[dict]) -> str:
    """How the model is told to call tools: `prompts/tools.md` of the closest config root, with the tools filled in."""
    listed = "\n".join(json.dumps(tool["function"], ensure_ascii=False) for tool in tools)
    return config.prompt("tools").replace("{tools}", listed)


def call_text(call: dict) -> str:
    try:
        arguments = json.loads(call["function"]["arguments"] or "{}")
    except ValueError:
        arguments = call["function"]["arguments"]
    return f"\n<tool_call>\n{json.dumps({'name': call['function']['name'], 'arguments': arguments}, ensure_ascii=False)}\n</tool_call>"


@extensible
def write(messages: list[dict], tools: list[dict] | None) -> list[dict]:
    """The conversation as plain messages: calls and results inside the text, the tools at the end of the system prompt."""
    plain = [{"role": "system", "content": ""}]
    for message in messages:
        role, content = message["role"], message.get("content") or ""
        content += "".join(map(call_text, message.get("tool_calls", [])))
        if role == "tool":
            role, content = "user", f"<tool_response>\n{content}\n</tool_response>"
        if plain[-1]["role"] == role and role != "assistant":  # one system prompt, and results in one message
            plain[-1]["content"] = f"{plain[-1]['content']}\n\n{content}".strip()
        else:
            plain.append({"role": role, "content": content})
    if tools:
        plain[0]["content"] += f"\n\n<tools>\n{prompt(tools)}\n</tools>"
    return plain if plain[0]["content"] else plain[1:]


@extensible
def read(reply: dict) -> dict:
    """The reply with the calls written in its text taken out into `tool_calls`."""
    calls = []
    for found in CALL.findall(reply["content"]):
        try:
            data = json.loads(found)
            loose = {key: value for key, value in data.items() if key != "name"}  # arguments beside the name
            arguments = data.get("arguments", data.get("parameters", loose))
            name, arguments = data["name"], arguments if isinstance(arguments, str) else json.dumps(arguments)
        except (ValueError, TypeError, KeyError):
            name, arguments = "", "{}"  # answered as an unknown tool, which names the real ones
        calls.append({"id": "call_" + secrets.token_hex(4), "type": "function", "function": {"name": name, "arguments": arguments}})
    return {**reply, "content": CALL.sub("", reply["content"]).strip(), **({"tool_calls": calls} if calls else {})}


def visible(on_text, on_call):
    """Pass a reply on as it arrives, up to where a tool call starts; what comes from there on is told to `on_call`."""
    seen, shown = "", 0

    def receive(text: str) -> None:
        nonlocal seen, shown
        seen += text
        end = seen.find(TAG)
        if end < 0:  # hold back an end that may become the tag
            end = len(seen) - next((n for n in range(len(TAG) - 1, 0, -1) if seen.endswith(TAG[:n])), 0)
        if end > shown:
            on_text(seen[shown:end])
            shown = end
        if TAG in seen:
            on_call()

    return receive
