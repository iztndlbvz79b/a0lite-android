"""`/transcript`: the whole conversation as text, with the tool calls and what they returned."""

import json
import time

from core import ui
from core.commands import command
from core.extensions import Call, after, before, extensible

from extensions import agent, chat, markdown, session, tools
from extensions import input as box

viewing = False  # a transcript is on screen: until it is left, only the conversation is written there


def part(title: str, body: str, color: str, stamp: str = "") -> str:
    """A heading in plain words, so the text still reads when copied, with `stamp` behind it, and the body under it in the same color."""
    lines = [markdown.each(line, color) for line in body.translate(tools.CONTROL).strip("\n").split("\n")]
    return "\n".join([ui.paint(title.translate(tools.CONTROL), color, bold=True) + (" " + ui.paint(stamp, "muted")) * bool(stamp), *lines])


def parts(message: dict) -> list[str]:
    """A message as the parts it is shown in: what the model thought, what was said, then every tool call. The first has the time the message was kept."""
    kept = message.get("_extras", {}).get("transcript.time")
    stamp = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(kept)) if kept else ""
    body = message.get("content") or ""
    if isinstance(body, list):  # parts: the texts, and a mark for anything else
        body = "\n".join(piece.get("text") or f"[{piece.get('type')}]" for piece in body)
    found = []
    if thought := message.get("_extras", {}).get("llm.reasoning"):
        found.append(part("Thinking", thought, "muted", stamp))
    if message["role"] == "user":
        found.append(part("User", body, "primary", stamp))
    elif message["role"] == "tool":
        found.append(part("Tool result", body, "muted", stamp))
    elif message["role"] == "assistant" and body.strip():
        found.append(part("Assistant", body, "highlight", stamp * (not found)))
    for call in message.get("tool_calls", []):
        try:
            given = "\n".join(f"{name}: {value}" for name, value in json.loads(call["function"]["arguments"]).items())
        except (ValueError, AttributeError):
            given = call["function"]["arguments"]
        found.append(part(f"Tool call: {call['function']['name']}", given, "muted", stamp * (not found)))
    return found


@extensible
def text() -> str:
    """The conversation, without the system prompt: who said what, every tool call and every result in full."""
    return "\n\n".join(piece for message in agent.messages for piece in parts(message))


def show(text: str) -> None:
    """Write to the screen of the open transcript, which takes nothing else. Not recorded: the chat comes back."""
    global viewing
    viewing = False
    box.show(text + "\n")
    viewing = True


@before("extensions.input.show")
@before("extensions.input.echo")
def hold(call: Call) -> None:
    """What a running turn writes meanwhile is recorded as ever and drawn with the chat afterwards."""
    if viewing:
        call.result = None


@after("extensions.progress.rows")
def still(call: Call) -> None:
    if viewing:
        call.result = []


@before("extensions.agent.keep", order=-1)  # ahead of the transcript that shows it
@before("extensions.agent.restart")
def stamp(call: Call) -> None:
    """A message that joins the conversation is kept with the time."""
    for message in call.args[0] if isinstance(call.args[0], list) else call.args:
        message.setdefault("_extras", {}).setdefault("transcript.time", time.time())


@after("extensions.agent.keep")
def grow(call: Call) -> None:
    """A message that joins the conversation joins the open transcript."""
    for piece in parts(call.args[0]) * viewing:
        show("\n" + piece)


@after("extensions.input.resized")
def again(call: Call) -> None:
    """On a full redraw show the open transcript in place of the chat."""
    if viewing:
        ui.clear()
        show(text())
        box.refresh()


def leave(dialog: box.Box, key: str) -> bool:
    dialog.done = True
    return True


@command("transcript", "Show the whole conversation with tool calls and their results")
async def transcript(args: str = "") -> None:
    if not (shown := text()):
        return ui.write("There is no conversation yet")
    if not session.local():  # asked from outside the session: it is the output
        return ui.write(shown)
    global viewing
    ui.clear()
    show(shown)
    try:
        await box.run(box.Box(label="Press any key to exit", keys_only=True, on_key=leave))
    finally:
        viewing = False
    chat.redraw()
