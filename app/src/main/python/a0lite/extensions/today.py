"""Today's date in the system prompt: a model does not know it."""

import datetime

from core import config
from core.extensions import Call, after


@after("extensions.agent.sections")
def prompt(call: Call) -> None:
    call.result["date"] = config.prompt("date").replace("{date}", datetime.date.today().isoformat())
