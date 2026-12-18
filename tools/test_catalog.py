#!/usr/bin/env python3
"""Host tests for the Connector Library catalog (run with python3 tools/test_catalog.py).

Checks the catalog's integrity (unique ids, https-only endpoints, real auth kinds,
shelves from CATEGORIES, descriptions and docs present, no pictographs in the source),
the helper functions (get, by_category, search, view) and the six boot endpoints as
pure JSON wrappers over extensions.android_connectors, stubbed through sys.modules and
the extensions package. Standard library only, no network, no Android.
"""

import json
import os
import sys
import types

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python"))
sys.path.insert(0, os.path.join(ROOT, "app", "src", "main", "python", "a0lite"))

from a0lite_android import boot, catalog  # noqa: E402
import extensions  # noqa: E402

failures = 0
AUTH_KINDS = ("none", "oauth", "bearer", "api-key")
REQUIRED_KEYS = {"id", "name", "publisher", "description", "endpoint", "auth", "scopes",
                 "categories", "featured", "popular", "added", "docs", "version"}


def check(name, ok, detail=""):
    global failures
    if ok:
        print("ok   " + name)
    else:
        failures += 1
        print("FAIL " + name + (("  -- " + str(detail)[:300]) if detail else ""))


# --- Catalog integrity --------------------------------------------------------------------------


def catalog_integrity():
    ids = [c["id"] for c in catalog.CONNECTORS]
    check("catalog has 24..30 connectors", 24 <= len(catalog.CONNECTORS) <= 30, len(ids))
    check("catalog ids unique", len(ids) == len(set(ids)), sorted(set(ids) - set(ids)))
    for c in catalog.CONNECTORS:
        cid = c["id"]
        check(cid + ": exactly the required keys", set(c) == REQUIRED_KEYS, sorted(set(c)))
        check(cid + ": slug id", c["id"] and c["id"] == c["id"].strip().lower()
              and all(ch.isalnum() or ch in "-_" for ch in c["id"]), c["id"])
        check(cid + ": name and publisher present", bool(c["name"].strip())
              and bool(c["publisher"].strip()), c["name"])
        check(cid + ": description present", len(c["description"].strip()) >= 20,
              c["description"])
        check(cid + ": https endpoint", c["endpoint"].startswith("https://"), c["endpoint"])
        check(cid + ": https docs", c["docs"].startswith("https://"), c["docs"])
        check(cid + ": known auth kind", c["auth"] in AUTH_KINDS, c["auth"])
        check(cid + ": scopes list of str", isinstance(c["scopes"], list)
              and all(isinstance(s, str) and s for s in c["scopes"]), str(c["scopes"]))
        check(cid + ": non-oauth has no scopes", c["auth"] == "oauth" or c["scopes"] == [],
              c["auth"])
        check(cid + ": one or more known categories",
              c["categories"] and all(cat in catalog.CATEGORIES for cat in c["categories"]),
              str(c["categories"]))
        check(cid + ": featured and popular bools",
              isinstance(c["featured"], bool) and isinstance(c["popular"], bool))
        check(cid + ": added is int", isinstance(c["added"], int) and c["added"] >= 1,
              str(c["added"]))
        check(cid + ": version string", isinstance(c["version"], str) and c["version"].strip())
    check("CATEGORIES has the ten shelves in order",
          list(catalog.CATEGORIES) == ["Developer Tools", "GitHub & Git", "Productivity",
                                       "Databases", "Browser Automation", "File Management",
                                       "Cloud Services", "AI & Research", "Communication",
                                       "Utilities"], str(catalog.CATEGORIES))
    used = {cat for c in catalog.CONNECTORS for cat in c["categories"]}
    check("every shelf has at least one connector", used == set(catalog.CATEGORIES),
          sorted(set(catalog.CATEGORIES) - used))
    check("featured entries say so", all(c["featured"] for c in catalog.view()["featured"]))


def catalog_no_pictographs():
    """The same ranges tools/emoji_lint.py flags, run over the catalog source itself."""
    with open(os.path.join(ROOT, "app", "src", "main", "python", "a0lite_android",
                           "catalog.py"), encoding="utf-8") as fh:
        text = fh.read()
    ranges = ((0x1F000, 0x1FAFF), (0x2300, 0x23FF), (0x2600, 0x27BF), (0x2B00, 0x2BFF),
              (0x2190, 0x21FF), (0x25A0, 0x25FF), (0xFE0F, 0xFE0F))
    bad = [(i, ch) for i, ch in enumerate(text) for lo, hi in ranges
           if lo <= ord(ch) <= hi]
    check("no pictographs in catalog.py", not bad, bad[:5])


# --- Helpers --------------------------------------------------------------------------------------


def helpers():
    github = catalog.get("github")
    check("get finds github", github is not None and github["name"] == "GitHub")
    check("get is case-exact on slug", catalog.get("GitHub") is None
          and catalog.get("") is None and catalog.get(None) is None)
    check("get unknown is None", catalog.get("no-such-connector") is None)

    dbs = catalog.by_category("Databases")
    check("by_category finds databases", len(dbs) >= 2
          and all("Databases" in c["categories"] for c in dbs), [c["id"] for c in dbs])
    check("by_category preserves catalog order",
          [c["id"] for c in dbs] == [c["id"] for c in catalog.CONNECTORS
                                     if "Databases" in c["categories"]])
    check("by_category unknown is empty", catalog.by_category("No Such Shelf") == [])

    slack = catalog.search("slac")
    check("search finds slack by name", len(slack) >= 1 and slack[0]["id"] == "slack")
    check("search matches publisher", any(c["id"] == "slack" for c in catalog.search("salesforce")))
    check("search matches description", any(c["id"] == "deepwiki" for c in catalog.search("wiki")))
    check("search matches category", any(c["id"] == "box" for c in catalog.search("file management")))
    check("search is case-insensitive", [c["id"] for c in catalog.search("LINEAR")]
          == [c["id"] for c in catalog.search("linear")])
    check("search no hit is empty", catalog.search("zzz-no-such-thing") == [])
    check("empty search returns everything", len(catalog.search("")) == len(catalog.CONNECTORS))
    check("none query returns everything", len(catalog.search(None)) == len(catalog.CONNECTORS))

    view = catalog.view()
    check("view has the four sections", set(view) == {"featured", "popular", "recent",
                                                      "categories"}, sorted(view))
    check("view featured are the featured ones",
          [c["id"] for c in view["featured"]] == [c["id"] for c in catalog.CONNECTORS
                                                  if c["featured"]])
    check("view popular are the popular ones",
          [c["id"] for c in view["popular"]] == [c["id"] for c in catalog.CONNECTORS
                                                 if c["popular"]])
    check("view recent is 8, oldest-first added", len(view["recent"]) == 8
          and [c["added"] for c in view["recent"]]
          == sorted(c["added"] for c in view["recent"]), [c["added"] for c in view["recent"]])
    check("view recent is the newest eight",
          [c["id"] for c in view["recent"]]
          == [c["id"] for c in sorted(catalog.CONNECTORS, key=lambda c: c["added"])[:8]])
    check("view categories count every connector",
          [row["name"] for row in view["categories"]] == list(catalog.CATEGORIES)
          and sum(row["count"] for row in view["categories"]) >= len(catalog.CONNECTORS),
          str(view["categories"]))
    check("view categories count matches by_category",
          all(row["count"] == len(catalog.by_category(row["name"]))
              for row in view["categories"]))


# --- Boot endpoints as pure JSON wrappers ----------------------------------------------------------


class StubModule(types.ModuleType):
    """A fake extensions.android_connectors: records calls, returns fixed payloads."""

    def __init__(self):
        super().__init__("extensions.android_connectors")
        self.calls = []
        self.payload = {"ok": True}

    def record(self, fn, *args):
        self.calls.append((fn, args))
        return dict(self.payload)

    def connectors_library(self):
        return self.record("connectors_library")

    def connectors_library_detail(self, cid):
        return self.record("connectors_library_detail", cid)

    def connectors_install(self, cid, name=None, url=None, api_key=None, header_name=None):
        return self.record("connectors_install", cid, name, url, api_key, header_name)

    def connectors_oauth_start(self, cid):
        return self.record("connectors_oauth_start", cid)

    def connectors_oauth_callback(self, uri):
        return self.record("connectors_oauth_callback", uri)

    def connectors_oauth_status(self, cid):
        return self.record("connectors_oauth_status", cid)


def boot_wrappers():
    names = ("connectors_library", "connectors_library_detail", "connectors_install",
             "connectors_oauth_start", "connectors_oauth_callback", "connectors_oauth_status")
    missing = [n for n in names if not callable(getattr(boot, n, None))]
    check("boot has the six library endpoints", missing == [], missing)
    listed = [n for n in boot.JAVA_SURFACE if n in names]
    check("boot.JAVA_SURFACE lists the six", len(listed) == 6, listed)

    stub = StubModule()
    stub.payload = {"connectors": ["a", "b"]}
    extensions.android_connectors = stub
    sys.modules["extensions.android_connectors"] = stub
    try:
        out = boot.connectors_library()
        check("library endpoint is JSON passthrough",
              json.loads(out) == {"connectors": ["a", "b"]}, out[:120])
        check("library endpoint called the backend with no args",
              stub.calls == [("connectors_library", ())], str(stub.calls))

        stub.calls.clear()
        boot.connectors_library_detail("github")
        check("detail endpoint passes the cid as str",
              stub.calls == [("connectors_library_detail", ("github",))], str(stub.calls))

        stub.calls.clear()
        boot.connectors_install("supabase")
        check("install endpoint with id only", stub.calls
              == [("connectors_install", ("supabase", None, None, None, None))], str(stub.calls))
        stub.calls.clear()
        boot.connectors_install("exa", "Exa", "https://mcp.exa.ai/mcp", "key", "x-api-key")
        check("install endpoint forwards name, url, key and header", stub.calls
              == [("connectors_install", ("exa", "Exa", "https://mcp.exa.ai/mcp", "key",
                                          "x-api-key"))], str(stub.calls))

        stub.calls.clear()
        boot.connectors_oauth_start("notion")
        boot.connectors_oauth_callback("a0lite://oauth/callback?code=x")
        boot.connectors_oauth_status("notion")
        check("oauth endpoints pass their single argument",
              [c[0] for c in stub.calls] == ["connectors_oauth_start",
                                             "connectors_oauth_callback",
                                             "connectors_oauth_status"]
              and stub.calls[0][1] == ("notion",)
              and stub.calls[1][1] == ("a0lite://oauth/callback?code=x",)
              and stub.calls[2][1] == ("notion",), str(stub.calls))
    finally:
        del extensions.android_connectors
        sys.modules.pop("extensions.android_connectors", None)

    # The backend is not there yet or fails to import: a JSON error payload, never a raise.
    absent = types.ModuleType("extensions.android_connectors")  # none of the six functions
    extensions.android_connectors = absent
    sys.modules["extensions.android_connectors"] = absent
    try:
        for name, args in (("connectors_library", ()),
                           ("connectors_library_detail", ("github",)),
                           ("connectors_install", ("github",)),
                           ("connectors_oauth_start", ("github",)),
                           ("connectors_oauth_callback", ("a0lite://cb",)),
                           ("connectors_oauth_status", ("github",))):
            out = getattr(boot, name)(*args)
            parsed = json.loads(out)
            check(name + " tolerates an absent backend",
                  isinstance(parsed, dict) and parsed.get("error"), out[:120])
        for name, args, section in (("connectors_library", (), "connectors"),
                                    ("connectors_library_detail", ("github",), "connector")):
            parsed = json.loads(getattr(boot, name)(*args))
            check(name + " absent-backend payload stays shaped", "error" in parsed
                  and section in parsed, str(parsed))
    finally:
        del extensions.android_connectors
        sys.modules.pop("extensions.android_connectors", None)


def main():
    catalog_integrity()
    catalog_no_pictographs()
    helpers()
    boot_wrappers()
    print("test_catalog " + ("PASS" if failures == 0 else "FAIL (%d)" % failures))
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
