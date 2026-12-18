"""Chat-history store: one JSON file per conversation plus an index, stdlib only.

Layout under base_dir (the app passes filesDir/history):
  conv-<id>.json  {"schema": 1, "conversation": {...}}
  index.json      {"schema": 1, "conversations": [{id, title, created, updated,
                   model, message_count, pinned}, ...]}
  photos/<id>/    attachment photos, living outside the conv files

Every string value of a conversation passes through an injected redact()
callback (default identity) before writing, so secrets never reach disk.
Nothing here imports the rest of the app; all writes are tmp-file + os.replace.
"""

import json
import os
import shutil
import sys

SCHEMA_VERSION = 1

_ERROR = {"error": "couldn't load this chat"}
_SEARCH_CAP = 100 * 1024  # bytes of a conv file read while searching the rest
_SNIPPETS = 3  # matches collected per conversation
_SNIPPET = 80  # target snippet width in characters

_SAFE = frozenset("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-")


def _log(msg: str) -> None:
    print("history: " + msg, file=sys.stderr)


def _safe_id(cid: str) -> str:
    """Filename-safe form of an id: anything outside letters/digits/._- becomes '_'."""
    return "".join(ch if ch in _SAFE else "_" for ch in str(cid))


def _conv_path(base_dir: str, cid: str) -> str:
    return os.path.join(base_dir, "conv-%s.json" % _safe_id(cid))


def migrate(data, from_version):
    """Hook: bring loaded data up to SCHEMA_VERSION. v1 is current: as-is."""
    if from_version == SCHEMA_VERSION:
        return data
    # Older/future versions: chain per-version transforms here.
    return data


def _write_json(path: str, data) -> None:
    """Atomic write: dump to <path>.tmp, then os.replace over the target."""
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8", newline="\n") as f:
        json.dump(data, f, ensure_ascii=True, separators=(",", ":"))
    os.replace(tmp, path)


def _redact(value, redact):
    """Every string value in the structure through redact(); keys untouched."""
    if isinstance(value, str):
        return redact(value)
    if isinstance(value, dict):
        return {k: _redact(v, redact) for k, v in value.items()}
    if isinstance(value, list):
        return [_redact(v, redact) for v in value]
    return value


def _read_conv_doc(path: str):
    """Parsed conv file, or None when garbage/truncated/unreadable. Never raises."""
    try:
        with open(path, "rb") as f:
            doc = json.loads(f.read().decode("utf-8"))
        if not isinstance(doc, dict):
            raise ValueError("not an object")
    except Exception as e:
        _log("unreadable %s (%s)" % (os.path.basename(path), type(e).__name__))
        return None
    ver = doc.get("schema")
    return migrate(doc, ver if isinstance(ver, int) else 0)


def save_conversation(base_dir: str, conv: dict, redact=None) -> str:
    """Write the conv file and its index entry atomically; returns the id.

    Every string value passes redact() (default identity) before writing.
    conv is not mutated; the index entry carries message_count, title and
    updated, and keeps a previously stored pinned flag unless conv says one.
    """
    cid = str((conv or {}).get("id") or "").strip()
    if not _safe_id(cid):
        raise ValueError("conversation id required")
    if not os.path.isdir(base_dir):
        os.makedirs(base_dir, exist_ok=True)
    fn = redact if redact is not None else (lambda s: s)
    payload = _redact(conv, fn) if redact is not None else conv
    _write_json(_conv_path(base_dir, cid), {"schema": SCHEMA_VERSION, "conversation": payload})

    entries = _load_index(base_dir)
    old = next((e for e in entries if e.get("id") == cid), None)
    entry = _entry_for(conv, fn)
    if old is not None and conv.get("pinned") is None:
        entry["pinned"] = bool(old.get("pinned"))
    entries = [e for e in entries if e.get("id") != cid]
    entries.append(entry)
    entries.sort(key=lambda e: str(e.get("updated") or ""), reverse=True)
    _write_json(_index_path(base_dir), {"schema": SCHEMA_VERSION, "conversations": entries})
    return cid


def load_conversation(base_dir: str, cid: str) -> dict:
    """The conversation dict, or {"error": "couldn't load this chat"}; never raises."""
    if not cid:
        return dict(_ERROR)
    path = _conv_path(base_dir, cid)
    if not os.path.isfile(path):
        return dict(_ERROR)
    doc = _read_conv_doc(path)
    if doc is None:
        return dict(_ERROR)
    conv = doc.get("conversation")
    if not isinstance(conv, dict):
        _log("unexpected shape in %s" % os.path.basename(path))
        return dict(_ERROR)
    return conv


def _entry_for(conv: dict, redact=None) -> dict:
    fn = redact if redact is not None else (lambda s: s)
    return {
        "id": str(conv.get("id") or ""),
        "title": fn(str(conv.get("title") or "")),
        "created": str(conv.get("created") or ""),
        "updated": str(conv.get("updated") or ""),
        "model": str(conv.get("model") or ""),
        "message_count": len(conv.get("messages") or []),
        "pinned": bool(conv.get("pinned")),
    }


def _index_path(base_dir: str) -> str:
    return os.path.join(base_dir, "index.json")


def _load_index(base_dir: str) -> list:
    """Index entries, rebuilt from the conv files when the index is unreadable."""
    try:
        with open(_index_path(base_dir), "rb") as f:
            doc = json.loads(f.read().decode("utf-8"))
        if not isinstance(doc, dict):
            raise ValueError("not an object")
        ver = doc.get("schema")
        doc = migrate(doc, ver if isinstance(ver, int) else 0)
        entries = doc.get("conversations")
        if isinstance(entries, list) and all(isinstance(e, dict) for e in entries):
            return entries
        _log("corrupt index.json; rebuilding")
    except FileNotFoundError:
        pass
    except Exception as e:
        _log("corrupt index.json (%s); rebuilding" % type(e).__name__)
    return _rebuild_index(base_dir)


def _rebuild_index(base_dir: str) -> list:
    """Scan the conv files for index entries; unreadable ones are skipped."""
    entries = []
    if not os.path.isdir(base_dir):
        return entries
    for name in sorted(os.listdir(base_dir)):
        if not (name.startswith("conv-") and name.endswith(".json")):
            continue
        doc = _read_conv_doc(os.path.join(base_dir, name))
        conv = doc.get("conversation") if isinstance(doc, dict) else None
        if not isinstance(conv, dict):
            continue
        entries.append(_entry_for(conv))
    entries.sort(key=lambda e: str(e.get("updated") or ""), reverse=True)
    try:
        _write_json(_index_path(base_dir), {"schema": SCHEMA_VERSION, "conversations": entries})
    except OSError as e:
        _log("could not write rebuilt index (%s)" % type(e).__name__)
    return entries


def list_index(base_dir: str) -> list:
    """Index entries sorted by updated, newest first."""
    entries = _load_index(base_dir)
    entries.sort(key=lambda e: str(e.get("updated") or ""), reverse=True)
    return list(entries)


def delete_conversation(base_dir: str, cid: str) -> bool:
    """Remove the conv file and its index entry; True when either existed."""
    cid = str(cid or "")
    existed = False
    path = _conv_path(base_dir, cid)
    if os.path.isfile(path):
        existed = True
        try:
            os.remove(path)
        except OSError as e:
            _log("could not remove %s (%s)" % (os.path.basename(path), type(e).__name__))
    entries = _load_index(base_dir)
    kept = [e for e in entries if e.get("id") != cid]
    if len(kept) != len(entries):
        existed = True
        try:
            _write_json(_index_path(base_dir), {"schema": SCHEMA_VERSION, "conversations": kept})
        except OSError as e:
            _log("could not update index (%s)" % type(e).__name__)
    return existed


def delete_photos(base_dir: str, cid: str) -> None:
    """Remove <base_dir>/photos/<id>/ recursively; photos live outside conv files."""
    path = os.path.join(base_dir, "photos", _safe_id(cid))
    if os.path.isdir(path):
        shutil.rmtree(path, ignore_errors=True)


def search(base_dir: str, query: str) -> list:
    """Case-insensitive substring search: title hits first, then message text.

    Reads at most the first _SEARCH_CAP bytes of each conv file (beyond that it
    scans raw text). Returns [{id, title, updated, snippet}] with up to
    _SNIPPETS snippet(s) of ~_SNIPPET characters per conversation.
    """
    q = str(query or "").strip().lower()
    if not q:
        return []
    title_hits, text_hits = [], []
    for entry in list_index(base_dir):
        cid = str(entry.get("id") or "")
        if not cid:
            continue
        title = str(entry.get("title") or "")
        in_title = q in title.lower()
        snippets = _search_file(_conv_path(base_dir, cid), q)
        if not in_title and not snippets:
            continue
        hit = {
            "id": cid,
            "title": title,
            "updated": str(entry.get("updated") or ""),
            "snippet": " ... ".join(snippets),
        }
        (title_hits if in_title else text_hits).append(hit)
    return title_hits + text_hits


def _search_file(path: str, q: str) -> list:
    """Snippets for q inside one conv file, [] when it does not match."""
    try:
        with open(path, "rb") as f:
            raw = f.read(_SEARCH_CAP + 1)
    except OSError:
        return []
    truncated = len(raw) > _SEARCH_CAP
    raw = raw[:_SEARCH_CAP]
    if not truncated:
        try:
            doc = json.loads(raw.decode("utf-8"))
            conv = doc.get("conversation") if isinstance(doc, dict) else None
            if isinstance(conv, dict):
                return _snippets(_message_text(conv), q)
        except Exception:
            pass  # fall through to the raw scan
    return _snippets(raw.decode("utf-8", "replace"), q)


def _message_text(conv: dict) -> str:
    """All searchable message content joined; list content contributes its text parts."""
    parts = []
    for m in conv.get("messages") or []:
        if not isinstance(m, dict):
            continue
        c = m.get("content")
        if isinstance(c, str):
            parts.append(c)
        elif isinstance(c, list):
            for p in c:
                if isinstance(p, str):
                    parts.append(p)
                elif isinstance(p, dict) and isinstance(p.get("text"), str):
                    parts.append(p["text"])
    return "\n".join(parts)


def _snippets(text: str, q: str, limit: int = _SNIPPETS, span: int = _SNIPPET) -> list:
    """Up to limit windows of ~span chars around each match, original casing kept."""
    low = text.lower()
    out = []
    pos = 0
    while len(out) < limit:
        i = low.find(q, pos)
        if i < 0:
            break
        pad = max(0, (span - len(q)) // 2)
        start, end = max(0, i - pad), min(len(text), i + len(q) + pad)
        s = " ".join(text[start:end].split())
        if start > 0:
            s = "..." + s
        if end < len(text):
            s = s + "..."
        out.append(s)
        pos = i + len(q)
    return out


def storage_used(base_dir: str) -> int:
    """Total bytes of the history dir, photos included; 0 when it does not exist."""
    total = 0
    for root, _dirs, files in os.walk(base_dir or ""):
        for name in files:
            try:
                total += os.path.getsize(os.path.join(root, name))
            except OSError:
                pass
    return total


def rebuild_context(conv: dict, max_chars: int) -> list:
    """Provider-format messages to resend: reasoning dropped, never split.

    When the joined text exceeds max_chars, the last messages that fit fully
    are kept and a system message goes first: conv["summary"] when present,
    else a one-line count placeholder.
    """
    out = []
    for m in (conv or {}).get("messages") or []:
        if not isinstance(m, dict):
            continue
        e = {"role": str(m.get("role") or "user")}
        c = m.get("content")
        e["content"] = c if c is not None else ""
        if m.get("tool_calls") is not None:
            e["tool_calls"] = m["tool_calls"]
        if m.get("tool_call_id") is not None:
            e["tool_call_id"] = m["tool_call_id"]
        out.append(e)

    def cost(e) -> int:
        c = e["content"]
        n = len(c) if isinstance(c, str) else len(json.dumps(c))
        if "tool_calls" in e:
            n += len(json.dumps(e["tool_calls"]))
        return n + 1  # joining separator

    if sum(cost(e) for e in out) <= max_chars:
        return out
    acc, kept = 0, 0
    for e in reversed(out):
        c = cost(e)
        if acc + c > max_chars:
            break
        acc += c
        kept += 1
    summary = (conv or {}).get("summary")
    if isinstance(summary, str) and summary.strip():
        head_content = summary.strip()
    else:
        head_content = "Earlier messages summarized: %d of %d messages omitted." % (
            len(out) - kept, len(out))
    head = {"role": "system", "content": head_content}
    return [head] + out[len(out) - kept:]


def interrupted_note(conv: dict) -> bool:
    """True when the app marked the conversation interrupted mid-turn."""
    return bool(isinstance(conv, dict) and conv.get("interrupted"))
