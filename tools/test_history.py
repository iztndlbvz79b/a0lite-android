#!/usr/bin/env python3
"""Host tests for the chat-history store (run with python3 tools/test_history.py).

Round trip + redaction on disk, load speed, 500-conversation search, corrupt and
half-written files, index rebuild, deletion scope, rebuild_context trimming and
the interrupted marker. No Android, no network: the module imports cleanly.
"""

import json
import os
import shutil
import sys
import tempfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python"))

from a0lite_android import history  # noqa: E402

TOKEN = "sk-abc123deadbeef"  # the "sk-abc123..." of the spec
BULLETS = "\u2022\u2022\u2022\u2022"
ERROR = {"error": "couldn't load this chat"}

failures = []


def redact(text):
    return text.replace(TOKEN, BULLETS)


def walk_redact(value):
    """The redaction the store must have applied, rebuilt independently here."""
    if isinstance(value, str):
        return redact(value)
    if isinstance(value, dict):
        return {k: walk_redact(v) for k, v in value.items()}
    if isinstance(value, list):
        return [walk_redact(v) for v in value]
    return value


def conv(cid, messages=None, **kw):
    c = {
        "id": cid,
        "title": kw.pop("title", "chat " + cid),
        "created": kw.pop("created", "2025-01-01T00:00:00Z"),
        "updated": kw.pop("updated", "2025-01-01T00:00:00Z"),
        "model": "test-model",
        "thinking": "off",
        "mode": "chat",
        "messages": messages if messages is not None else [],
        "attachments": [],
        "cards": [],
    }
    c.update(kw)
    return c


def run(name, fn):
    base = tempfile.mkdtemp(prefix="hist-test-")
    try:
        fn(base)
        print("ok   " + name)
    except Exception as e:
        failures.append(name)
        msg = ("%s: %s" % (type(e).__name__, e)).encode("ascii", "replace").decode("ascii")
        print("FAIL " + name)
        print("     " + msg[:300])
    finally:
        shutil.rmtree(base, ignore_errors=True)


def t_roundtrip_redact(base):
    c = conv("c1", messages=[
        {"role": "user", "content": "hello, my key is " + TOKEN},
        {"role": "assistant", "content": "noted " + TOKEN + " ok",
         "reasoning": "secret reasoning " + TOKEN},
    ], title="chat about " + TOKEN)
    cid = history.save_conversation(base, c, redact=redact)
    assert cid == "c1"
    with open(os.path.join(base, "conv-c1.json"), "rb") as f:
        raw = f.read()
    with open(os.path.join(base, "index.json"), "rb") as f:
        iraw = f.read()
    assert b"sk-abc123" not in raw, "token leaked into the conv file"
    assert b"sk-abc123" not in iraw, "token leaked into the index"
    loaded = history.load_conversation(base, "c1")
    assert "error" not in loaded
    assert loaded == walk_redact(c), "round trip mismatch"
    entries = history.list_index(base)
    assert len(entries) == 1 and entries[0]["id"] == "c1"
    assert entries[0]["message_count"] == 2
    assert entries[0]["updated"] == "2025-01-01T00:00:00Z"
    assert TOKEN not in entries[0]["title"] and BULLETS in entries[0]["title"]


def t_load_speed_200(base):
    msgs = [{"role": "user" if i % 2 == 0 else "assistant",
             "content": "message %03d " % i + "x" * 180} for i in range(200)]
    history.save_conversation(base, conv("big", messages=msgs))
    t0 = time.perf_counter()
    loaded = history.load_conversation(base, "big")
    dt = time.perf_counter() - t0
    assert "error" not in loaded and len(loaded["messages"]) == 200
    assert dt < 1.0, "load took %.3fs" % dt


def t_search_500(base):
    expect_msg, expect_title = set(), set()
    for i in range(500):
        cid = "k%03d" % i
        title, content = "plain %03d" % i, "hello world %03d" % i
        if i < 8:
            content = "the needle sits here %03d" % i
            expect_msg.add(cid)
        elif i < 11:
            title = "Needle case %03d" % i
            expect_title.add(cid)
        elif i == 11:
            content = "find NeEdLe please"
            expect_msg.add(cid)
        history.save_conversation(base, conv(cid, messages=[
            {"role": "user", "content": content},
            {"role": "assistant", "content": "ok"},
        ], title=title, updated="2025-01-02T00:%02d:00Z" % (i % 60)))
    t0 = time.perf_counter()
    res = history.search(base, "needle")
    dt = time.perf_counter() - t0
    assert dt < 2.0, "search took %.3fs" % dt
    got = {r["id"] for r in res}
    want = expect_msg | expect_title
    assert got == want, "found %d of %d" % (len(got), len(want))
    assert all(set(r) == {"id", "title", "updated", "snippet"} for r in res)
    for r in res:
        if r["id"] in expect_msg:
            assert "needle" in r["snippet"].lower(), "bad snippet"
    assert res[0]["id"] in expect_title, "title hits must come first"


def t_corrupt_garbage(base):
    with open(os.path.join(base, "conv-c9.json"), "wb") as f:
        f.write(b"\x00\x01\x02 not json at all \xff\xfe")
    assert history.load_conversation(base, "c9") == ERROR
    assert history.load_conversation(base, "never-saved") == ERROR


def t_half_written(base):
    with open(os.path.join(base, "conv-h1.json"), "wb") as f:
        f.write(b'{"schema": 1, "conversation": {"id": "h1", "messages": '
                b'[{"role": "user", "content": "hello wor')
    assert history.load_conversation(base, "h1") == ERROR


def t_index_rebuild(base):
    history.save_conversation(base, conv("m1", messages=[{"role": "user", "content": "a"}],
                                         updated="2025-01-01T00:00:01Z"))
    history.save_conversation(base, conv("m2", messages=[
        {"role": "user", "content": "b"}, {"role": "assistant", "content": "c"}],
        updated="2025-01-01T00:00:02Z"))
    history.save_conversation(base, conv("m3", messages=[{"role": "user", "content": "d"}],
                                         updated="2025-01-01T00:00:03Z"))
    with open(os.path.join(base, "conv-m2.json"), "wb") as f:
        f.write(b"\x00 garbage bytes")
    with open(os.path.join(base, "index.json"), "wb") as f:
        f.write(b"{definitely not json")
    entries = history.list_index(base)
    assert [e["id"] for e in entries] == ["m3", "m1"], str(entries)
    assert all(set(e) == {"id", "title", "created", "updated", "model",
                          "message_count", "pinned"} for e in entries)
    with open(os.path.join(base, "index.json")) as f:
        assert [e["id"] for e in json.load(f)["conversations"]] == ["m3", "m1"]


def t_delete_scope(base):
    history.save_conversation(base, conv("d1", messages=[
        {"role": "user", "content": "wrote results to workspace/out.txt"}]))
    history.save_conversation(base, conv("d2", messages=[{"role": "user", "content": "stay"}]))
    photos_d1 = os.path.join(base, "photos", "d1")
    os.makedirs(os.path.join(photos_d1, "sub"))
    for rel in ("pic.jpg", os.path.join("sub", "pic2.jpg")):
        with open(os.path.join(photos_d1, rel), "wb") as f:
            f.write(b"jpg")
    with open(os.path.join(base, "photos", "keep.txt"), "wb") as f:
        f.write(b"keep")
    ws = os.path.join(base, "workspace", "out.txt")
    os.makedirs(os.path.dirname(ws))
    with open(ws, "w") as f:
        f.write("data")
    assert history.delete_conversation(base, "d1") is True
    assert history.delete_conversation(base, "d1") is False
    assert not os.path.exists(os.path.join(base, "conv-d1.json"))
    assert "d1" not in {e["id"] for e in history.list_index(base)}
    assert os.path.exists(os.path.join(base, "conv-d2.json"))
    assert os.path.isfile(ws), "the workspace path in a message is just text"
    history.delete_photos(base, "d1")
    assert not os.path.exists(photos_d1)
    assert os.path.isfile(os.path.join(base, "photos", "keep.txt"))


def t_rebuild_under_budget(base):
    c = conv("r1", messages=[
        {"role": "user", "content": "hi", "reasoning": "drop me"},
        {"role": "assistant", "content": "plan",
         "tool_calls": [{"id": "t1", "function": {"name": "f", "arguments": "{}"}}]},
        {"role": "tool", "content": "result", "tool_call_id": "t1"},
    ])
    out = history.rebuild_context(c, 10000)
    assert len(out) == 3
    assert all("reasoning" not in m for m in out)
    assert not any(m["role"] == "system" for m in out)
    assert out[1]["tool_calls"] == c["messages"][1]["tool_calls"]
    assert out[2]["tool_call_id"] == "t1" and out[0]["role"] == "user"


def t_rebuild_over_budget(base):
    big = [{"role": "user", "content": "u%d %s" % (i, "y" * 100)} for i in range(5)]
    out = history.rebuild_context(conv("r2", messages=big), 250)
    assert out[0]["role"] == "system"
    assert "summarized" in out[0]["content"].lower()
    assert "3 of 5" in out[0]["content"], "placeholder must carry the omitted count"
    kept = out[1:]
    assert [m["content"] for m in kept] == [m["content"] for m in big[-2:]], "must keep last, whole"
    assert sum(len(m["content"]) for m in kept) <= 250
    with_summary = history.rebuild_context(dict(conv("r3", messages=big),
                                                summary="we agreed on plan b"), 250)
    assert with_summary[0] == {"role": "system", "content": "we agreed on plan b"}


def t_interrupted_note(base):
    assert history.interrupted_note({"interrupted": True}) is True
    assert history.interrupted_note({}) is False
    assert history.interrupted_note({"interrupted": False}) is False


def t_schema_and_migrate(base):
    assert history.SCHEMA_VERSION == 1
    doc = {"schema": 1, "conversation": {"id": "x"}}
    assert history.migrate(doc, 1) is doc
    with open(os.path.join(base, "conv-s.json"), "wb") as f:
        f.write(b'{"schema": 1, "conversation": {"id": "s", "messages": []}}')
    assert history.load_conversation(base, "s") == {"id": "s", "messages": []}


def t_storage_used(base):
    assert history.storage_used(os.path.join(base, "nope")) == 0
    history.save_conversation(base, conv("s1", messages=[{"role": "user", "content": "hi"}]))
    used = history.storage_used(base)
    size = (os.path.getsize(os.path.join(base, "conv-s1.json"))
            + os.path.getsize(os.path.join(base, "index.json")))
    assert used >= size > 0


def t_no_app_imports(base):
    with open(os.path.join(ROOT, "app", "src", "main", "python", "a0lite_android",
                           "history.py")) as f:
        src = f.read()
    assert "import bridge" not in src, "history must stay dependency-free"


def main():
    run("roundtrip_redact", t_roundtrip_redact)
    run("load_speed_200", t_load_speed_200)
    run("search_500", t_search_500)
    run("corrupt_garbage", t_corrupt_garbage)
    run("half_written", t_half_written)
    run("index_rebuild", t_index_rebuild)
    run("delete_scope", t_delete_scope)
    run("rebuild_under_budget", t_rebuild_under_budget)
    run("rebuild_over_budget", t_rebuild_over_budget)
    run("interrupted_note", t_interrupted_note)
    run("schema_and_migrate", t_schema_and_migrate)
    run("storage_used", t_storage_used)
    run("no_app_imports", t_no_app_imports)
    if failures:
        print("FAILED: " + ", ".join(failures))
        return 1
    print("all ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
