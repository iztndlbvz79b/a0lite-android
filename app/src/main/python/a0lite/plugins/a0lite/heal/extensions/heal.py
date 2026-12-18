"""Replies a model gets wrong are asked for again, so a turn neither ends nor breaks on them.

Empty replies: a reply with neither text nor a tool call says nothing, and would end the turn as if the work were done.
"""

from core.extensions import Call, after

EMPTY = "[Your reply was empty. Reply with text or call a tool.]"


def empty(reply: dict) -> bool:
    """Whether a reply holds neither text nor a tool call."""
    return not reply["content"] and not reply.get("tool_calls")


@after("extensions.llm.complete")
async def answered(call: Call) -> None:
    """An empty reply is asked for again as it was, then once more with EMPTY behind the conversation; a third one is an error."""
    if call.exception or not empty(call.result):
        return
    messages, *rest = call.args
    for asked in (messages, [*messages, {"role": "user", "content": EMPTY}]):
        call.result = await call.func(asked, *rest, **call.kwargs)
        if not empty(call.result):
            return
    raise RuntimeError("The model sent three empty replies in a row.")
