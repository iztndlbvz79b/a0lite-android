"""Plan mode's bash/terminal guard as an ALLOWLIST: bypass attempts must all fail.

Every check here calls the real guard, extensions.android.plan_guard, through the same
hook surface the agent uses (extensions.tools.invoke), so what is tested is what runs.
"""

import asyncio
import os
import sys
import tempfile
import types

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python", "a0lite"))
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"))

from extensions.android import plan_guard, set_mode  # noqa: E402
from extensions.tools import Tool, invoke  # noqa: E402

COUNT = {"pass": 0, "fail": 0}


def guard(tool_name: str, command: str):
    """Run the real plan_guard and return (blocked, message)."""
    call = types.SimpleNamespace(args=(Tool(tool_name, "", {}, None), {"command": command}), result=None)
    plan_guard(call)
    if call.result is None:
        return False, ""
    return True, str(getattr(call.result, "text", ""))


def check(name: str, blocked: bool, tool_name: str, command: str):
    got, message = guard(tool_name, command)
    if got == blocked:
        COUNT["pass"] += 1
        print(f"ok   {COUNT['pass'] + COUNT['fail']} {name}")
    else:
        COUNT["fail"] += 1
        print(f"FAIL {COUNT['pass'] + COUNT['fail']} {name} -- {'blocked' if got else 'allowed'}: {message[:120]}")


def main() -> None:
    set_mode("plan")
    try:
        # --- every allowlisted command still runs -----------------------------------------
        for command in ("ls -la", "cat notes.txt", "head -5 a.log | tail -2", "grep -rn TODO .",
                        "find . -name '*.py'", "wc -l f", "pwd", "echo hello", "date",
                        "env", "which ls", "stat f", "du -sh .", "df", "sort f | uniq",
                        "cut -d: -f1 /etc/passwd", "tr a-z A-Z < f" if os.name != "nt" else "echo ok",
                        "basename /a/b/c", "dirname /a/b/c", "FOO=1 ls", "ls | wc -l",
                        "echo 'a > b' | wc -c", "grep -e 'a;b' file"):
            check(f"allowed: {command}", False, "bash", command)
            check(f"allowed via terminal: {command}", False, "terminal", command)

        # --- plain non-allowlisted commands -----------------------------------------------
        for command in ("rm -rf /", "rm x", "cp a b", "mv a b", "mkdir d", "touch f",
                        "chmod +x f", "dd if=a of=b", "git push", "git commit -m x",
                        "pip install requests", "apt install htop", "kill -9 1",
                        "wget http://x", "curl http://x", "curl -o f http://x",
                        "awk '{print $1}' f", "sed -n 1p f", "perl -e 'print'", "python3 -c 'x'"):
            check(f"blocked: {command}", True, "bash", command)

        # --- redirection ------------------------------------------------------------------
        for command in ("echo hi > f", "echo hi >> f", "ls >out.txt", "cat f < g",
                        "echo hi>file", "echo hi 2> err", "echo x | tee f", "cat f | tee out"):
            check(f"blocked redirect/tee: {command}", True, "bash", command)

        # --- command substitution, sh -c, eval, xargs, source ------------------------------
        for command in ("echo `rm -rf /`", "echo $(rm x)", "`ls`", "sh -c 'ls'",
                        "bash -c ls", "/bin/sh -c ls", "eval ls", "eval 'rm x'",
                        "echo x | xargs rm", "xargs rm < list", "source ~/.profile",
                        ". ~/.profile", "nohup ls", "setsid ls", "timeout 5 ls"):
            check(f"blocked smuggle: {command}", True, "bash", command)

        # --- find's write shapes ------------------------------------------------------------
        for command in ("find . -name x -delete", "find . -exec rm {} ;", "find . -execdir rm {} ;",
                        "find . -ok rm {} ;", "find . -fprintf out.txt x"):
            check(f"blocked find: {command}", True, "bash", command)

        # --- chains with a non-allowlisted part ----------------------------------------------
        for command in ("ls; rm x", "ls && rm x", "ls || rm x", "cat f | rm x",
                        "ls\ncat x > f", "pwd;sh -c ls", "ls & rm x", "ls &\nrm x"):
            check(f"blocked chain: {command!r}", True, "bash", command)

        # --- quoting and whitespace tricks ----------------------------------------------------
        for command in ("rm$IFS-rf$IFS/", "rm -rf$IFS/", '"rm" x', "'rm' x", "r\\m x",
                        "RM x", "Ls;rm x" if False else "ls;rm x", "  rm   x  ",
                        "echo hi;rm x", "$(printf 'rm') x", "cat f;`rm x`",
                        "echo \"hi\";rm x", "ls>out", "echo hi> >(rm x)" if os.name != "nt" else "ls>>out"):
            check(f"blocked trick: {command!r}", True, "bash", command)

        # quoting that is genuinely safe stays allowed (the guard is not dumb)
        check("safe quoting stays allowed", False, "bash", "echo 'hi; rm -rf /'")
        check("quoted redirection stays allowed", False, "bash", "grep 'a>b' file")
        check("unbalanced quotes refused", True, "bash", "echo 'unterminated")
        check("empty command refused in plan", True, "bash", ";")

        # regression: substitution inside DOUBLE quotes expands in real sh, so it is refused
        # (single quotes keep it literal and stay allowed)
        check("double-quoted substitution refused", True, "bash", 'echo "$(touch pwned.txt)"')
        check("double-quoted backtick refused", True, "bash", 'echo "`touch x`"')
        check("single-quoted substitution stays allowed", False, "bash", "echo '$(touch safe.txt)'")
        check("path-qualified name refused", True, "bash", "./cat evil.sh")
        check("path-qualified name refused 2", True, "bash", "/bin/sh -c ls")
        check("env path-qualified refused", True, "bash", "env ./rm -rf /")
    finally:
        set_mode("build")

    # through the real invoke hook, end to end: a blocked call answers instead of running
    async def through_hook():
        set_mode("plan")
        try:
            call = {"function": {"name": "bash", "arguments": "{\"command\": \"echo hi > f\"}"}}
            result = await invoke(Tool("bash", "", {}, None), {"command": "echo hi > f"})
            return str(getattr(result, "text", result))
        finally:
            set_mode("build")

    text = asyncio.run(through_hook())
    if "Plan mode: blocked" in text and "redirection" in text:
        COUNT["pass"] += 1
        print(f"ok   {COUNT['pass'] + COUNT['fail']} invoke hook answers the block")
    else:
        COUNT["fail"] += 1
        print(f"FAIL {COUNT['pass'] + COUNT['fail']} invoke hook answers the block -- got: {text[:120]}")

    print("plan_allowlist " + ("PASS" if COUNT["fail"] == 0 else f"FAIL ({COUNT['fail']})"))
    sys.exit(1 if COUNT["fail"] else 0)


if __name__ == "__main__":
    main()
