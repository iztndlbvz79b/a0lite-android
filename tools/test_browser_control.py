#!/usr/bin/env python3
"""Host tests for browser control with a fake Java controller (no Android/network)."""

import asyncio
import json
import os
import sys
import tempfile
import threading
import time
from pathlib import Path

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python"))
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python", "a0lite"))
HOME_DIR = tempfile.mkdtemp(prefix="a0lite-browser-home-")
WORKSPACE = tempfile.mkdtemp(prefix="a0lite-browser-ws-")
os.environ["HOME"] = HOME_DIR
os.environ["A0LITE_HOME"] = HOME_DIR
os.chdir(WORKSPACE)

import extensions.android  # noqa: E402,F401  registers the Android plan guard
import extensions.android_tools as at  # noqa: E402
from a0lite_android import boot, bridge  # noqa: E402
from core import config  # noqa: E402
from extensions import browser, tools  # noqa: E402

NAMES = {"browser_open", "browser_snapshot", "browser_click", "browser_type",
         "browser_screenshot", "browser_close"}
failures = 0
passed = 0


def check(name, ok):
    global failures, passed
    if ok:
        passed += 1
        print("ok   " + name)
    else:
        failures += 1
        print("FAIL " + name)


def run(coro):
    return asyncio.run(coro)


def text(result):
    return result.text if hasattr(result, "text") else str(result)


class FakeController:
    def __init__(self):
        self.calls = []
        self.risk_value = ""
        self.page_url = "https://example.com/"
        self.closed = 0
        self.cancels = 0

    def cancel(self):
        self.cancels += 1
        self.calls.append(("cancel",))
        return "ok"

    def setChat(self, chat, domains):
        self.calls.append(("setChat", chat, domains))
        return "ok"

    def open(self, url, domains):
        self.calls.append(("open", url, domains))
        return "ok"

    def snapshot(self, domains):
        self.calls.append(("snapshot", domains))
        return "1. [a] Example https://example.com"

    def risk(self, ref, domains):
        self.calls.append(("risk", ref, domains))
        return json.dumps({"ok": True, "risk": self.risk_value, "url": self.page_url})

    def click(self, ref, domains):
        self.calls.append(("click", ref, domains))
        return "ok"

    def type(self, ref, value, submit, domains):
        self.calls.append(("type", ref, value, submit, domains))
        return "ok"

    def screenshot(self, domains):
        self.calls.append(("screenshot", domains))
        return "/tmp/fake-browser.png"

    def close(self):
        self.closed += 1
        self.calls.append(("close",))
        return "ok"


fake = FakeController()
browser.set_controller_for_tests(fake)
browser._chat_id = lambda: "chat-test"
asks = []
ask_decision = True


async def fake_ask(name, arguments, readonly=False, high_risk=True):
    asks.append((name, arguments, high_risk))
    return ask_decision


real_ask_always = at.ask_always
at.ask_always = fake_ask


def enable(value=True, domains=""):
    browser.set_settings(value, domains)
    fake.calls.clear()
    asks.clear()


# Default off: no Tool objects and no browser schemas, not merely a hidden schema.
enable(False)
check("default-off removes every browser tool", not (NAMES & set(tools.list_tools())))
check("default-off removes every browser schema",
      not (NAMES & {(s.get("function") or {}).get("name") for s in tools.schemas()}))

# Enabled registration and a normal open/snapshot/click path.
enable(True)
check("enabled registers all browser tools", NAMES <= set(tools.list_tools()))
check("enabled registers all browser schemas",
      NAMES <= {(s.get("function") or {}).get("name") for s in tools.schemas()})
result = run(browser.browser_open("https://example.com/path?q=not-for-display"))
check("browser_open returns a safe display URL", not hasattr(result, "text")
      and "Opened https://example.com/path" in result and "not-for-display" not in result)
check("browser_open reaches the fake Java controller",
      any(call[0] == "open" for call in fake.calls))
asks.clear()
fake.calls.clear()
result = run(browser.browser_open("https://example.com/delete-account"))
check("destructive URL asks for approval", asks and asks[0][0] == "browser_open")
check("approved destructive URL reaches Java", any(call[0] == "open" for call in fake.calls))
result = run(browser.browser_snapshot())
check("snapshot carries the untrusted-data warning", text(result).startswith(browser.SNAPSHOT_WARNING))
check("snapshot returns the numbered outline", "1. [a] Example" in text(result))
safe_open_title = tools.title("browser_open", {"url": "https://example.com/path?token=do-not-show"})
check("browser open card title strips URL tokens", "do-not-show" not in safe_open_title
      and "https://example.com/path" in safe_open_title)
safe_type_title = tools.title("browser_type", {"ref": "2", "text": "do-not-show-typed-text"})
check("browser type card title omits typed text", "do-not-show-typed-text" not in safe_type_title)
check("history replay title omits browser arguments",
      "do-not-show-replay-text" not in browser.replay_title(
          "browser_type", json.dumps({"ref": "2", "text": "do-not-show-replay-text"})))
asks.clear()
fake.risk_value = "readonly"
result = run(browser.browser_click("1"))
check("plain link also asks because page handlers are untrusted", asks and asks[0][0] == "browser_click")
check("approved ordinary click reaches Java", any(call[0] == "click" for call in fake.calls))

# Unknown and destructive-looking actions fail closed instead of inheriting a safe default.
fake.risk_value = "action"
asks.clear()
fake.calls.clear()
result = run(browser.browser_click("1"))
check("unknown click risk asks for approval", asks and asks[0][0] == "browser_click")
check("approved unknown click reaches Java", any(call[0] == "click" for call in fake.calls))

# High-risk click asks, and a denial prevents the Java action.
fake.risk_value = "login"
asks.clear()
result = run(browser.browser_click("1"))
check("login click asks for approval", asks and asks[0][0] == "browser_click")
check("approved login click reaches Java", any(call[0] == "click" for call in fake.calls))
fake.calls.clear()
asks.clear()
ask_decision = False
result = run(browser.browser_click("1"))
check("denied high-risk click returns an error", hasattr(result, "text") and result.ok is False)
check("denied high-risk click never reaches Java", not any(call[0] == "click" for call in fake.calls))
ask_decision = True

# Risk metadata never forwards query strings, fragments, or credentials to the approval flow.
fake.page_url = "https://user:secret@example.com/login?session=do-not-show#fragment"
_risk_name, safe_page_url = run(browser._risk("1"))
check("risk URL strips credentials, query, and fragment", safe_page_url == "https://example.com/login")
fake.page_url = "https://example.com/"

# Form submit/password approval never includes the typed value in the card arguments.
fake.risk_value = "password"
asks.clear()
fake.calls.clear()
secret_text = "do-not-show-this-value"
result = run(browser.browser_type("2", secret_text, True))
check("password submit asks for approval", asks and asks[0][0] == "browser_type")
check("approval arguments omit typed text", secret_text not in json.dumps(asks))
check("approved type still reaches Java with its input",
      any(call[0] == "type" and call[2] == secret_text for call in fake.calls))

# Typing is never implicitly approved, even for an ordinary field; denial has no side effect.
fake.risk_value = "readonly"
asks.clear()
fake.calls.clear()
result = run(browser.browser_type("2", "ordinary text", False))
check("ordinary typing asks for approval", asks and asks[0][0] == "browser_type")
check("ordinary typing approval omits text", "ordinary text" not in json.dumps(asks))
asks.clear()
fake.calls.clear()
ask_decision = False
result = run(browser.browser_type("2", "must-not-be-typed", False))
check("denied ordinary typing returns an error", hasattr(result, "text") and result.ok is False)
check("denied ordinary typing never reaches Java", not any(call[0] == "type" for call in fake.calls))
ask_decision = True

# Optional domain allowlist: exact host and subdomains work, other hosts fail closed.
enable(True, "example.com")
check("allowlist accepts a subdomain", browser.normalize_url("https://sub.example.com/a") ==
      "https://sub.example.com/a")
check("allowlist normalizes trailing dots", browser.parse_domains(["Example.COM."]) == ["example.com"])
check("allowlist normalizes IDN hosts", browser.parse_domains(["münich.example"]) ==
      ["xn--mnich-kva.example"])
for invalid_domain in ("example.com:443", "https://example.com:443"):
    try:
        browser.parse_domains([invalid_domain])
        check("port-qualified domain is rejected: " + invalid_domain, False)
    except ValueError:
        check("port-qualified domain is rejected: " + invalid_domain, True)
check("URL trailing dot is normalized", browser.normalize_url("https://EXAMPLE.COM./a") ==
      "https://example.com/a")
enable(True, "münich.example")
check("Unicode URL and allowlist use the same IDN form",
      browser.normalize_url("https://münich.example./a") == "https://xn--mnich-kva.example/a")
enable(True, "example.com")
try:
    browser.normalize_url("https://user@example.com/")
    check("embedded URL credentials are rejected", False)
except ValueError:
    check("embedded URL credentials are rejected", True)
try:
    browser.normalize_url("https://evil.example.net/")
    check("allowlist rejects another host", False)
except PermissionError:
    check("allowlist rejects another host", True)
fake.calls.clear()
result = run(browser.browser_open("https://evil.example.net/"))
check("disallowed open returns an error", hasattr(result, "text") and result.ok is False)
check("disallowed open never reaches Java", not any(call[0] == "open" for call in fake.calls))

# Errors and the 30-second wrapper return Result rather than escaping the agent loop.
class ErrorController(FakeController):
    def open(self, url, domains):
        return "Error: synthetic failure"


browser.set_controller_for_tests(ErrorController())
enable(True)
result = run(browser.browser_open("https://example.com/"))
check("Java errors become short Results", hasattr(result, "text") and result.ok is False
      and len(result.text) < 200)


class NavigationErrorController(FakeController):
    def click(self, ref, domains):
        self.calls.append(("click", ref, domains))
        return "Error: domain not allowed"


navigation_controller = NavigationErrorController()
navigation_controller.risk_value = "readonly"
browser.set_controller_for_tests(navigation_controller)
enable(True)
result = run(browser.browser_click("1"))
check("blocked navigation error reaches the agent", hasattr(result, "text")
      and "domain not allowed" in result.text)
browser.set_controller_for_tests(fake)


class LongController(FakeController):
    def snapshot(self, domains):
        return "x" * 9000


browser.set_controller_for_tests(LongController())
enable(True)
result = run(browser.browser_snapshot())
check("snapshot warning and outline stay capped", len(text(result)) <= browser.SNAPSHOT_CAP
      and "truncated" in text(result))


class SlowController(FakeController):
    def snapshot(self, domains):
        time.sleep(0.1)
        return "late"


slow_controller = SlowController()
browser.set_controller_for_tests(slow_controller)
enable(True)
old_timeout = browser.ACTION_TIMEOUT
browser.ACTION_TIMEOUT = 0.01
result = run(browser.browser_snapshot())
browser.ACTION_TIMEOUT = old_timeout
check("timeout becomes a short Result", hasattr(result, "text") and "timed out" in result.text)
check("timeout requests Java cancellation", slow_controller.cancels > 0)

# A worker abandoned by the transport timeout must not start a queued Java action.
browser.set_controller_for_tests(fake)
fake.calls.clear()
cancelled = threading.Event()
cancelled.set()
cancelled_result = browser._invoke("open", ("https://example.com/",), cancelled)
check("cancelled worker never reaches Java", "timed out" in cancelled_result
      and not any(call[0] == "open" for call in fake.calls))


class BlockingSetChatController(FakeController):
    def __init__(self):
        super().__init__()
        self.started = threading.Event()
        self.release = threading.Event()

    def setChat(self, chat, domains):
        self.calls.append(("setChat", chat, domains))
        self.started.set()
        self.release.wait(1)
        return "ok"


blocking_controller = BlockingSetChatController()
browser.set_controller_for_tests(blocking_controller)


async def cancel_during_chat_selection():
    task = asyncio.create_task(browser.browser_snapshot())
    for _ in range(100):
        if blocking_controller.started.is_set():
            break
        await asyncio.sleep(0.01)
    task.cancel()
    try:
        await task
    except asyncio.CancelledError:
        pass
    blocking_controller.release.set()
    await asyncio.sleep(0.1)


run(cancel_during_chat_selection())
check("cancellation during setChat suppresses the later action",
      not any(call[0] == "snapshot" for call in blocking_controller.calls))
check("STOP requests Java cancellation", blocking_controller.cancels > 0)
browser.set_controller_for_tests(fake)

# Settings disable destroys the page; close is idempotent and boot exposes both forwarders.
browser.set_controller_for_tests(fake)
fake.closed = 0
browser.set_settings(False, "")
check("disabling settings destroys the browser page", fake.closed > 0)
check("disabled settings remove browser tools again", not (NAMES & set(tools.list_tools())))
check("browser settings forwarders exist", callable(boot.browser_settings)
      and callable(boot.browser_set_settings))
check("browser settings forwarders are self-checked",
      "browser_settings" in boot.JAVA_SURFACE and "browser_set_settings" in boot.JAVA_SURFACE)
check("browser tools defer to their internal approval flow", NAMES <= at._OWN_ASK)
check("Python transport grace follows the Java deadline", browser.ACTION_TIMEOUT > 30)

# The bridge is a final backstop for live and replayed cards, not just the title hook.
class RecordingSink:
    def __init__(self):
        self.rows = []

    def toolStart(self, ident, tool, shown):
        self.rows.append((ident, tool, shown))


old_sink = bridge.sink
recording_sink = RecordingSink()
try:
    bridge.sink = recording_sink
    bridge.tool_start("card", "browser_type", "raw-secret-from-a-caller")
    check("bridge never forwards raw browser card arguments",
          recording_sink.rows and "raw-secret-from-a-caller" not in recording_sink.rows[0][2])
    bridge.sink = None
    check("high-risk approval fails closed without a card",
          run(real_ask_always("browser_type", {})) is False)
finally:
    bridge.sink = old_sink

# Any settings edit invalidates the page, including an enabled allowlist change.
browser.set_controller_for_tests(fake)
fake.closed = 0
browser.set_settings(True, "example.com")
check("allowlist changes destroy the current page", fake.closed > 0)

# Host-side invariants for the Android lifecycle code. These are not device tests; the
# on-device service/WebView checklist remains in docs/PROGRESS.md.
controller_source = (Path(ROOT) / "app/src/main/java/ai/agentzero/a0lite/BrowserController.java").read_text()
service_source = (Path(ROOT) / "app/src/main/java/ai/agentzero/a0lite/BrowserService.java").read_text()
check("service stop retains a reopenable controller",
      "BrowserController.serviceStopped()" in service_source
      and "BrowserController.destroyActive()" not in service_source)
check("Java timeout invalidates the old page", "invalidateAfterTimeout()" in controller_source
      and "nextPageGeneration()" in controller_source)
check("screenshot output is bounded and OOM-safe",
      "SCREENSHOT_MAX_DIMENSION = 2048" in controller_source and "OutOfMemoryError" in controller_source)
check("actions do not reinject and reset the ref closure", "evaluate(snapshotJs()" not in controller_source)
check("page actions use a per-document capability dispatcher",
      "__a0BrowserCall" in controller_source and "UUID.randomUUID()" in controller_source)
check("screenshot never records an unbounded full-page Picture", "webView.capturePicture(" not in controller_source)
check("service stop/reopen has generation and opening guards",
      "keepAliveGeneration" in service_source and "isOpening()" in service_source)

print(f"browser_control {'PASS' if not failures else 'FAIL'} -- {passed} passed, {failures} failed")
sys.exit(1 if failures else 0)
