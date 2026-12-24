#!/usr/bin/env python3
"""Host tests for the Terminal page's Python backend, a0lite_android/term_ui.py.

Runs real shell commands through the same module the app's Java code calls, against a
throwaway HOME and workspace: output and exit codes, cwd persistence, quoting and
multiline scripts, the refusal while a command runs, input to a waiting program,
stop / reset / clear, the poll cursor, the transcript bounds and the boot forwarders.
Standard library only, no Android, no network.

Run from the repository root:
  python tools/test_terminal_ui.py
"""

import json
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import traceback
from contextlib import suppress

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python"))
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python", "a0lite"))

# HOME is the app's private dir (the workspace is HOME/workspace): throwaway, before any import.
HOME_DIR = tempfile.mkdtemp(prefix="a0lite-term-home-")
WORKSPACE = os.path.join(HOME_DIR, "workspace")
os.makedirs(WORKSPACE)
os.environ["HOME"] = HOME_DIR
os.environ["A0LITE_HOME"] = HOME_DIR
os.chdir(WORKSPACE)

from a0lite_android import boot, term_ui  # noqa: E402


class HostTerminalEngine:
    """Host test double for the Java TerminalEngine singleton."""

    def __init__(self, workspace):
        self.workspace = workspace
        self.ready = True
        self.reason = "ready"
        self.force_busy = False
        self._lock = threading.RLock()
        self._proc = None
        self._running = False
        self._output = ""
        self._offset = 0
        self._exit = -1
        self._timed_out = False
        self._cwd = workspace
        self._reader_done = threading.Event()

    def workspacePath(self):
        return self.workspace

    def isReady(self):
        return self.ready

    def readinessReason(self):
        return self.reason

    def terminalRunning(self):
        return self._running or self.force_busy

    def beginTerminal(self, command, cwd, timeout_ms):
        with self._lock:
            if self._running or self.force_busy or not self.ready:
                return False
            self._output = ""
            self._offset = 0
            self._exit = -1
            self._timed_out = False
            self._cwd = cwd or self.workspace
            script = "set +e\n" + str(command) + "\nrc=$?\nprintf '__A0_CWD__%s\\n' \"$PWD\"\nexit $rc\n"
            self._reader_done.clear()
            try:
                proc = subprocess.Popen(
                    ["/bin/sh", "-c", script], cwd=self._cwd, stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True, bufsize=0)
            except Exception as e:
                self._output = f"[Terminal failed: {e}]\n"
                self._exit = 127
                return False
            self._proc = proc
            self._running = True
        threading.Thread(target=self._read, args=(proc,), daemon=True).start()
        threading.Thread(target=self._wait, args=(proc, timeout_ms), daemon=True).start()
        return True

    def _read(self, proc):
        try:
            while True:
                chunk = proc.stdout.read(4096)
                if not chunk:
                    break
                with self._lock:
                    if len(self._output) < 1024 * 1024:
                        room = 1024 * 1024 - len(self._output)
                        self._output += chunk[:room].decode("utf-8", "replace")
        except Exception:
            pass
        finally:
            self._reader_done.set()

    def _kill(self, proc):
        with suppress(OSError):
            os.killpg(os.getpgid(proc.pid), signal.SIGKILL)
        with suppress(OSError):
            proc.kill()

    def _wait(self, proc, timeout_ms):
        code = -1
        try:
            try:
                code = proc.wait(timeout=timeout_ms / 1000.0)
            except subprocess.TimeoutExpired:
                self._timed_out = True
                self._kill(proc)
                proc.wait(timeout=2.0)
                code = -1
            self._reader_done.wait(2.0)
        except Exception:
            code = -1
        with self._lock:
            at = self._output.rfind("__A0_CWD__")
            if at >= 0:
                found = self._output[at + 10:].strip().split("\n", 1)[0]
                if found:
                    self._cwd = found
            self._exit = code
            self._running = False
            self._proc = None

    def pollTerminal(self):
        with self._lock:
            all_text = self._output
            delta = all_text[min(self._offset, len(all_text)):]
            self._offset = len(all_text)
            marker = delta.rfind("__A0_CWD__")
            if marker >= 0:
                delta = delta[:marker]
            return json.dumps({
                "running": self._running, "output": delta,
                "exit": None if self._running else self._exit,
                "timed_out": self._timed_out, "cwd": self._cwd,
            })

    def inputTerminal(self, text):
        with self._lock:
            if self._proc is None or not self._running:
                return False
            try:
                self._proc.stdin.write((text or "").encode("utf-8"))
                self._proc.stdin.flush()
                return True
            except Exception:
                return False

    def cancelTerminal(self):
        with self._lock:
            if self._proc is None or not self._running:
                return False
            self._timed_out = False
            self._kill(self._proc)
            return True


ENGINE = HostTerminalEngine(WORKSPACE)
term_ui.set_engine_for_tests(ENGINE)

failures = 0
passed = 0


def check(name, ok, detail=""):
    global failures, passed
    if ok:
        passed += 1
        print("ok   " + name)
    else:
        failures += 1
        print("FAIL " + name + (("  -- " + str(detail)[:300]) if detail else ""))


def state(since=0):
    """One term_poll answer, parsed."""
    return json.loads(term_ui.term_poll(since))


def wait_idle(timeout=10.0):
    """Poll until no command runs (or the timeout passes): the last state."""
    end = time.monotonic() + timeout
    while True:
        st = state(0)
        if not st["running"] or time.monotonic() >= end:
            return st
        time.sleep(0.03)


def run(command, timeout=10.0):
    """Run one command to its end: (the term_exec answer, the entries it added)."""
    before = state(0)["seq"]
    result = json.loads(term_ui.term_exec(command))
    if not result.get("ok"):
        return result, []
    st = wait_idle(timeout)
    return result, [e for e in st["entries"] if e["i"] > before]


def out(entries):
    return "".join(e["t"] for e in entries if e["k"] == "out")


def notes(entries):
    return [e["t"] for e in entries if e["k"] == "note"]


def kinds(entries):
    return [e["k"] for e in entries]


def same_path(a, b):
    return os.path.normcase(os.path.realpath(str(a))) == os.path.normcase(os.path.realpath(str(b)))


def part_echo():
    res, new = run("echo hello")
    check("exec starts a command", res.get("ok") is True, res)
    check("cmd entry comes first", kinds(new)[:1] == ["cmd"], kinds(new))
    check("cmd entry holds the command text", bool(new) and new[0]["t"] == "echo hello", new[:1])
    check("echo output is one out entry", kinds(new) == ["cmd", "out"], kinds(new))
    check("echo output text", out(new) == "hello\n", repr(out(new)))
    check("exit 0 adds no note", notes(new) == [], notes(new))

    res, new = run("echo out; echo err 1>&2")
    check("stdout and stderr are both captured", out(new) == "out\nerr\n", repr(out(new)))

    res, new = run("printf 'no newline'")
    check("unterminated output is flushed at the end", out(new) == "no newline", repr(out(new)))

    res, new = run("exit 3")
    check("nonzero exit adds [exit N]", notes(new) == ["[exit 3]"], notes(new))

    res, new = run("false")
    check("a failing command adds [exit 1]", notes(new) == ["[exit 1]"], notes(new))

    res, new = run("printf 'red\\033[31mtext\\033[0m\\n'")
    check("ANSI codes are stripped", out(new) == "redtext\n", repr(out(new)))

    res, new = run("printf '10\\045\\r20\\045\\r100\\045\\n'")
    check("a line redrawn with \\r keeps its last state", out(new) == "100%\n", repr(out(new)))

    res, new = run("echo one\n")
    check("one trailing newline is dropped from the cmd entry", bool(new) and new[0]["t"] == "echo one", new[:1])

    res, new = run("echo after completion")
    check("exec is accepted again after completion", res.get("ok") is True and out(new) == "after completion\n", (res, new))


def part_cwd():
    res, new = run("mkdir -p subdir/deep")
    check("mkdir in the workspace works", res.get("ok") is True and notes(new) == [], (res, notes(new)))

    res, new = run("cd subdir")
    st = state(0)
    check("cd changes the session cwd", same_path(st["cwd"], os.path.join(WORKSPACE, "subdir")), st["cwd"])

    res, new = run("pwd")
    check("the next command runs in the new cwd", out(new).strip().endswith("subdir"), repr(out(new)))

    res, new = run("cd deep")
    res, new = run("pwd")
    check("a nested cd persists too", out(new).strip().endswith("deep"), repr(out(new)))

    res, new = run("cd ../..")
    st = state(0)
    check("cd back returns to the workspace", same_path(st["cwd"], WORKSPACE), st["cwd"])

    res, new = run("cd subdir; exit 4")
    st = state(0)
    check("exit inside the command keeps the old cwd", same_path(st["cwd"], WORKSPACE), st["cwd"])
    check("exit inside the command still reports the code", notes(new) == ["[exit 4]"], notes(new))


def part_quoting():
    res, new = run("for i in 1 2 3; do echo $i; done")
    check("a for loop runs", out(new) == "1\n2\n3\n", repr(out(new)))

    res, new = run("echo 'single quoted' && echo \"double quoted\"")
    check("single and double quotes survive", out(new) == "single quoted\ndouble quoted\n", repr(out(new)))

    res, new = run("x=5\nif [ $x -eq 5 ]; then\n  echo \"multi $x\"\nfi")
    check("a multiline script runs", out(new) == "multi 5\n", repr(out(new)))

    res, new = run("printf '%s\\n' 'a  b' | cat")
    check("spaces inside quotes survive", out(new) == "a  b\n", repr(out(new)))


def part_backend():
    before = state(0)["seq"]
    ENGINE.ready = False
    ENGINE.reason = "rootfs missing"
    res = json.loads(term_ui.term_exec("echo host-shell-must-not-run"))
    check("not-ready backend returns an explicit error",
          res.get("ok") is False and "not ready" in res.get("error", "") and "rootfs missing" in res.get("error", ""), res)
    st = state(0)
    new = [e for e in st["entries"] if e["i"] > before]
    check("not-ready backend does not silently run the host shell",
          out(new) == "" and st["running"] is False and kinds(new) == [], (kinds(new), out(new), st["running"]))
    ENGINE.ready = True
    ENGINE.reason = "ready"
    res, new = run("echo engine-recovered")
    check("the engine runs once ready again", res.get("ok") is True and out(new) == "engine-recovered\n", (res, out(new)))

    ENGINE.force_busy = True
    before = state(0)["seq"]
    res = json.loads(term_ui.term_exec("echo busy-nope"))
    check("busy backend returns an explicit error",
          res.get("ok") is False and "busy" in res.get("error", ""), res)
    new = [e for e in state(0)["entries"] if e["i"] > before]
    check("busy refusal leaves no executed-command row", kinds(new) == [], new)
    ENGINE.force_busy = False

    term_ui.set_engine_for_tests(None)
    before = state(0)["seq"]
    res = json.loads(term_ui.term_exec("echo unavailable-nope"))
    check("missing backend returns an explicit error",
          res.get("ok") is False and "not available" in res.get("error", ""), res)
    st = state(0)
    new = [e for e in st["entries"] if e["i"] > before]
    check("missing backend never falls back to a host shell",
          out(new) == "" and st["running"] is False and kinds(new) == [], new)
    term_ui.set_engine_for_tests(ENGINE)


def part_refusal():
    for blank in ("", "   ", "\t \n", "\n"):
        res = json.loads(term_ui.term_exec(blank))
        check("blank command refused: " + repr(blank), res == {"ok": False, "error": "empty command"}, res)
    res = json.loads(term_ui.term_exec(None))
    check("None is refused as an empty command", res == {"ok": False, "error": "empty command"}, res)

    res = json.loads(term_ui.term_exec("sleep 30"))
    check("sleep starts", res.get("ok") is True, res)
    again = json.loads(term_ui.term_exec("echo nope"))
    check("exec while a command runs is refused", again == {"ok": False, "error": "a command is still running"}, again)
    check("poll says running", state(0)["running"] is True)

    res, new = run("echo never runs")
    check("the refused command left no entry", new == [], new)
    res = json.loads(term_ui.term_exec("echo still refused"))
    check("still refused while sleep runs", res.get("ok") is False and res.get("error") == "a command is still running", res)

    before = state(0)["seq"]
    started = time.monotonic()
    stop = json.loads(term_ui.term_stop())
    elapsed = time.monotonic() - started
    check("stop returns ok true", stop == {"ok": True}, stop)
    check("stop returns within its grace period", elapsed < 6.0, round(elapsed, 2))
    st = wait_idle(6.0)
    check("the stopped command is no longer running", st["running"] is False, st["running"])
    check("term_stop took the sleep away", time.monotonic() - started < 8.0, round(time.monotonic() - started, 2))
    new = [e for e in st["entries"] if e["i"] > before]
    check("stop notes [stopped], not an exit code", "[stopped]" in notes(new) and "[exit 30]" not in notes(new), notes(new))
    check("stop with nothing running is false", json.loads(term_ui.term_stop()) == {"ok": False})


def part_input():
    res = json.loads(term_ui.term_input("nobody"))
    check("input with nothing running is refused", res == {"ok": False, "error": "nothing is running"}, res)

    before = state(0)["seq"]
    res = json.loads(term_ui.term_exec("read x; echo \"got $x\""))
    check("the read command starts", res.get("ok") is True, res)
    sent = None
    for _ in range(100):
        sent = json.loads(term_ui.term_input("hello"))
        if sent.get("ok"):
            break
        time.sleep(0.05)
    check("term_input accepts a line", sent == {"ok": True}, sent)
    st = wait_idle(10.0)
    new = [e for e in st["entries"] if e["i"] > before]
    check("the waiting program received the input", out(new) == "got hello\n", repr(out(new)))
    check("the input is recorded without its newline",
          any(e["k"] == "in" and e["t"] == "hello" for e in new), new)


def part_poll_clear():
    st = state(0)
    nums = [e["i"] for e in st["entries"]]
    check("entries come in increasing order", nums == sorted(nums) and len(set(nums)) == len(nums), nums[:8])
    check("seq is the highest entry number", st["seq"] == (nums[-1] if nums else 0), (st["seq"], nums[-1:]))

    seq0 = st["seq"]
    res, new = run("echo cursor")
    st = state(0)
    check("seq grows with every entry",
          st["seq"] == seq0 + len(new) and st["seq"] > seq0, (seq0, st["seq"], len(new)))

    cursor = st["seq"]
    res, new = run("echo later")
    tail = state(cursor)
    check("since returns only newer entries",
          [e["i"] for e in tail["entries"]] == [e["i"] for e in new] and all(e["i"] > cursor for e in tail["entries"]),
          tail["entries"])
    check("since = seq returns nothing", state(state(0)["seq"])["entries"] == [])
    check("poll accepts a string cursor", state(str(cursor))["entries"] == tail["entries"], cursor)
    check("poll accepts None, garbage and float cursors",
          state(None)["entries"] == state(0)["entries"] and state("garbage")["entries"] == state(0)["entries"]
          and state("3.9")["entries"] == state(0)["entries"] and state(-5)["entries"] == state(0)["entries"])

    st = state(0)
    cl = json.loads(term_ui.term_clear())
    check("clear returns ok and the last number", cl == {"ok": True, "seq": st["seq"]}, cl)
    st2 = state(0)
    check("clear empties the entries", st2["entries"] == [], st2["entries"][:3])
    check("clear keeps seq", st2["seq"] == st["seq"], (st2["seq"], st["seq"]))
    res, new = run("echo after clear")
    check("entry numbers keep counting after clear", bool(new) and new[0]["i"] == st["seq"] + 1, new[:1])
    check("poll(0) is the full transcript", len(state(0)["entries"]) == len(new))


def part_reset():
    run("mkdir -p subdir")
    run("cd subdir")
    check("cwd moved into subdir", same_path(state(0)["cwd"], os.path.join(WORKSPACE, "subdir")), state(0)["cwd"])
    before = state(0)["seq"]
    rst = json.loads(term_ui.term_reset())
    check("reset returns ok and the workspace cwd",
          rst.get("ok") is True and same_path(rst.get("cwd", ""), WORKSPACE), rst)
    st = state(0)
    check("reset put the poll cwd back", same_path(st["cwd"], WORKSPACE), st["cwd"])
    new = [e for e in st["entries"] if e["i"] > before]
    check("reset notes [new session]", "[new session]" in notes(new), notes(new))
    check("reset keeps the transcript", len(st["entries"]) > len(new) and len(st["entries"]) > 0, len(st["entries"]))

    res, new = run("pwd")
    check("a command after reset runs in the workspace", out(new).strip().endswith("workspace"), repr(out(new)))

    res = json.loads(term_ui.term_exec("sleep 30"))
    check("sleep starts for reset", res.get("ok") is True, res)
    before = state(0)["seq"]
    rst = json.loads(term_ui.term_reset())
    st = state(0)
    check("reset stops a running command", rst.get("ok") is True and st["running"] is False, (rst, st["running"]))
    new = [e for e in st["entries"] if e["i"] > before]
    check("reset after a running command notes [stopped] and [new session]",
          "[stopped]" in notes(new) and "[new session]" in notes(new), notes(new))
    check("reset cwd is the workspace after a running command", same_path(st["cwd"], WORKSPACE), st["cwd"])


def part_bounds():
    res, new = run("yes 0123456789 | head -n 50000", timeout=30.0)
    check("a big output command ends", res.get("ok") is True and state(0)["running"] is False, res)
    out_total = sum(len(e["t"]) for e in new if e["k"] == "out")
    check("one command's output is capped at 200000 chars", out_total == term_ui._CMD_CAP, out_total)
    check("the cap is noted once", notes(new).count("[output truncated]") == 1, notes(new)[:5])
    total = sum(len(e["t"]) for e in state(0)["entries"])
    check("the transcript stays under 400000 chars", total <= term_ui._KEEP_CHARS, total)

    res, new = run("yes 0123456789 | head -n 50000", timeout=30.0)
    st = state(0)
    total = sum(len(e["t"]) for e in st["entries"])
    check("a second big command still keeps the transcript bounded", total <= term_ui._KEEP_CHARS, total)
    nums = [e["i"] for e in st["entries"]]
    check("entry numbers stay increasing after trimming",
          nums == sorted(nums) and bool(nums) and nums[0] > 1, nums[:3])
    check("the newest entry is kept", bool(st["entries"]) and st["entries"][-1]["i"] == st["seq"], st["entries"][-1:])


def part_boot():
    names = ("term_exec", "term_input", "term_stop", "term_reset", "term_clear", "term_poll")
    missing = [n for n in names if n not in boot.JAVA_SURFACE or not callable(getattr(boot, n, None))]
    check("boot.JAVA_SURFACE lists the term_* forwarders", missing == [], missing)

    def parsed(raw):
        try:
            return isinstance(raw, str), json.loads(raw)
        except Exception:
            return False, None

    ok, shape = parsed(boot.term_exec(""))
    check("boot.term_exec('') is a JSON refusal", ok and shape == {"ok": False, "error": "empty command"}, shape)
    ok, shape = parsed(boot.term_exec(None))
    check("boot.term_exec(None) is a JSON refusal", ok and shape.get("ok") is False, shape)
    ok, shape = parsed(boot.term_input("x"))
    check("boot.term_input with nothing running", ok and shape == {"ok": False, "error": "nothing is running"}, shape)
    ok, shape = parsed(boot.term_input(None))
    check("boot.term_input(None) parses", ok and shape.get("ok") is False, shape)
    ok, shape = parsed(boot.term_stop())
    check("boot.term_stop with nothing running", ok and shape == {"ok": False}, shape)
    for arg in (0, "0", "", None, "garbage", -1, 10 ** 12, {}):
        ok, shape = parsed(boot.term_poll(arg))
        check("boot.term_poll(" + repr(arg) + ") has the poll shape",
              ok and set(shape) == {"running", "cwd", "seq", "entries"}, shape if not ok else list(shape))
    ok, shape = parsed(boot.term_poll())
    check("boot.term_poll() works with no argument", ok and set(shape) == {"running", "cwd", "seq", "entries"}, shape)
    ok, shape = parsed(boot.term_clear())
    check("boot.term_clear returns ok and an int seq",
          ok and shape.get("ok") is True and isinstance(shape.get("seq"), int), shape)
    ok, shape = parsed(boot.term_reset())
    check("boot.term_reset returns ok and the workspace",
          ok and shape.get("ok") is True and same_path(shape.get("cwd", ""), WORKSPACE), shape)
    ok, shape = parsed(boot.term_exec("echo through boot"))
    check("boot.term_exec runs a command", ok and shape == {"ok": True}, shape)
    st = wait_idle(10.0)
    check("boot.term_poll sees the output",
          any(e["k"] == "out" and e["t"] == "through boot\n" for e in st["entries"]), st["entries"][-3:])


def main():
    part_backend()
    part_echo()
    part_cwd()
    part_quoting()
    part_refusal()
    part_input()
    part_poll_clear()
    part_reset()
    part_bounds()
    part_boot()
    print("test_terminal_ui " + ("PASS" if failures == 0 else "FAIL (%d)" % failures)
          + " -- %d passed, %d failed" % (passed, failures))
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    code = 1
    try:
        code = main()
    except Exception:
        traceback.print_exc()
    finally:
        try:
            term_ui.term_stop()
        except Exception:
            pass
        shutil.rmtree(HOME_DIR, ignore_errors=True)
    sys.exit(code)
