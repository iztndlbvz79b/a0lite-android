"""Images a model refuses: a request that fails while the conversation holds images is tried again without them.

A model that takes no images, or no more than a few, refuses every request of a conversation that holds
one too many, so the conversation would be stuck from the first such image on.
"""

from core import ui
from core.extensions import Call, after

from extensions import agent, chat, llm

REMOVED = "[An image was here. The model refused the request with it, so it was removed from the conversation. Images cannot be shown to this model now: do not load more.]"


def refusal(error: BaseException | None) -> bool:
    """Whether a request failed because the provider turned it down, not because it could not be reached."""
    return isinstance(error, RuntimeError) and not isinstance(error, llm.Unavailable)


def pictured(messages: list[dict]) -> list[dict]:
    """The messages that hold an image."""
    return [m for m in messages if isinstance(m["content"], list) and any(part["type"] == "image_url" for part in m["content"])]


@after("extensions.llm.complete", order=-1)  # ahead of what looks at the reply
async def recover(call: Call) -> None:
    """Take the images out and ask again: first those since the model last replied, which leaves what the provider
    has cached of the conversation as it is, then the older ones too. The model reads in their place that they
    were removed. A request that is refused without them as well was not refused for them: they are put back."""
    if not refusal(call.exception):
        return
    messages, taken = call.args[0], []  # with every message an image was taken from, its content before
    replied = max((at for at, message in enumerate(messages) if message["role"] == "assistant"), default=-1) + 1
    try:
        for group in filter(None, (pictured(messages[replied:]), pictured(messages[:replied]))):
            for message in group:
                taken.append((message, message["content"]))
                message["content"] = [{"type": "text", "text": REMOVED} if part["type"] == "image_url" else part for part in message["content"]]
            try:
                call.result = await call.func(*call.args, **call.kwargs)
            except RuntimeError as error:
                if not refusal(error):
                    raise
                continue
            call.exception = None
            break
    finally:
        for message, content in taken if call.exception else ():
            message["content"] = content
    if taken and not call.exception:
        ui.write(ui.paint(f"The model refused the images of this conversation: {len(taken)} removed.", "warning"))
        if chat.saved and any(message is kept for message, _ in taken for kept in agent.messages):
            agent.restart(agent.messages[:])  # the conversation on disk is the one without them
