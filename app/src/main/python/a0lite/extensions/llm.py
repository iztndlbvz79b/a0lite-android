"""Language models: providers from the config, reached over chat completions with the standard library.

Messages are chat-completions messages, plain dicts such as `{"role": "user", "content": "hi"}`.
An extension adds another API by adding a function to `APIS` and turning these messages into its own.
"""

import asyncio
import copy
import functools
import http.client
import json
import re
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from typing import Any

from core import config, ui
from core.extensions import Call, after, extensible

from . import tooltext


WAITS = ((0, 60), (15 * 60, 5 * 60), (2 * 3600, 15 * 60))  # seconds since the first failure -> seconds between tries from then on


class Unavailable(RuntimeError):
    """The provider did not answer but may later: no connection, a timeout, a rate limit, an error of its server."""


class AuthenticationError(RuntimeError):
    """The server rejected the credentials; choosing another model cannot repair this."""

    def __init__(self, provider, status, response_body=""):
        self.status = status
        try:
            code = json.loads(response_body).get("code", "")
        except (ValueError, AttributeError):
            code = ""
        self.code = str(code or "")
        hint = " The INVALID_API_KEY code usually means the gateway expects its x-api-key header; "
        hint += "select x-api-key in Authentication settings and retry." if self.code == "INVALID_API_KEY" else ""
        detail = f" ({self.code})" if self.code and re.fullmatch(r"[A-Za-z0-9_-]{1,64}", self.code) else ""
        super().__init__(f"{provider.name} rejected authentication (HTTP {status}{detail}). Check the API key, "
                         f"base URL and authentication method in provider settings.{hint}")


def clean_key(value: str) -> str:
    """Accept a pasted bearer value or a quoted key without changing the token itself."""
    value = value.strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in (chr(34), chr(39)):
        value = value[1:-1].strip()
    return re.sub(r"^Bearer\s+", "", value, count=1, flags=re.I).strip()


def gateway_url(value: str) -> str:
    """Keep the supplied API prefix, accepting a pasted endpoint as well as a base URL."""
    from urllib.parse import urlsplit, urlunsplit

    parsed = urlsplit(value.strip())
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise ValueError("the base URL must start with http:// or https:// and have a host")
    if parsed.username is not None or parsed.password is not None or parsed.query or parsed.fragment:
        raise ValueError("use a base URL without credentials, query parameters or a fragment")
    path = parsed.path.rstrip("/")
    for endpoint in ("/chat/completions", "/responses", "/messages", "/models"):
        if path.endswith(endpoint):
            path = path[:-len(endpoint)]
            break
    return urlunsplit((parsed.scheme, parsed.netloc, path, "", ""))


LOST = (Unavailable, OSError, http.client.HTTPException)  # also a connection that broke while the reply came


def passing(code) -> bool:
    """Whether an HTTP status is one that another try can get past."""
    return code in (408, 429) or isinstance(code, int) and code >= 500


@dataclass
class Provider:
    name: str
    url: str  # base address, such as https://openrouter.ai/api/v1
    key: str  # the API key, or `$NAME` for an environment variable; empty when none is needed
    api: str = "chat"  # entry of APIS that talks to it
    body: dict[str, Any] = field(default_factory=dict)  # extra fields for every request
    headers: dict[str, str] = field(default_factory=dict)  # extra headers for every request
    title: str = ""  # the name shown to the user, such as OpenAI API
    description: str = ""  # what tells it apart from the others, in a few words
    ask: list[str] = field(default_factory=list)  # fields the user is asked for when choosing it, such as `url`
    placement: str | None = None  # `first` or `last`: listed before or after the other providers
    _extras: dict[str, Any] = field(default_factory=dict)  # free space for extensions


PRESETS: dict[str, dict] = {}  # providers registered by plugins


@after("core.config.load")
def presets(call: Call) -> None:
    """Plugin presets supply defaults. The user's settings win, including nested fields."""
    if not call.exception and PRESETS:
        call.result["providers"] = config.merge(copy.deepcopy(PRESETS), call.result.get("providers", {}))


@extensible
def providers() -> dict[str, Provider]:
    """Providers by name, from `providers` in the config. The key defaults to `$<NAME>_API_KEY`, the title to the name."""
    found = {}
    for name, values in config.load().get("providers", {}).items():
        key = values.get("key", "$" + re.sub(r"\W", "_", name).upper() + "_API_KEY")
        extra = values.get("body", {}), values.get("headers", {})
        shown = values.get("title", name), values.get("description", "")
        found[name] = Provider(name, values["url"], key, values.get("api", "chat"), *extra, *shown, values.get("ask", []), values.get("placement"))
    return found


@extensible
def current() -> tuple[Provider, str]:
    """The provider and the model id named by `provider` and `model` in the config."""
    settings, known = config.load(), providers()
    if settings.get("provider") not in known:
        raise RuntimeError("No provider is set. Run /provider to choose one.")
    if not settings.get("model"):
        raise RuntimeError("No model is set. Run /model to choose one.")
    return known[settings["provider"]], settings["model"]


@extensible
def auth(provider: Provider) -> dict[str, str]:
    """The headers that carry the provider's key: a bearer token; none without a key."""
    key = clean_key(config.resolve(provider.key))
    method = getattr(provider, "_extras", {}).get("auth") or config.load().get("providers", {}).get(provider.name, {}).get("auth", "bearer")
    if method not in ("bearer", "x-api-key", "api-key"):
        raise ValueError("unsupported authentication method")
    if not key:
        return {}
    return {"Authorization": f"Bearer {key}"} if method == "bearer" else {method: key}


def _http_header_value(value):
    """Keep normal headers as text; put non-Latin-1 values on the wire as UTF-8 bytes.

    urllib/http.client encodes string header values as Latin-1. Some gateways issue
    Unicode API keys or require Unicode custom header values, which otherwise fail
    before the request is sent with UnicodeEncodeError. HTTP headers are bytes on the
    wire, so encode those values explicitly as UTF-8 while leaving standard headers
    unchanged.
    """
    if not isinstance(value, str):
        return value
    try:
        value.encode("latin-1")
        return value
    except UnicodeEncodeError:
        return value.encode("utf-8")


@extensible
def fetch(provider: Provider, path: str, body: dict | None = None, timeout: int = 600):
    """Open a request to the provider, a POST when there is a body; blocks, so call it from a thread."""
    headers = {"Content-Type": "application/json", "User-Agent": "a0lite", **auth(provider)}
    headers.update({name: config.resolve(value) for name, value in provider.headers.items()})
    headers = {name: _http_header_value(value) for name, value in headers.items()}
    data = json.dumps(body).encode() if body else None
    try:
        return urllib.request.urlopen(urllib.request.Request(provider.url.rstrip("/") + path, data, headers), timeout=timeout)
    except urllib.error.HTTPError as e:
        if e.code in (401, 403):
            with e:
                response_body = e.read(500).decode(errors="replace")
                raise AuthenticationError(provider, e.code, response_body) from None
        kind = Unavailable if passing(e.code) else RuntimeError
        with e:
            raise kind(f"{provider.name} answered {e.code}: {e.read(500).decode(errors='replace').strip()}") from None
    except urllib.error.URLError as e:
        raise Unavailable(f"{provider.name} cannot be reached at {provider.url}: {e.reason}") from None


@extensible
async def models(provider: Provider) -> list[str]:
    """The model ids a provider offers, from its `GET /models`."""
    with await asyncio.to_thread(fetch, provider, "/models", timeout=25) as response:  # a list should not keep the dialog open for minutes
        return sorted(model["id"] for model in json.load(response)["data"])


PRICES = ("prompt", "completion", "request", "image", "input_cache_read", "input_cache_write")


def is_free(model_id: str, model: dict) -> bool:
    """Whether a model costs nothing: its `:free` variant, or zero prices where the provider reports pricing."""
    if str(model_id).lower().endswith(":free"):
        return True
    pricing = model.get("pricing") if isinstance(model, dict) else None
    if not isinstance(pricing, dict):
        return False
    seen = False
    for key in PRICES:
        if key not in pricing:
            continue
        try:
            price = float(pricing[key])
        except (TypeError, ValueError):
            continue
        seen = True
        if price > 0:
            return False
    return seen


@extensible
async def catalog(provider: Provider) -> list[dict]:
    """The provider's models with whether each is free, from its `GET /models`.

    A list without a `data` array raises, so the caller can fall back to `models()`.
    Pricing is read where the provider reports it (OpenRouter and similar gateways);
    a `:free` id is free even without prices."""
    with await asyncio.to_thread(fetch, provider, "/models", timeout=25) as response:
        data = json.load(response).get("data")
    if not isinstance(data, list):
        raise ValueError("the model list has no data")
    rows = [{"id": model["id"], "free": is_free(model["id"], model)}
            for model in data if isinstance(model, dict) and isinstance(model.get("id"), str) and model["id"]]
    return sorted(rows, key=lambda row: row["id"])


without_tools: set[tuple[str, str]] = set()  # (provider, model) that turned function calling down
usage: dict = {}  # token counts the provider reported with the last reply; empty when it reported none


@extensible
def stream(text: str) -> None:
    """A piece of the reply arrived."""
    ui.write(text, end="")


@extensible
def calling() -> None:
    """A piece of a tool call arrived. Nothing here: whoever shows what the model does extends it."""


async def events(provider: Provider, path: str, body: dict):
    """The events of a streamed `POST` as they come: the request runs in a thread that hands every event to the loop."""
    loop, queue = asyncio.get_running_loop(), asyncio.Queue()

    def receive() -> None:
        response, last = None, None
        try:
            response = fetch(provider, path, body)
            for line in response:
                if line.startswith(b"data:") and line[5:].strip() != b"[DONE]":
                    loop.call_soon_threadsafe(queue.put_nowait, json.loads(line[5:]))
        except Exception as e:
            last = e
            # A response closed under this reader from another thread dies inside
            # http.client, which reads a chunked stream through `self.fp`, and close()
            # sets that to None while the reader stands between its checks: the cut
            # surfaces here as 'NoneType' object has no attribute 'peek' (or 'readline',
            # 'read1'), or as an I/O operation on a closed file. The app closes the model
            # connections this way to stop a turn or end one past its deadline
            # (android.py), so the stream was cut from outside: the turn is being
            # interrupted, and the fault is not the provider's. Only the
            # exception-shaped cut is reclassified here: a cut that lands inside a
            # blocked read can surface as a clean end of the stream instead (it ends
            # short without raising), which stop() and the model deadline cover on
            # their own.
            if isinstance(e, (AttributeError, ValueError)) and response is not None \
                    and getattr(response, "closed", False):  # a plugin may return another response-like object
                last = asyncio.CancelledError()
        finally:
            if response is not None:
                try:
                    response.close()
                except Exception:  # a connection that refuses to close costs nothing to ignore
                    pass
        loop.call_soon_threadsafe(queue.put_nowait, last)

    threading.Thread(target=receive, daemon=True).start()
    while (event := await queue.get()) is not None:
        if isinstance(event, BaseException):  # a CancelledError too: the stream was cut from outside
            raise event
        yield event


def affordable(error: Exception) -> int:
    """The completion budget a credit-limit rejection names, 0 when it names none.

    OpenRouter's 402 says how many max_tokens the remaining credits can pay for
    ("You requested up to N, but can only afford M"); a request with max_tokens
    reduced to M goes through instead of failing.
    """
    found = re.search(r"can only afford (\d+)", str(error))
    return int(found.group(1)) if found else 0


def plain(messages: list[dict]) -> list[dict]:
    """The messages without their `_extras`, which is the extensions' own and no provider's."""
    return [{key: value for key, value in message.items() if key != "_extras"} for message in messages]


def thought(reply: dict, text: str) -> dict:
    """The reply with what the model let read of its reasoning, in `_extras["llm.reasoning"]`: for who reads the conversation."""
    if text.strip():
        reply.setdefault("_extras", {})["llm.reasoning"] = text.strip()
    return reply


async def chat_completions(provider: Provider, model: str, messages: list[dict], on_text, tools) -> dict:
    """`POST /chat/completions`, streamed."""
    usage.clear()
    counted = {"stream": True, "stream_options": {"include_usage": True}}
    reply, reasoning = {"role": "assistant", "content": ""}, ""

    def body_of() -> dict:
        return {"model": model, "messages": plain(messages), **counted, **({"tools": tools} if tools else {}), **provider.body}

    async def consume(body: dict) -> dict:
        nonlocal reply, reasoning
        reply, reasoning = {"role": "assistant", "content": ""}, ""
        async for event in events(provider, "/chat/completions", body):
            if error := event.get("error"):
                kind = Unavailable if isinstance(error, dict) and passing(error.get("code")) else RuntimeError
                raise kind(f"{provider.name}: {error}")
            usage.update(event.get("usage") or {})
            for choice in event.get("choices", []):
                delta = choice.get("delta") or {}
                text = delta.get("content") or ""
                reasoning += next((piece for piece in map(delta.get, ("reasoning_content", "reasoning")) if isinstance(piece, str)), "")
                if text := text if reply["content"] else text.lstrip():  # a reply does not start with white space
                    reply["content"] += text
                    on_text(text)
                calls = reply.setdefault("tool_calls", []) if delta.get("tool_calls") else []
                for piece in delta.get("tool_calls") or []:  # a call arrives whole or in pieces that name its index
                    calling()
                    index = piece["index"] if isinstance(piece.get("index"), int) else len(calls)
                    if index >= len(calls):
                        calls.append({"id": "", "type": "function", "function": {"name": "", "arguments": ""}})
                    call, function = calls[min(index, len(calls) - 1)], piece.get("function") or {}
                    call["id"] = piece.get("id") or call["id"] or f"call_{len(calls)}"
                    call["function"]["name"] += function.get("name") or ""
                    call["function"]["arguments"] += function.get("arguments") or ""
        return thought(reply, reasoning)

    try:
        return await consume(body_of())
    except RuntimeError as error:
        # A credit-limit rejection names what the balance can pay for: the whole request
        # was turned down before a token arrived, so one retry with max_tokens reduced
        # to the affordable budget turns a hard failure into a working answer.
        afford = affordable(error)
        if not afford or reply["content"]:
            raise
        return await consume({**body_of(), "max_tokens": afford})


@extensible
def waiting(error: Exception) -> None:
    """The provider is unavailable and is tried again until it answers: say so, once."""
    ui.write(ui.paint(f"{error}. Trying again until it answers; Esc stops.", "muted"))


@extensible
def pace(error: Exception, tries: int, since: float) -> float:
    """Seconds until the next try, behind `tries` failures in a row, the first `since` seconds ago: none at first,
    then as WAITS says. An extension that raises the error gives up."""
    return next(wait for after, wait in reversed(WAITS) if since >= after) if tries > 1 else 0


async def patient(send, provider: Provider, model: str, messages: list[dict], on_text, tools) -> dict:
    """`send`, tried again while the provider is unavailable: at once, then at the pace of WAITS, without an end.

    Once a piece of the reply has arrived the failure is raised: what to do with a reply that is half shown is the caller's.
    """
    began, tries, arrived = time.monotonic(), 0, []
    while True:
        try:
            return await send(provider, model, messages, lambda text: arrived.append(text) or on_text(text), tools)
        except LOST as e:
            if arrived:
                raise
            tries += 1
            if tries == 2:
                waiting(e)
            await asyncio.sleep(pace(e, tries, time.monotonic() - began))


APIS = {"chat": chat_completions}  # Provider.api -> async (provider, model, messages, on_text, tools) -> the assistant's message


@extensible
async def complete(messages: list[dict], on_text=stream, tools: list[dict] | None = None) -> dict:
    """Send a conversation to the current model; the assistant's message. Its text goes to `on_text` as it arrives.

    With `tools` the message may hold `tool_calls`. A model that turns function calling down gets the
    tools described in text from then on; `"tools": "text"` in the config asks for that from the start.
    """
    provider, model = current()
    send = functools.partial(patient, APIS[provider.api])
    if config.load().get("tools") != "text" and (provider.name, model) not in without_tools:
        try:
            return await send(provider, model, messages, on_text, tools)
        except RuntimeError as e:
            if not tools or "tool" not in str(e).lower():
                raise
            without_tools.add((provider.name, model))
    return tooltext.read(await send(provider, model, tooltext.write(messages, tools), tooltext.visible(on_text, calling), None))
