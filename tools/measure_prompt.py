#!/usr/bin/env python3
"""Measure the first-request system prompt of three sample messages, by section, plus per-tool schema sizes.

Read-only measurement: boots the extensions in throwaway HOME/A0LITE_HOME/workspace temp dirs,
pins the Android device-tool probe to a typical device (toybox + mksh, no bash/python3/node, no PTY)
so the numbers match the app, and prints character counts. Nothing outside the temp dirs is written.
"""
import json
import os
import shutil
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PY = str(ROOT / "app" / "src" / "main" / "python")
A0 = str(Path(PY) / "a0lite")
WORKDIR = os.getcwd()

home = tempfile.mkdtemp(prefix="a0-measure-home-")
ws = tempfile.mkdtemp(prefix="a0-measure-ws-")
os.environ["HOME"] = home
os.environ["A0LITE_HOME"] = os.path.join(home, ".a0lite")
os.environ["A0LITE_VERSION"] = "measure"
os.makedirs(os.path.join(home, ".a0lite"), exist_ok=True)
os.chdir(ws)
sys.path.insert(0, PY)
sys.path.insert(0, A0)
sys.argv = ["a0"]

import extensions.android as android  # noqa: E402

PROBE = {
    "version": "measure",
    "available": ["sh", "ls", "cat", "grep", "find", "head", "tail", "sed", "awk",
                  "curl", "wget", "mksh", "cp", "mv", "rm", "wc", "tar", "sleep", "date"],
    "missing": ["bash", "python3", "node"],
    "pty": False,
}
android._probe_cache = dict(PROBE)

from core import config, extensions  # noqa: E402

extensions.load([])

from extensions import agent, android_builtin, chat, tools  # noqa: E402

SAMPLES = ["hello", "list files in Downloads", "fix this bug"]

# Section name -> category label used in the summary table.
ENV_NAMES = ("android", "device_tools")


def safe_label(text: str) -> str:
    return text.encode("ascii", "replace").decode("ascii")


def measure(msg: str):
    # Mirror one first message in a fresh chat: clear per-chat playbook state, then classify.
    if hasattr(android_builtin, "_attached"):  # older per-chat cache (chat.meta holds state now)
        android_builtin._attached.clear()
    chat.meta.clear()
    chat.meta["id"] = "measure"
    call = type("C", (), {"args": (msg,), "result": None})()
    android_builtin._on_message(call)
    prompt = agent.system_prompt()
    parts = agent.sections()
    assert prompt == agent.system_prompt(parts), f"sections() not stable for {msg!r}"
    return prompt, parts


def section_wrapped(name: str, text: str) -> int:
    """Chars a section takes in the system prompt, `\\n\\n<name>\\n` + text + `\\n</name>` included."""
    return len(agent.section(name, text))


def print_table(rows, label_header="label", value_header="chars"):
    """rows: list of (label, value, detail or "")."""
    width = max([len(label_header), *(len(r[0]) for r in rows)])
    vwidth = max([len(value_header), *(len(str(r[1])) for r in rows)])
    print(f"  {label_header:<{width}}  {value_header:>{vwidth}}")
    for label, value, detail in rows:
        line = f"  {label:<{width}}  {str(value):>{vwidth}}"
        if detail:
            line += f"   {detail}"
        print(line)


def category_rows(sections: list[tuple[str, str]], base_len: int):
    """Group the prompt into reporting categories; every section lands in exactly one row."""
    wrapped = {name: section_wrapped(name, text) for name, text in sections}
    order = [name for name, _ in sections]
    rows = [("system.md (base prompt)", base_len, "no <section> wrapper")]

    def add(label, value, detail=""):
        if value:
            rows.append((label, value, detail))

    add("CORE (a0lite_instructions)", wrapped.get("a0lite_instructions", 0))
    env = sum(wrapped.get(n, 0) for n in ENV_NAMES)
    if env:
        detail = " + ".join(f"{n} {wrapped[n]}" for n in ENV_NAMES if n in wrapped)
        add("env/device_tools", env, f"({detail})")
    add("context", wrapped.get("context", 0))
    add("Tools line (tools)", wrapped.get("tools", 0))
    skip = {"a0lite_instructions", "context", "tools", *ENV_NAMES}
    for name in order:
        if name in skip:
            continue
        label = f"playbook: {name}" if name.startswith("a0lite_") else f"other: {name}"
        add(label, wrapped[name])
    return rows


def run():
    print("measure_prompt.py: first-request system prompt breakdown (read-only)")
    print(f"repo: {ROOT}")
    print(f"throwaway workspace: {ws}")
    print(f"pinned device probe: available={len(PROBE['available'])} missing={','.join(PROBE['missing'])} pty={PROBE['pty']}")

    base_text = config.prompt("system")
    base_len = len(base_text)
    schema_snapshots = []
    hello_contributors = None
    totals = {}

    for msg in SAMPLES:
        prompt, parts = measure(msg)
        total = len(prompt)
        totals[msg] = total
        sections = list(parts.items())
        section_total = sum(section_wrapped(name, text) for name, text in sections)
        print()
        print(f'=== message: "{safe_label(msg)}" ===')
        print(f"first-request system prompt: {total} chars")
        print()
        print("parts (prompt order; section rows show text + <name> wrapper = what the prompt holds):")
        print(f"  {'label':<32}  {'text':>6}  detail")
        print(f"  {'system.md (base prompt)':<32}  {base_len:>6}  (no wrapper)")
        for name, text in sections:
            wrapped = section_wrapped(name, text)
            label = safe_label(name)
            print(f"  {label:<32}  {len(text):>6}  + {wrapped - len(text)} wrapper = {wrapped}")
        lhs = base_len + section_total
        status = "OK" if lhs == total else "MISMATCH"
        print(f"  sum check: base {base_len} + sections {section_total} = {lhs} == len(system_prompt()) {total}  {status}")
        assert lhs == total, f"sum check failed for {msg!r}: {lhs} != {total}"

        cats = category_rows(sections, base_len)
        cat_total = sum(value for _, value, _ in cats)
        print()
        print("categories (wrappers included; each section in exactly one row):")
        print_table([(safe_label(label), value, detail) for label, value, detail in cats])
        cat_status = "OK" if cat_total == total else "MISMATCH"
        print(f"  sum check: categories {cat_total} == len(system_prompt()) {total}  {cat_status}")
        assert cat_total == total, f"category sum check failed for {msg!r}: {cat_total} != {total}"

        contributors = [("system.md (base prompt)", base_len)] + [
            (f"section {name}", section_wrapped(name, text)) for name, text in sections
        ]
        contributors.sort(key=lambda item: (-item[1], item[0]))
        top5 = contributors[:5]
        print()
        print("top 5 largest contributors: " + ", ".join(f"{safe_label(label)} {chars}" for label, chars in top5))
        if msg == "hello":
            hello_contributors = top5

        schemas = tools.schemas()
        schema_snapshots.append((msg, json.dumps(schemas, sort_keys=True)))

    # Tool schemas: same for every message unless a section/state changed them; verify.
    identical = all(snap == schema_snapshots[0][1] for _, snap in schema_snapshots)
    schemas = tools.schemas()
    per_tool = []
    for schema in schemas:
        fn = schema.get("function") or {}
        name = str(fn.get("name", ""))
        per_tool.append((name, len(json.dumps(schema))))
    per_tool.sort(key=lambda item: (-item[1], item[0]))
    per_tool_sum = sum(chars for _, chars in per_tool)
    whole_list = len(json.dumps(schemas))

    total_label = "TOTAL (sum of per-tool json.dumps)"
    whole_label = "whole list json.dumps(schemas)"
    w = max(len("tool"), len(total_label), len(whole_label), *(len(safe_label(name)) for name, _ in per_tool))
    print()
    print("=== tool schemas: extensions.tools.schemas() (sent in the request's `tools` field, NOT in the system prompt) ===")
    print(f"identical across all {len(SAMPLES)} sample messages: {identical}")
    print(f"tools: {len(schemas)}")
    print(f"  {'tool':<{w}}  {'chars':>6}")
    for name, chars in per_tool:
        print(f"  {safe_label(name):<{w}}  {chars:>6}")
    print(f"  {total_label:<{w}}  {per_tool_sum:>6}")
    print(f"  {whole_label:<{w}}  {whole_list:>6}  ({per_tool_sum} + {whole_list - per_tool_sum} list separators/brackets)")

    print()
    print("system prompt totals per message: " + ", ".join(
        f"{msg!r}={totals[msg]}" for msg in SAMPLES
    ))
    if hello_contributors:
        print("top 5 contributors for \"hello\": " + ", ".join(
            f"{safe_label(label)} {chars}" for label, chars in hello_contributors
        ))


try:
    run()
except Exception:
    os.chdir(WORKDIR)
    shutil.rmtree(home, ignore_errors=True)
    shutil.rmtree(ws, ignore_errors=True)
    raise
else:
    os.chdir(WORKDIR)
    shutil.rmtree(home, ignore_errors=True)
    shutil.rmtree(ws, ignore_errors=True)
