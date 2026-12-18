#!/usr/bin/env python3
"""Host tests for the token-budget work (run with python3 tools/test_token_budgets.py).

Covers: old tool results cut on the wire while history keeps them in full, the
newest-tool-result full cap, old images reduced to a note with only the newest
riding the wire, the compaction estimate counting images, the AGENTS.md context
cap, and the connector description cap. Standard library only, no network, no
Android.
"""

import asyncio
import json
import os
import sys
import tempfile
from pathlib import Path

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python"))
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python", "a0lite"))

os.environ["HOME"] = tempfile.mkdtemp(prefix="a0lite-home-")
os.environ["A0LITE_HOME"] = os.environ["HOME"]

failures = []


def check(name, condition, detail=""):
    if condition:
        print("PASS %s" % name)
    else:
        failures.append(name)
        print("FAIL %s %s" % (name, detail))


def image_message(text):
    return {"role": "user", "content": [
        {"type": "text", "text": text},
        {"type": "image_url", "image_url": {"url": "data:image/png;base64," + "A" * 40000}},
    ]}


def big_tool_result(chars, call_id="call_1"):
    return {"role": "tool", "tool_call_id": call_id, "content": "x" * chars}


def main():
    from extensions import android, compact, context

    # --- wire shortening of old tool results -----------------------------------
    shorten = android._shorten_output
    check("newest small result untouched", shorten("short", 0) == "short")
    long_full = "y" * 9000
    cut = shorten(long_full, 0)
    check("newest result above the full cap is cut",
          len(cut) < len(long_full) and "kept in full" in cut, "len=%d" % len(cut))
    check("newest result under the full cap untouched", shorten("z" * 8000, 0) == "z" * 8000)
    old = shorten("q" * 5000, 10)
    check("old result cut to the 2K cap", len(old) < 3000 and "kept in full" in old)
    gone = shorten("q" * 5000, android._TOOL_DROP + 1)
    check("ancient result dropped to one line", "dropped" in gone and len(gone) < 100)
    check("ancient short result untouched", shorten("tiny", android._TOOL_DROP + 1) == "tiny")

    # --- old images reduced on the wire ----------------------------------------
    messages = [image_message("first"), {"role": "user", "content": "middle"},
                {"role": "assistant", "content": "hi"},
                image_message("second"), {"role": "user", "content": "now"}]
    changed = android._shorten_images(messages)
    check("images shortened changed the list", changed)
    first = messages[0]["content"]
    check("old image replaced by a note",
          not any(isinstance(p, dict) and p.get("type") == "image_url" for p in first)
          and android._IMG_NOTE in json.dumps(first))
    newest = messages[3]["content"]
    check("newest image message kept in full",
          any(isinstance(p, dict) and p.get("type") == "image_url" for p in newest))
    plain = [m for m in messages if m["role"] == "user" and isinstance(m["content"], str)]
    check("text-only messages untouched", plain[0]["content"] == "middle")

    messages = [{"role": "user", "content": "no images here"}]
    check("no images means no change", not android._shorten_images(messages))

    # --- compaction estimate counts images --------------------------------------
    msgs = [image_message("look"), {"role": "user", "content": "hello"}]
    without = compact.estimate([{"role": "user", "content": "hello"}])
    with_img = compact.estimate(msgs)
    check("estimate counts each image flat",
          with_img >= without + compact.IMAGE_TOKENS // 2 and with_img < without + compact.IMAGE_TOKENS * 4,
          "without=%d with=%d" % (without, with_img))
    huge = [{"role": "user", "content": "look", "extra": "data:image/png;base64," + "B" * 500000}]
    est = compact.estimate(huge)
    check("image bytes do not bill as text tokens", est < 10_000, "est=%d" % est)

    # --- AGENTS.md context cap ---------------------------------------------------
    check("small file not capped", context._capped("AGENTS.md", "rules") == "rules")
    big = "r" * (context.CAP + 5000)
    capped = context._capped("AGENTS.md", big)
    check("huge instructions file capped with a note",
          len(capped) < context.CAP + 300 and "truncated" in capped)
    check("cap keeps the beginning", capped.startswith("rrrr"))

    # --- connector description cap -----------------------------------------------
    from extensions import android_connectors as ac
    fake = {"qualifiedName": "connector__search",
            "description": "d" * 5000,
            "schema": {"type": "object", "properties": {}}}
    class _FakeStore:
        def exposed_tools(self):
            return [fake]
    ac._store = _FakeStore()
    call = type("Call", (), {})()
    call.result = []
    ac.connector_schemas(call)
    desc = call.result[0]["function"]["description"]
    check("connector description capped", len(desc) <= ac._DESC_CAP + 2 and desc.startswith("ddd"))
    fake["description"] = "tiny"
    call.result = []
    ac.connector_schemas(call)
    check("short connector description untouched", call.result[0]["function"]["description"] == "tiny")

    print()
    if failures:
        print("FAILED: %d (%s)" % (len(failures), ", ".join(failures)))
        return 1
    print("All token-budget tests passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
