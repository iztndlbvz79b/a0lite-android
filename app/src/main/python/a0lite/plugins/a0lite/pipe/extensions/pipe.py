"""One isolated turn for a program. Session commands and their replies are the same as on the socket."""

import asyncio
import json
import os
import sys

from core import kernel, ui
from core.commands import command
from core.extensions import Call, after, before
from extensions import chat, session

output = None


def write(event: dict) -> None:
    if output:
        output.write(chat.line(event).encode())
        output.flush()


@before("extensions.progress.begin")
@before("extensions.input.echo")
@before("core.kernel.answered")
@before("core.ui.read")
def read_on(call: Call) -> None:
    if output:
        call.result = None


@after("extensions.agent.stream")
def streamed(call: Call) -> None:
    if output:
        write({"delta": call.args[0]})


@after("extensions.agent.say")
def said(call: Call) -> None:
    if output:
        write({"assistant": call.args[0]})


@after("extensions.tools.start")
def started(call: Call) -> None:
    if output:
        write({"tool": call.result.text})


@command("pipe", "One steerable turn over JSON lines: --isolated [resume <id>] pipe")
async def pipe(args: str) -> None:
    global output
    if args == "--check":
        return ui.write("a0lite pipe 1")
    if not chat.isolated or sys.stdin.isatty() or session.captured.get() is not None or output:
        raise ValueError("Use --isolated [resume <id>] pipe with piped input")
    output = os.fdopen(os.dup(1), "wb")
    os.dup2(2, 1)  # only protocol on stdout, including when a tool prints
    if not session.server:
        await kernel.start()
    reader = asyncio.StreamReader(limit=session.LIMIT)
    transport, _ = await asyncio.get_running_loop().connect_read_pipe(lambda: asyncio.StreamReaderProtocol(reader), os.fdopen(os.dup(0), "rb"))
    write({"session": chat.meta["id"]})
    turn = None
    try:
        while True:
            line = asyncio.create_task(reader.readline())
            if turn:
                await asyncio.wait([turn, line], return_when=asyncio.FIRST_COMPLETED)
                if turn.done():
                    line.cancel()
                    break
            if not (data := await line):
                if not turn:
                    return
                break
            request = json.loads(data)
            if not turn and "message" in request:
                turn = await kernel.answer(request["message"], strict=True)
                write({"code": 0})
            else:
                await session.receive(request, write)
        await turn
        write({"done": True})
    except asyncio.CancelledError:
        write({"error": "Interrupted"})
    except Exception as error:
        write({"error": str(error) or type(error).__name__})
    finally:
        transport.close()
