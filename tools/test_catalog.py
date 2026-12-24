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
import shutil
import sys
import tempfile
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
# v0.18.1: pre-registered OAuth servers (GitHub) carry setup metadata; optional
# on every entry, validated below when present, pinned on github itself.
OPTIONAL_KEYS = {"registration", "deviceFlow", "clientId", "authAlternatives",
                 "authAlternativesNote", "docsUrl"}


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
        check(cid + ": exactly the required keys plus known optionals",
              set(c) == REQUIRED_KEYS or set(c) == REQUIRED_KEYS | OPTIONAL_KEYS,
              sorted(set(c)))
        check(cid + ": optional keys only on github",
              not (set(c) & OPTIONAL_KEYS) or cid == "github",
              sorted(set(c) & OPTIONAL_KEYS))
        if set(c) & OPTIONAL_KEYS:
            check(cid + ": registration value", c["registration"] == "device-flow",
                  c.get("registration"))
            check(cid + ": alternatives list of other known kinds",
                  isinstance(c["authAlternatives"], list) and c["authAlternatives"]
                  and all(a in AUTH_KINDS and a != c["auth"] for a in c["authAlternatives"]),
                  str(c["authAlternatives"]))
            check(cid + ": alternatives carry a note",
                  isinstance(c["authAlternativesNote"], str)
                  and len(c["authAlternativesNote"].strip()) >= 20, c["authAlternativesNote"])
            check(cid + ": docs url https", c["docsUrl"].startswith("https://"), c["docsUrl"])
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


def github_pre_registered():
    """GitHub uses its public-client device flow and keeps PAT as a fallback."""
    gh = catalog.get("github")
    check("github entry exists", gh is not None)
    if gh is None:
        return
    check("github still oauth", gh["auth"] == "oauth", gh["auth"])
    check("github endpoint unchanged", gh["endpoint"] == "https://api.githubcopilot.com/mcp",
          gh["endpoint"])
    check("github scopes kept", gh["scopes"] == ["repo", "workflow", "read:org", "gist", "user"],
          str(gh["scopes"]))
    check("github registration device flow", gh["registration"] == "device-flow",
          gh.get("registration"))
    check("github device flow and public client id", gh.get("deviceFlow") is True
          and gh.get("clientId") == "Ov23liowfhgkfS1oNVES", str(gh))
    check("github bearer alternative", "bearer" in gh["authAlternatives"],
          str(gh["authAlternatives"]))
    check("github pat note says personal access token",
          "personal access token" in gh["authAlternativesNote"].lower(),
          gh["authAlternativesNote"])
    check("github docs url is the device flow guide",
          gh["docsUrl"] == "https://docs.github.com/en/apps/oauth-apps"
          "/building-oauth-apps/authorizing-oauth-apps#device-flow", gh["docsUrl"])


# --- The update bridge passes the new OAuth fields through ------------------------------------------


def update_bridge():
    """The real android_connectors module against a recording store: the new
    client_id / client_secret / redirect_uri / client_metadata_url fields reach
    connectors.update() as update() fields -- the client secret never lands in
    config, and _register_secrets() runs after every call."""
    try:
        import extensions.android_connectors as ac
    except Exception as exc:  # a phone-only import must not break the host run
        check("android_connectors importable on host", False, repr(exc))
        return

    class RecordingStore:
        """Stands in for ConnectorStore: records update/add, answers refresh."""

        def __init__(self):
            self.updates = []
            self.adds = []

        def update(self, cid, **fields):
            self.updates.append((str(cid), dict(fields)))
            return {"id": str(cid)}

        def add(self, name, url, kind, secret, header, **kw):
            self.adds.append({"name": name, "url": url, "kind": kind, "secret": secret,
                              "header": header, "kw": kw})
            return {"id": str(name).lower().replace(" ", "-"), "status": "ok"}

        def refresh(self, cid):
            return {"status": "ok"}

    saved_store, saved_register = ac._store, ac._register_secrets
    stub = RecordingStore()
    registered = []
    ac._store = stub
    ac._register_secrets = lambda: registered.append(True)
    try:
        out = ac.connectors_oauth_credentials("github", "Iv1.abc123", "s3cret",
                                              "a0lite://oauth/callback")
        check("oauth credentials wrapper returns ok", out.get("ok") is True, str(out))
        check("credentials reach the store as update fields",
              stub.updates == [("github", {"client_id": "Iv1.abc123",
                                           "client_secret": "s3cret",
                                           "redirect_uri": "a0lite://oauth/callback"})],
              str(stub.updates))
        check("secrets re-registered after the credential save", registered == [True],
              str(registered))

        ac.connectors_update("cid", None, None, None, None, None,
                             client_metadata_url="https://example.com/.well-known/oauth")
        check("metadata url passes through",
              stub.updates[-1][1].get("client_metadata_url")
              == "https://example.com/.well-known/oauth", str(stub.updates[-1]))

        ac.connectors_update("cid", "Renamed", "https://mcp.example.com/mcp", "", "", "")
        last = stub.updates[-1]
        check("plain update keeps its shape",
              last[1] == {"name": "Renamed", "url": "https://mcp.example.com/mcp"},
              str(last))
        check("omitted oauth fields pass nothing", not ({"client_id", "client_secret",
              "redirect_uri", "client_metadata_url"} & set(last[1])), str(last))

        ac.connectors_update("cid", None, None, None, None, None,
                             client_id="", client_secret="", redirect_uri="")
        check("empty strings clear, None never sent",
              stub.updates[-1][1] == {"client_id": "", "client_secret": "",
                                      "redirect_uri": ""}, str(stub.updates[-1]))
        check("the client secret only rides update(), never a config write",
              all("client_secret" in fields for _, fields in stub.updates
                  if fields.get("client_secret") is not None), str(stub.updates))

        registered.clear()
        out = ac.connectors_install("github", "GitHub",
                                    "https://api.githubcopilot.com/mcp", "ghp_token", None)
        check("github with a token installs ok", out.get("ok") is True, str(out))
        add = stub.adds[-1]
        check("github with a token installs as bearer", add["kind"] == "bearer", str(add))
        check("the token rides as the bearer secret", add["secret"] == "ghp_token", str(add))
        check("bearer install does not wait for oauth", out.get("needs_oauth") is False,
              str(out))
        check("secrets re-registered after the bearer install", registered == [True],
              str(registered))

        stub.adds.clear()
        out = ac.connectors_install("github", "GitHub",
                                    "https://api.githubcopilot.com/mcp", None, None)
        check("github without a token still installs as oauth",
              stub.adds[-1]["kind"] == "oauth" and out.get("needs_oauth") is True,
              str(stub.adds[-1]) + " / " + str(out))
    finally:
        ac._store, ac._register_secrets = saved_store, saved_register



# --- The update bridge against the REAL ConnectorStore ----------------------------------------------


def real_store_bridge():
    """Code-verdict fix (v0.18.1): the client_metadata_url pass-through and the
    client-secret semantics must hold against the real ConnectorStore, not only
    the recording stub. The store lives in a throwaway dir; no network runs here
    (add/update only, refresh is never called)."""
    try:
        import extensions.connectors as connectors
        import extensions.android_connectors as ac
    except Exception as exc:  # a phone-only import must not break the host run
        check("real store importable on host", False, repr(exc))
        return

    class DictSecrets:
        """What the app hands the store on the device; a dict on the host."""

        def __init__(self):
            self.data = {}

        def put(self, key, value):
            self.data[str(key)] = str(value)

        def get(self, key):
            return self.data.get(str(key))

        def delete(self, key):
            self.data.pop(str(key), None)

        def keys(self):
            return list(self.data)

    tmp = tempfile.mkdtemp(prefix="a0lite-bridge-")
    secrets = DictSecrets()
    saved_store, saved_register = ac._store, ac._register_secrets
    ac._store = connectors.ConnectorStore(tmp, secrets)
    ac._register_secrets = lambda: None
    try:
        cid = ac._store.add("GitHub", "https://api.githubcopilot.com/mcp",
                            "oauth", None, None, scopes=["repo", "read:org",
                                                         "read:user"])["id"]
        out = ac.connectors_update(cid, None, None, None, None, None,
                                   client_metadata_url="https://github.com/.well-known"
                                                       "/oauth-authorization-server")
        check("real store accepts client_metadata_url", out.get("ok") is True, str(out))
        out = ac.connectors_oauth_credentials(cid, "Iv1.abc", "s3cret-xyz",
                                              "a0lite://oauth/callback")
        check("real store saves the credentials", out.get("ok") is True, str(out))
        check("client secret lives in the secrets store",
              secrets.data.get(str(cid) + "/oauth/client_secret") == "s3cret-xyz",
              str(sorted(secrets.data)))
        with open(os.path.join(tmp, "connectors.json"), encoding="utf-8") as fh:
            config_text = fh.read()
        check("client secret never in the config json", "s3cret-xyz" not in config_text,
              config_text[:200])
        row = next((r for r in ac.connectors_view().get("connectors", [])
                    if r.get("id") == cid), None)
        check("list shows the client id and the secret only as a flag",
              row is not None and row.get("client_id") == "Iv1.abc"
              and row.get("client_secret_set") is True
              and row.get("redirect_uri") == "a0lite://oauth/callback"
              and "s3cret-xyz" not in json.dumps(row), str(row))
        out = ac.connectors_oauth_credentials(cid, "Iv1.abc", None,
                                              "a0lite://oauth/callback")
        check("a null secret leaves the stored one untouched", out.get("ok") is True
              and secrets.data.get(str(cid) + "/oauth/client_secret") == "s3cret-xyz",
              str(sorted(secrets.data)))
        out = ac.connectors_oauth_credentials(cid, "Iv1.abc", "",
                                              "a0lite://oauth/callback")
        check("an explicit empty string clears the secret", out.get("ok") is True
              and secrets.data.get(str(cid) + "/oauth/client_secret") is None,
              str(sorted(secrets.data)))
        auth = ac._store._find(str(cid))["auth"]
        check("config carries clientId, redirectUri and clientMetadataUrl",
              auth.get("clientId") == "Iv1.abc"
              and auth.get("redirectUri") == "a0lite://oauth/callback"
              and "oauth-authorization-server" in str(auth.get("clientMetadataUrl")),
              str(auth))
    finally:
        ac._store, ac._register_secrets = saved_store, saved_register
        shutil.rmtree(tmp, ignore_errors=True)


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
    github_pre_registered()
    update_bridge()
    real_store_bridge()
    boot_wrappers()
    print("test_catalog " + ("PASS" if failures == 0 else "FAIL (%d)" % failures))
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
