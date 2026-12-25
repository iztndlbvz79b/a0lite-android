"""Boot A0 Lite inside the Android app: called once by MainActivity on its own thread."""

import asyncio
import json
import os
import sys
import threading
import traceback

from a0lite_android import bridge

# Re-exported so MainActivity, which holds this module, can submit lines directly.
from a0lite_android.bridge import submit

_fault_log = None  # kept open: faulthandler writes the C-level traceback of a native crash here


def _probe() -> None:
    """One plain urllib HTTPS request at boot, logged for the network diagnosis of this debug build."""
    import urllib.request
    url = "https://openrouter.ai/api/v1/models"
    try:
        with urllib.request.urlopen(url, timeout=30) as response:
            print(f"[a0lite-android] probe {url} -> {response.status}", file=sys.stderr)
    except Exception as e:
        print(f"[a0lite-android] probe {url} -> {type(e).__name__}: {e}", file=sys.stderr)


def _thread_exc(args) -> None:
    """A Python thread died of an exception: report it; the process itself stays up."""
    try:
        detail = "".join(traceback.format_exception(args.exc_type, args.exc_value, args.exc_traceback))
        name = args.thread.name if args.thread is not None else "?"
        last = detail.strip().splitlines()[-1] if detail.strip() else "?"
        bridge.write(f"a Python thread died ({name}): {last}\n", True)
        bridge.sink.report(f"[crash] Python thread died: {name}", detail)
    except Exception:
        pass


def reattach(sink) -> None:
    """A new Activity after a rotation or a tab switch: what is written goes to its views now."""
    bridge.sink = sink


# What the app's buttons do, resolved lazily: the extensions exist once the session has booted.

def chat_busy() -> bool:
    """Whether a turn is being answered."""
    try:
        from extensions.android import chat_busy as busy

        return bool(busy())
    except Exception:
        return False


def new_chat() -> None:
    """A new chat: stop a running turn, fresh terminals, archive the old conversation."""
    from extensions.android import new_chat

    new_chat()


def thinking() -> str:
    """The thinking level now set: default, low, medium, high or max."""
    try:
        from extensions.android import thinking

        return thinking()
    except Exception:
        return "default"


def thinking_supported() -> str:
    """Whether the current model takes a reasoning level: yes / no / unknown."""
    try:
        from extensions.android import thinking_supported

        return thinking_supported()
    except Exception:
        return "unknown"


def set_thinking(level: str) -> str:
    """Set the thinking level for the current model; a note when it may not be understood."""
    from extensions.android import set_thinking

    return set_thinking(str(level))


def set_mode(mode: str) -> None:
    """Build or Plan."""
    from extensions.android import set_mode

    set_mode(str(mode))


def start(files_dir: str, sink, version: str = "") -> None:
    """Set the environment up, load extensions, run the interactive session."""
    global _fault_log
    threading.excepthook = _thread_exc
    try:  # a native crash (segfault in the C layer) never reaches any exception handler:
        import faulthandler
        os.makedirs(os.path.join(files_dir, ".a0lite"), exist_ok=True)
        _fault_log = open(os.path.join(files_dir, ".a0lite", "faulthandler.log"), "w")
        faulthandler.enable(_fault_log)  # the C traceback lands in this file and survives the death
    except Exception:
        pass
    threading.Thread(target=_probe, name="https-probe", daemon=True).start()
    os.environ["HOME"] = files_dir
    os.environ["A0LITE_VERSION"] = str(version)  # the device-tools probe refreshes on version change
    try:  # which shell tools the phone has, once per install or update, cached for the prompt
        import extensions.android as _android

        _android.probe_device_tools()
    except Exception:
        pass  # a failed probe only means the prompt section says "sh builtins only"
    os.environ["A0LITE_HOME"] = os.path.join(files_dir, ".a0lite")
    os.environ["COLUMNS"] = "80"
    os.environ["LINES"] = "40"
    try:  # the folders the Skills tab installs into, before skill discovery ever runs
        from a0lite_android import manage

        manage.ensure_setup()
    except Exception:
        pass
    home = os.path.join(files_dir, "workspace")
    os.makedirs(home, exist_ok=True)
    os.chdir(home)
    sys.argv = ["a0"]
    bridge.sink = sink

    failed = False
    try:
        import a0lite.__main__  # noqa: F401  puts the installation on sys.path
        from core import extensions, kernel

        extensions.load([])
        try:  # android.py has installed the no-fcntl config lock by now; trust before kernel.run
            manage.ensure_workspace()
        except Exception:
            pass
        sink.ready()
        asyncio.run(kernel.run([]))
    except (KeyboardInterrupt, SystemExit):
        pass  # /exit and friends: a normal goodbye, not a crash
    except BaseException as e:  # anything that dies is shown and also sent as a crash report
        failed = True
        detail = f"{e!r}\n{traceback.format_exc()}"
        bridge.write(f"a0lite stopped: {e!r}\n{traceback.format_exc()}\n", error=True)
        try:
            sink.report("[crash] a0lite failed to boot or run", detail)
        except Exception:
            pass
        raise
    finally:
        # flip the flag first: even if the goodbye write fails, the app must learn
        # the session is over, or it would keep typing into a dead one
        if hasattr(sink, "sessionEnded"):
            sink.sessionEnded()
        if not failed:
            # A session that ends before a single line arrives is always a bug (usually
            # extensions not loading, so input hits EOF): report it for diagnosis.
            if bridge.received == 0:
                try:
                    loaded = sorted(getattr(sys.modules.get("extensions"), "__path__", []))
                    import core.extensions as _ext
                    loaded = f"extensions path: {loaded}, registered wraps: {sorted(_ext._wrap)}"
                    sink.report("[crash] session ended before any user input", loaded)
                except Exception:
                    pass
            try:
                bridge.write("Session ended.\n")
            except Exception:
                pass


# --- The v0.15 surface: stop, attachments and the workspace listing ---------------------------------

def stop() -> str:
    """The STOP button: end the running answer, its connection and its commands, now."""
    from extensions.android import stop as stop_now

    return str(stop_now())


def tool_invoke(name, args_json="{}") -> str:
    """DEBUG intent bridge: invoke one registered tool without a configured provider."""
    import concurrent.futures

    from extensions.android import schedule_on_loop

    future: concurrent.futures.Future = concurrent.futures.Future()

    def dispatch():
        async def job():
            try:
                from extensions import tools

                arguments = json.loads(str(args_json or "{}"))
                if not isinstance(arguments, dict):
                    raise ValueError("tool arguments must be a JSON object")
                result = await tools.run({"id": "debug-tool", "type": "function",
                                          "function": {"name": str(name),
                                                       "arguments": json.dumps(arguments)}})
                future.set_result(json.dumps({"ok": not result.startswith("Error:"),
                                              "tool": str(name), "result": result}))
            except Exception as e:
                future.set_result(json.dumps({"ok": False, "tool": str(name),
                                              "error": f"{type(e).__name__}: {e}"}))

        asyncio.ensure_future(job())

    try:
        if not schedule_on_loop(dispatch):
            return '{"ok": false, "error": "the session is not running"}'
        return future.result(180)
    except Exception as e:
        return json.dumps({"ok": False, "error": f"{type(e).__name__}: {e}"})


def stage_images(urls) -> str:
    """The images of the message the app is about to send (JSON list of data URLs)."""
    from extensions.android import stage_images as stage

    return str(stage(urls))


def model_accepts_images() -> str:
    """Whether the current model takes image input: yes / no / unknown: reason."""
    from extensions.android import model_accepts_images as check

    return str(check())


def workspace_files() -> str:
    """A JSON list of the workspace's own files, for the app's before/after turn diff."""
    from extensions.android import workspace_files as listing

    return str(listing())


def model_line() -> str:
    """The provider and model in use, for the app's welcome screen."""
    from extensions.android import model_line as line

    return str(line())


def workspace_path() -> str:
    """The session workspace: where the agent works and the app copies attachments."""
    from extensions.android import workspace_path as path

    return str(path())


# --- Section F: the conversation archive, saved outside the workspace --------------------------------

def history_list(query: str = "") -> str:
    """The archive index as JSON, grouped Pinned/Today/Yesterday/Previous 7 days/Older, or searched."""
    try:
        from extensions.android_history import history_list as listed

        return str(listed(str(query or "")))
    except Exception as e:
        return '{"groups": [], "error": "history unavailable: %s"}' % str(e).replace('"', "'")


def history_size(cid: str) -> str:
    """Approximate token cost of resending this chat, for the ask-first dialog."""
    try:
        from extensions.android_history import history_size as size

        return str(size(str(cid)))
    except Exception as e:
        return '{"error": "%s"}' % str(e).replace('"', "'")


def history_open(cid: str, summarize: bool = False) -> str:
    """Open a saved chat: rebuild the agent's full context, then replay it into the views."""
    from extensions.android_history import history_open as open_

    return str(open_(str(cid), bool(summarize)))


def history_delete(cid: str) -> str:
    """Remove a conversation file, its photos and the index entry; workspace files stay."""
    from extensions.android_history import history_delete as delete

    return str(delete(str(cid)))


def history_rename(cid: str, title: str) -> str:
    """Set the title shown in the drawer."""
    from extensions.android_history import history_rename as rename

    return str(rename(str(cid), str(title)))


def history_pin(cid: str, pinned: bool) -> str:
    """Pin a conversation to the top of the drawer, or unpin it."""
    from extensions.android_history import history_pin as pin

    return str(pin(str(cid), bool(pinned)))


def history_export(cid: str, fmt: str = "md") -> str:
    """The conversation as Markdown or JSON text, redacted, for the share sheet."""
    from extensions.android_history import history_export as export

    return str(export(str(cid), str(fmt)))


def history_storage() -> str:
    """Bytes used by the archive, for Settings."""
    try:
        from extensions.android_history import history_storage as storage

        return str(storage())
    except Exception as e:
        return '{"error": "%s"}' % str(e).replace('"', "'")


def history_clear() -> str:
    """Delete the whole archive (Settings, double-confirmed)."""
    from extensions.android_history import history_clear as clear

    return str(clear())


def history_autosave() -> str:
    """Save the current conversation now: after each turn, on pause, before New chat."""
    try:
        from extensions.android_history import history_autosave

        return str(history_autosave())
    except Exception:
        return '{"saved": false}'


def history_interrupted() -> None:
    """The app died mid-turn: the next save records it, the replay shows the note."""
    try:
        from extensions.android_history import history_interrupted
    except Exception:
        return
    history_interrupted()


def history_options(enabled=None, autodel_days=None, save_reasoning=None) -> str:
    """Read or set the History settings; returns the current values as JSON."""
    try:
        from extensions.android_history import history_options as options

        return str(options(enabled=enabled, autodel_days=autodel_days,
                           save_reasoning=save_reasoning))
    except Exception as e:
        return '{"error": "%s"}' % str(e).replace('"', "'")


# --- Section C: connector (MCP server) management, for the app's Connectors screen -------------------

def set_tool_timeout(seconds) -> str:
    """The Settings value (5..300 s) becomes the timeout of every connector call."""
    try:
        from extensions.android_connectors import set_tool_timeout as set_

        return str(set_(seconds))
    except Exception:
        return "60"


def connectors_list() -> str:
    """The saved connectors with status, tool counts and their token cost, as JSON."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_view())
    except Exception as e:
        return '{"error": "%s"}' % str(e).replace('"', "'")


def connectors_add(name, url, auth_kind, secret, header_name) -> str:
    """Save a connector after the form; the secret goes to the Keystore store only."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_add(str(name), str(url), str(auth_kind or "none"),
                                            secret, header_name))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_update(cid, name, url, auth_kind, secret, header_name) -> str:
    """Edit a connector; empty fields keep what was there."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_update(str(cid), name, url, auth_kind, secret, header_name))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_delete(cid) -> str:
    """Remove a connector and its secret."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_delete(str(cid)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_set_enabled(cid, on) -> str:
    """The connector's switch; disabled ones offer no tools."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_set_enabled(str(cid), bool(on)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_tool_enabled(cid, tool, on) -> str:
    """One tool's switch of one connector."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_tool_enabled(str(cid), str(tool), bool(on)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_test(url, auth_kind, secret, header_name) -> str:
    """initialize + tools/list against a URL: server name, version, tool count, or the error."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_test(str(url), str(auth_kind or "none"),
                                             secret, header_name))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_test_stored(cid) -> str:
    """The same probe for a saved connector, with its stored credentials."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_test_stored(str(cid)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_refresh(cid) -> str:
    """tools/list again: new tools appear, gone ones leave, failures mark the connector."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_refresh(str(cid)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_answer(request_id, decision) -> str:
    """The app's answer to a permission card: once / chat / deny. Tool cards (ids tperm…)
    route to the standard tools' own pending map; connector cards to the connectors'."""
    try:
        if str(request_id).startswith("tperm"):
            from extensions import android_tools as at

            return str(at.answer_permission(str(request_id), str(decision)))
        from extensions import android_connectors as ac

        return str(ac.answer_permission(str(request_id), str(decision)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


# --- The Connector Library: the built-in catalog the app's Connectors screen browses ------------------

def connectors_library() -> str:
    """The catalog of remote MCP servers the app can install in one tap, as JSON."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_library())
    except Exception as e:
        return '{"connectors": [], "error": "%s"}' % str(e).replace('"', "'")


def connectors_library_detail(cid) -> str:
    """One catalog entry: description, auth, scopes, docs and setup fields."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_library_detail(str(cid)))
    except Exception as e:
        return '{"connector": null, "error": "%s"}' % str(e).replace('"', "'")


def connectors_install(cid, name=None, url=None, api_key=None, header_name=None) -> str:
    """Add a catalog connector to the user's list; only the id is needed for oauth ones."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_install(str(cid), name, url, api_key, header_name))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_oauth_start(cid) -> str:
    """Begin the catalog server's OAuth flow: returns the URL the app opens in a browser."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_oauth_start(str(cid)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_oauth_credentials(cid, client_id, client_secret, redirect_uri) -> str:
    """Save user-supplied OAuth app credentials (pre-registered clients like GitHub).

    client_secret semantics: None means "leave the stored secret untouched"
    (Java sends null when the field is left empty); an empty string clears it.
    """
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_oauth_credentials(str(cid), None if client_id is None else str(client_id), client_secret, str(redirect_uri)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_oauth_callback(uri) -> str:
    """The browser redirect lands here: the app passes the full callback URI."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_oauth_callback(str(uri)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_oauth_status(cid) -> str:
    """Whether the OAuth flow for this catalog connector finished and with what result."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_oauth_status(str(cid)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_oauth_poll(state) -> str:
    """Poll a GitHub device grant; only safe status and account metadata leave Python."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_oauth_poll(str(state)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_oauth_cancel(state) -> str:
    """Cancel a dismissed GitHub device grant."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_oauth_cancel(str(state)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def connectors_oauth_disconnect(cid) -> str:
    """Revoke GitHub authorization without deleting the installed connector."""
    try:
        from extensions import android_connectors as ac

        return json.dumps(ac.connectors_oauth_disconnect(str(cid)))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


# --- Settings > Tools and the Memory screen (stage K) -------------------------------------------------


def tools_overview() -> str:
    """One row per standard tool: on/off, status, policy, token estimate; plus the totals."""
    try:
        from extensions import android_tools as at

        return str(at.tools_overview())
    except Exception as e:
        return '{"tools": [], "error": "%s"}' % str(e).replace('"', "'")


def tools_set_enabled(name, on) -> str:
    """Settings > Tools: a tool's switch."""
    try:
        from extensions import android_tools as at

        at.set_enabled(str(name), str(on).lower() in ("1", "true", "on"))
        return '{"ok": true}'
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def tools_set_permission(name, mode) -> str:
    """Settings > Tools: a tool's permission (allow / ask / deny)."""
    try:
        from extensions import android_tools as at

        at.set_permission(str(name), str(mode))
        return '{"ok": true}'
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def tools_search_config(backend, url) -> str:
    """Settings > Tools: the web_search backend (brave / searxng / none) and its URL."""
    try:
        from extensions import android_tools as at
        from core import config as core_config

        said = core_config.load().get("tools", {})
        said = dict(said) if isinstance(said, dict) else {}
        old = said.get("web_search")
        entry = dict(old) if isinstance(old, dict) else {}
        if isinstance(old, bool):  # keep the on/off switch saved in Settings > Tools
            entry["enabled"] = old
        entry["backend"] = str(backend or "")
        entry["url"] = str(url or "")
        said["web_search"] = entry
        core_config.save({"tools": said})
        return '{"ok": true, "key_set": %s}' % ("true" if at.search_key() else "false")
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def tools_search_key(new) -> str:
    """The web-search API key: Keystore only (empty `new` just reports whether one is set)."""
    try:
        from extensions import android_tools as at

        if str(new or "").strip():
            at.search_key(str(new).strip())
        return '{"key_set": %s}' % ("true" if at.search_key() else "false")
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def memory_files() -> str:
    """The Memory screen: files, sizes, the privacy note."""
    try:
        from extensions import android_tools as at

        return str(at.memory_files())
    except Exception as e:
        return '{"files": [], "error": "%s"}' % str(e).replace('"', "'")


def memory_read(rel) -> str:
    try:
        from extensions import android_tools as at

        return str(at.memory_read(str(rel)))
    except Exception as e:
        return "Error: %s" % str(e).replace('"', "'")


def memory_write(rel, text) -> str:
    try:
        from extensions import android_tools as at

        return str(at.memory_write(str(rel), str(text)))
    except Exception as e:
        return "Error: %s" % str(e).replace('"', "'")


def memory_delete(rel) -> str:
    try:
        from extensions import android_tools as at

        return str(at.memory_delete(str(rel)))
    except Exception as e:
        return "Error: %s" % str(e).replace('"', "'")


def memory_clear() -> str:
    try:
        from extensions import android_tools as at

        return str(at.memory_clear())
    except Exception as e:
        return "Error: %s" % str(e).replace('"', "'")


# --- Subagents: cards in the chat, transcripts from storage, a Cancel button ----------------------

def subagent_list() -> str:
    """The current chat's subagent records as JSON (no transcripts: `subagent_transcript` has them)."""
    try:
        from extensions import subagent

        return json.dumps({"subagents": [subagent.public(record) for record in subagent.records()]})
    except Exception as e:
        return '{"subagents": [], "error": "%s"}' % str(e).replace('"', "'")


def subagent_transcript(sid) -> str:
    """One child's stored transcript as JSON, read from the chat's records or its archive."""
    try:
        from extensions import subagent

        return json.dumps({"transcript": subagent.transcript(str(sid))})
    except Exception as e:
        return '{"transcript": "", "error": "%s"}' % str(e).replace('"', "'")


def subagent_cancel(sid) -> str:
    """Cancel one running child of the current chat; runs on the session's loop."""
    try:
        from extensions import subagent
        from extensions.android import schedule_on_loop

        scheduled = schedule_on_loop(lambda: subagent.cancel(str(sid)))
        return json.dumps({"ok": bool(scheduled)})
    except Exception:
        return '{"ok": false}'


# --- Provider and model as a Settings screen (the chat /provider picker blocked the chat) ------


def providers_list() -> str:
    """Every known provider: name, title, description, and which one is current."""
    try:
        from extensions import llm
        from core import config as core_config

        said = core_config.load().get("provider", "")
        rows = [{"name": p.name, "title": p.title or p.name,
                 "description": p.description or p.url, "current": p.name == said}
                for p in llm.providers().values()]
        return json.dumps({"providers": sorted(rows, key=lambda r: r["title"].lower())})
    except Exception as e:
        return '{"providers": [], "error": "%s"}' % str(e).replace('"', "'")


def provider_fields(name) -> str:
    """What a provider asks for: its fields with labels, whether each is a secret, and the
    current value of non-secrets (secrets only say whether one is set - never the value)."""
    try:
        from extensions import llm

        provider = llm.providers().get(str(name))
        if provider is None:
            return '{"fields": [], "error": "unknown provider"}'
        fields = []
        # a gateway may switch its protocol later (v0.19.0): offer api to the gateways
        # this app created, never to the presets (the merged config would offer it to
        # every plugin provider too)
        from core import config as core_config

        entry = core_config.load().get("providers", {}).get(str(name), {})
        extra = ["api"] if entry.get("description") == "Custom gateway" and entry.get("api") in ("chat", "anthropic", "responses") else []
        for field_name in [*provider.ask, *extra, *(["key"] if provider.key.startswith("$") else [])]:
            value = getattr(provider, field_name)
            secret = value.startswith("$")
            fields.append({"field": field_name, "secret": secret,
                           "label": field_name.replace("_", " "), "set": bool(os.environ.get(value[1:])) if secret else bool(value),
                           "value": "" if secret else value})
        if entry.get("description") == "Custom gateway":
            fields.append({"field": "auth", "label": "Authentication", "secret": False,
                           "set": True, "value": entry.get("auth", "bearer")})
        return json.dumps({"fields": fields})
    except Exception as e:
        return '{"fields": [], "error": "%s"}' % str(e).replace('"', "'")


def provider_apply(name, values) -> str:
    """Save the fields the Settings screen collected and make the provider current.

    `values` is JSON {field: value}; secret fields go to the environment (their `$NAME`
    placeholder stays in the config), plain fields into the provider's config entry.
    Like the core /provider command (extensions/model.py), this runs on the session's
    loop, ends a running turn first, and records the change in the conversation."""
    import concurrent.futures

    future: concurrent.futures.Future = concurrent.futures.Future()

    def apply_now(live: bool) -> str:
        try:
            from core import config as core_config

            if live:
                from extensions import agent as agent_ext, llm
            else:  # no session: config only, the imports may not exist yet
                from extensions import llm

            provider = llm.providers().get(str(name))
            if provider is None:
                return '{"ok": false, "error": "unknown provider"}'
            given = json.loads(str(values or "{}"))
            if "auth" in given and given["auth"] not in ("bearer", "x-api-key", "api-key"):
                return json.dumps({"ok": False, "error": "unsupported authentication method"})
            if "url" in given:
                given["url"] = llm.gateway_url(str(given["url"]))
                if provider.name == "freellmapi":
                    from urllib.parse import urlsplit

                    endpoint = urlsplit(given["url"])
                    # FreeLLMAPI may run over plain HTTP on the Android device itself.
                    # A remotely hosted router must use TLS so the unified token is not
                    # sent over the network in clear text.
                    if endpoint.scheme == "http" and endpoint.hostname not in ("localhost", "127.0.0.1", "::1"):
                        return '{"ok": false, "error": "FreeLLMAPI remote endpoints must use https://; http:// is allowed only for localhost"}'
            new_key = None
            if "api" in given and str(given["api"]).strip():
                api_value = str(given["api"]).strip()
                if api_value not in ("chat", "anthropic", "responses"):
                    return '{"ok": false, "error": "the protocol must be chat, anthropic or responses"}'
            for field_name in provider.ask:
                if field_name not in given:
                    continue
                value = str(given[field_name]).strip()
                if not value:
                    continue
                target = getattr(provider, field_name)
                if target.startswith("$"):
                    core_config.set_env(target[1:], value)
                else:
                    core_config.save({"providers": {provider.name: {field_name: value}}})
                    setattr(provider, field_name, value)  # the live provider keeps up
            if "key" in given and str(given["key"]).strip():
                key = llm.clean_key(str(given["key"]))
                if provider.key.startswith("$"):
                    core_config.set_env(provider.key[1:], key)
                else:
                    new_key = key  # saved below together with the provider's state
            if "api" in given and str(given["api"]).strip():
                api_value = str(given["api"]).strip()
                core_config.save({"providers": {provider.name: {"api": api_value}}})
                provider.api = api_value  # the live provider keeps up
            if "auth" in given:
                core_config.save({"providers": {provider.name: {"auth": given["auth"]}}})
            core_config.save({"providers": {provider.name: {"key": new_key if new_key else provider.key}}})
            if new_key:
                provider.key = new_key
            if live:
                agent_ext.idle()  # a turn running now would keep the old provider
                if str(name) != core_config.load().get("provider"):
                    core_config.save({"provider": provider.name, "model": ""})  # the model belonged to the other provider
                agent_ext.note(f"/provider {provider.name}", f"Provider changed to {provider.name}")
            else:
                core_config.save({"provider": provider.name})
            return '{"ok": true}'
        except Exception as e:
            return '{"ok": false, "error": "%s: %s"}' % (type(e).__name__, str(e).replace('"', "'"))

    def job():
        future.set_result(apply_now(True))

    try:
        from extensions.android import schedule_on_loop

        if not schedule_on_loop(job):
            return apply_now(False)
        return future.result(15)
    except Exception as e:
        return '{"ok": false, "error": "%s: %s"}' % (type(e).__name__, str(e).replace('"', "'"))


def models_list(name) -> str:
    """The provider's model ids, fetched on the session's loop (the call blocks this Java
    thread for a few seconds at most)."""
    import concurrent.futures

    from extensions.android import schedule_on_loop  # was missing: every list failed with a NameError

    future: concurrent.futures.Future = concurrent.futures.Future()

    def fetch():
        async def job():
            try:
                from extensions import llm

                provider = llm.providers().get(str(name))
                ids, free = [], []
                if provider:
                    rows = None
                    if getattr(provider, "api", "chat") == "chat":  # OpenRouter-shaped lists carry pricing
                        try:
                            rows = await asyncio.wait_for(llm.catalog(provider), 30)
                        except llm.AuthenticationError:
                            raise
                        except Exception:
                            rows = None
                    if rows is not None:
                        ids = [str(row["id"]) for row in rows if row.get("id")]
                        free = [str(row["id"]) for row in rows if row.get("id") and row.get("free")]
                    else:  # plugin providers (anthropic, codex, gemini) and lists without metadata
                        ids = list(await asyncio.wait_for(llm.models(provider), 30))
                        free = [mid for mid in ids if str(mid).lower().endswith(":free")]
                future.set_result(json.dumps({"models": list(ids), "free": free}))
            except Exception as e:
                from extensions import llm

                future.set_result(json.dumps({"models": [], "free": [],
                    "error": "%s: %s" % (type(e).__name__, e),
                    "auth_error": isinstance(e, llm.AuthenticationError)}))

        asyncio.ensure_future(job())

    try:
        if not schedule_on_loop(fetch):
            return '{"models": [], "error": "the session is not running"}'
        return future.result(45)
    except Exception as e:
        return '{"models": [], "error": "%s"}' % str(e).replace('"', "'")


def model_set(model_id) -> str:
    """Save the model id, like the core /model command: on the session's loop when there
    is one, so the change is recorded in the conversation."""
    import concurrent.futures

    clean = str(model_id).strip()
    future: concurrent.futures.Future = concurrent.futures.Future()

    def set_now(live: bool) -> str:
        try:
            from core import config as core_config

            core_config.save({"model": clean})
            if live:
                from extensions import agent as agent_ext

                agent_ext.note(f"/model {clean}", f"Model changed to {clean}")
            return '{"ok": true}'
        except Exception as e:
            return '{"ok": false, "error": "%s: %s"}' % (type(e).__name__, str(e).replace('"', "'"))

    def job():
        future.set_result(set_now(True))

    try:
        from extensions.android import schedule_on_loop

        if not schedule_on_loop(job):
            return set_now(False)
        return future.result(10)
    except Exception as e:
        return '{"ok": false, "error": "%s: %s"}' % (type(e).__name__, str(e).replace('"', "'"))


def gateway_add(title, url, api, key, auth="bearer") -> str:
    """Add a named custom gateway provider and make it current; JSON only, never a crash.

    `title` is the display name and yields the provider's slug (lowercase [a-z0-9_-]*),
    `url` must be an http(s) endpoint, `api` exactly "chat", "anthropic" or "responses", and `key`
    the optional API key: it goes to the environment under $<SLUG>_API_KEY, while the
    config keeps the placeholder only - the key itself never lands in config.json, a
    response, a note or a log. Like provider_apply, this makes the gateway current on
    the session's loop when one runs (idle first, the change noted), config-only
    otherwise.
    """
    import concurrent.futures
    import re

    clean_title = str(title or "").strip()
    clean_url = str(url or "").strip()
    clean_api = str(api or "").strip()
    clean_key = str(key or "").strip()
    future: concurrent.futures.Future = concurrent.futures.Future()

    def fail(reason: str) -> str:
        return '{"ok": false, "error": "%s"}' % str(reason).replace('"', "'")

    def add_now(live: bool) -> str:
        try:
            from urllib.parse import urlparse

            if not clean_title:
                return fail("a display name is required")
            slug = re.sub(r"[^a-z0-9]+", "-", clean_title.lower()).strip("-")
            if not slug or not re.fullmatch(r"[a-z0-9][a-z0-9_-]*", slug):
                return fail("the name needs at least one letter or digit")
            if not clean_url:
                return fail("a base URL is required")
            if not (clean_url.startswith("http://") or clean_url.startswith("https://")):
                return fail("the base URL must start with http:// or https://")
            if not urlparse(clean_url).netloc:
                return fail("the base URL has no host")
            if clean_api not in ("chat", "anthropic", "responses"):
                return fail("the protocol must be chat, anthropic or responses")
            if str(auth) not in ("bearer", "x-api-key", "api-key"):
                return fail("unsupported authentication method")
            from core import config as core_config

            if live:
                from extensions import agent as agent_ext, llm
            else:  # no session: the imports may not exist yet
                from extensions import llm
            if slug in llm.providers():
                return fail("a provider named %s already exists" % slug)
            base_url = llm.gateway_url(clean_url)  # validate before persisting any credential
            env_name = re.sub(r"\W", "_", slug).upper() + "_API_KEY"
            if clean_key:
                core_config.set_env(env_name, llm.clean_key(clean_key))
            core_config.save({"providers": {slug: {
                "title": clean_title, "description": "Custom gateway", "url": base_url,
                "auth": str(auth),
                "api": clean_api, "ask": ["url"], "key": "$" + env_name,
                "placement": "last"}}})
            if live:
                agent_ext.idle()  # a turn running now would keep the old provider
                core_config.save({"provider": slug, "model": ""})  # the model belonged to the other provider
                agent_ext.note(f"/provider {slug}", f"Provider changed to {slug}")
            elif slug != core_config.load().get("provider"):
                core_config.save({"provider": slug, "model": ""})
            return '{"ok": true, "name": "%s"}' % slug
        except Exception as e:
            return fail("%s: %s" % (type(e).__name__, str(e).replace('"', "'")))

    def job():
        future.set_result(add_now(True))

    try:
        from extensions.android import schedule_on_loop

        if not schedule_on_loop(job):
            return add_now(False)
        try:
            return future.result(15)
        except concurrent.futures.TimeoutError:
            # the loop was busy ending the running turn; add_now usually finishes anyway
            return fail("timed out - the gateway may still have been added; check the provider list before retrying")
    except Exception as e:
        return fail("%s: %s" % (type(e).__name__, str(e).replace('"', "'")))


# --- The Terminal page: a shell session of the user's own, called from the app's threads ----------

def term_exec(command) -> str:
    """The Terminal page: run a command in the user's shell session; JSON {"ok": bool, ...}."""
    try:
        from a0lite_android import term_ui

        return str(term_ui.term_exec(command))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def term_input(text) -> str:
    """The Terminal page: type a line into the running command; JSON {"ok": bool, ...}."""
    try:
        from a0lite_android import term_ui

        return str(term_ui.term_input(text))
    except Exception as e:
        return '{"ok": false, "error": "%s"}' % str(e).replace('"', "'")


def term_stop() -> str:
    """The Terminal page: stop the running command like Ctrl+C; JSON {"ok": bool}."""
    try:
        from a0lite_android import term_ui

        return str(term_ui.term_stop())
    except Exception:
        return '{"ok": false}'


def term_reset() -> str:
    """The Terminal page: stop what runs and go back to the workspace; JSON {"ok": bool, "cwd": "..."}."""
    try:
        from a0lite_android import term_ui

        return str(term_ui.term_reset())
    except Exception as e:
        return '{"ok": false, "cwd": "", "error": "%s"}' % str(e).replace('"', "'")


def term_clear() -> str:
    """The Terminal page: empty the transcript; JSON {"ok": bool, "seq": <int>}."""
    try:
        from a0lite_android import term_ui

        return str(term_ui.term_clear())
    except Exception as e:
        return '{"ok": false, "seq": 0, "error": "%s"}' % str(e).replace('"', "'")


def term_poll(since=0) -> str:
    """The Terminal page: running flag, cwd, last entry number and the entries after `since`, as JSON."""
    try:
        from a0lite_android import term_ui

        return str(term_ui.term_poll(since))
    except Exception:
        return '{"running": false, "cwd": "", "seq": 0, "entries": []}'


# --- The self-check: every function MainActivity may call on this module exists ---------------------

JAVA_SURFACE = ("submit", "start", "reattach", "chat_busy", "new_chat", "set_thinking",
                "set_mode", "thinking", "thinking_supported", "stop", "stage_images",
                "model_accepts_images", "workspace_files", "workspace_path", "model_line", "tool_invoke",
                "history_list", "history_size", "history_open", "history_delete",
                "history_rename", "history_pin", "history_export", "history_storage",
                "history_clear", "history_autosave", "history_interrupted", "history_options",
                "set_tool_timeout", "connectors_list", "connectors_add", "connectors_update",
                "connectors_delete", "connectors_set_enabled", "connectors_tool_enabled",
                "connectors_test", "connectors_test_stored", "connectors_refresh", "connectors_answer",
                "connectors_library", "connectors_library_detail", "connectors_install",
                "connectors_oauth_start", "connectors_oauth_callback", "connectors_oauth_status",
                "connectors_oauth_poll", "connectors_oauth_cancel", "connectors_oauth_disconnect",
                "connectors_oauth_credentials",
                "tools_overview", "tools_set_enabled", "tools_set_permission", "tools_search_config",
                "tools_search_key", "memory_files", "memory_read", "memory_write",
                "memory_delete", "memory_clear",
                "subagent_list", "subagent_transcript", "subagent_cancel",
                "providers_list", "provider_fields", "provider_apply",
                "models_list", "model_set", "gateway_add",
                "term_exec", "term_input", "term_stop", "term_reset", "term_clear", "term_poll")


def _self_check() -> None:
    """Fail loudly, once at boot, when a function the app's buttons call is missing.

    A missing name otherwise surfaces as an AttributeError from a pressed button at the
    worst moment (STOP not stopping); here it is in the debug log before the first message.
    """
    missing = [name for name in JAVA_SURFACE if not callable(globals().get(name))]
    if not missing:
        return
    message = "boot module is missing functions the app calls: " + ", ".join(missing)
    try:
        import android.util.Log as alog

        alog.e("a0lite-boot", message)
    except Exception:
        pass
    print("[a0lite-android] " + message, file=sys.stderr)
    try:
        bridge.note(message)
    except Exception:
        pass


_self_check()
