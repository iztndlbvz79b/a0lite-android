"""`/wait`: the next turn starts by itself in a number of minutes, and the model is not asked in between."""

import asyncio
import time

from core import kernel, ui
from core.commands import command
from core.extensions import Call, after

from . import agent, chat
from . import input as box
from .statusline import Item

timer: asyncio.Task | None = None  # set while a wait runs
until = 0.0  # when it is over


async def wake(minutes: float) -> None:
    """Sleep until the time is over, let an answer that is being made end, then have the agent go on."""
    global timer
    await asyncio.sleep(minutes * 60)
    await agent.ready()
    timer = None
    box.refresh()
    ui.write(ui.paint(f"Waited {minutes:g} minutes", "muted"))
    await kernel.answer(f"The wait of {minutes:g} minutes is over. Continue.")


@after("extensions.statusline.items", order=-2)
def item(call: Call) -> None:
    call.result["wait"] = Item(f"⏳ {max(1, round((until - time.time()) / 60))}m" if timer else "", "Wait")


@command("wait", "Continue automatically after N minutes: wait <N>; wait 0 cancels")
def wait(args: str) -> None:
    global timer, until
    try:
        minutes = float(args)
    except ValueError:
        minutes = -1
    if minutes < 0 or not chat.meta:
        raise ValueError("Usage, inside a session: wait <N>")
    if timer:
        timer.cancel()
    until = time.time() + minutes * 60
    timer = chat.start(wake(minutes)) if minutes else None
    agent.note(f"/wait {args}", f"Waiting {minutes:g} minutes, then continuing automatically" if minutes else "Wait cancelled")
    box.refresh()
