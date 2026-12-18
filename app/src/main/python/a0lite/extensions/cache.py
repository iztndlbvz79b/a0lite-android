"""The prompt cache: how much of what the provider had already seen of the conversation it took from its cache."""

from core import ui
from core.extensions import Call, after

from . import llm
from .statusline import Item

seen = 0  # tokens of the last request: what the provider can have cached when the next one comes, a reply is not
known = cached = 0  # over the conversation: the tokens that were seen before, and those of them that came from the cache
last = (0, 0)  # the same two of the last request that was counted


@after("extensions.llm.complete")
def count(call: Call) -> None:
    """Count a request. What is new in it cannot be cached and is no miss, so the first request counts nothing.

    A provider that does not report its cache leaves the count alone.
    """
    global seen, known, cached, last
    details = llm.usage.get("prompt_tokens_details") or {}
    hit = details.get("cached_tokens", llm.usage.get("prompt_cache_hit_tokens"))  # OpenAI's name, then DeepSeek's
    if hit is not None and seen:
        last = (seen, min(hit, seen))
        known, cached = known + last[0], cached + last[1]
    seen = llm.usage.get("prompt_tokens", 0)


@after("extensions.agent.restart")  # a compaction: the conversation begins again, and with it its cache
def reset(call: Call) -> None:
    global seen, known, cached, last
    if not call.exception:
        seen = known = cached = 0
        last = (0, 0)


@after("extensions.compact.report")
def report(call: Call) -> None:
    """`/context` tells the hits of the last request and of the conversation, once there is something counted."""
    if known:
        call.result += ["", "Prompt cache hits, of the tokens the provider had seen before:"]
        for name, (of, hit) in ("Last request", last), ("Conversation", (known, cached)):
            call.result.append(f"{name}  {100 * hit // of:>3}% {ui.number(hit)} of {ui.number(of)}")


@after("extensions.statusline.items", order=-1)
def item(call: Call) -> None:
    call.result["cache"] = Item(f"↺ {100 * cached // known}%" if known else "", "Cache hits", off=True)
