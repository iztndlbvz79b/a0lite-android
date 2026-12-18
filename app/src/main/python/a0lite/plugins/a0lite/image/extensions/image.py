"""`/image`: show the model an image file. The agent calls it from its shell to look at a picture."""

from pathlib import Path

from core import config, ui
from core.commands import command
from core.extensions import Call, after

from extensions import agent, paste

IMAGES = {".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".gif": "image/gif", ".webp": "image/webp"}


@command("image", "Show the model an image file: image <path>")
def image(args: str) -> None:
    path = Path(args.strip().strip("\"'")).expanduser()
    if path.suffix.lower() not in IMAGES or not path.is_file():
        raise ValueError(f"Not an image file: {args}")
    agent.attach({"type": "text", "text": f"Image {path}:"})
    agent.attach(paste.picture(IMAGES[path.suffix.lower()], path.read_bytes()))
    ui.write(f"Attached {path}")


@after("extensions.agent.sections")
def prompt(call: Call) -> None:
    call.result["image"] = config.prompt("image")
