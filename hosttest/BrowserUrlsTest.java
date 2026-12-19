import java.lang.reflect.Method;

/**
 * Host test for the browser address bar rules (no Android needed):
 *   javac hosttest/BrowserUrlsTest.java app/src/main/java/ai/agentzero/a0lite/BrowserUrls.java -d hosttest/out
 *   java -cp hosttest/out BrowserUrlsTest
 *
 * BrowserUrls is package-private (MainActivity lives in its package), and this test sits in
 * the default package like the other host tests, so it reaches the three static methods by
 * reflection. Same methods, same arguments; only the call spelling differs.
 *
 * Pins: resolve() (blank, scheme passthrough, host:port, host, search), inApp(), scheme(),
 * and that no pathological input throws. The search format is https://duckduckgo.com/?q=
 * with URLEncoder encoding ("hello world" -> "?q=hello+world").
 */
public class BrowserUrlsTest {

    static int failures = 0;
    static int checks = 0;

    static final String Q = "https://duckduckgo.com/?q=";

    static Method RESOLVE;
    static Method IN_APP;
    static Method SCHEME;

    static {
        try {
            Class<?> c = Class.forName("ai.agentzero.a0lite.BrowserUrls");
            RESOLVE = c.getDeclaredMethod("resolve", String.class);
            IN_APP = c.getDeclaredMethod("inApp", String.class);
            SCHEME = c.getDeclaredMethod("scheme", String.class);
            RESOLVE.setAccessible(true);
            IN_APP.setAccessible(true);
            SCHEME.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static String resolve(String raw) {
        try {
            return (String) RESOLVE.invoke(null, raw);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    static boolean inApp(String url) {
        try {
            return (Boolean) IN_APP.invoke(null, url);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    static String scheme(String url) {
        try {
            return (String) SCHEME.invoke(null, url);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        } else {
            System.out.println("ok   " + name);
        }
    }

    /** resolve(raw) must equal want; prints both on failure so the diff is visible. */
    static void same(String name, String want, String raw) {
        checks++;
        String got = resolve(raw);
        if (!want.equals(got)) {
            failures++;
            System.out.println("FAIL " + name + ": want [" + want + "] got [" + got + "]");
        } else {
            System.out.println("ok   " + name);
        }
    }

    public static void main(String[] args) {
        // --- Rule 1: null and blank load nothing ----------------------------------------------
        same("null -> empty", "", null);
        same("empty -> empty", "", "");
        same("spaces only -> empty", "", "   ");
        same("tabs/newlines only -> empty", "", " \t\n\r ");

        // --- Rule 3: a scheme passes through trimmed, unchanged --------------------------------
        same("https passthrough", "https://example.com/a?b=1", "https://example.com/a?b=1");
        same("http passthrough", "http://x.y", "http://x.y");
        same("about:blank passthrough", "about:blank", "about:blank");
        same("mailto passthrough", "mailto:a@b.c", "mailto:a@b.c");
        same("tel passthrough", "tel:+1234567890", "tel:+1234567890");
        same("file passthrough", "file:///sdcard/index.html", "file:///sdcard/index.html");
        same("intent passthrough", "intent:#Intent;action=android.intent.action.VIEW;end",
                "intent:#Intent;action=android.intent.action.VIEW;end");
        same("uppercase scheme passthrough", "HTTPS://Example.com/Path", "HTTPS://Example.com/Path");
        same("svn+ssh scheme passthrough", "svn+ssh://host/repo", "svn+ssh://host/repo");
        same("scheme passthrough trims", "https://example.com/a", "   https://example.com/a   ");
        same("foo:bar passes through", "foo:bar", "foo:bar");
        same("javascript: passes through", "javascript:alert(1)", "javascript:alert(1)");

        // --- Rule 4: anything with whitespace is a search -------------------------------------
        same("two words -> search", Q + "hello+world", "hello world");
        same("words padded -> search", Q + "hello+world", "  hello world  ");
        same("whitespace run collapses", Q + "hello+world", "hello   world");
        same("newline splits as whitespace", Q + "line1+line2", "line1\nline2");
        same("tab splits as whitespace", Q + "hello+world", "hello\tworld");
        same("no-break space splits as whitespace", Q + "hello+world", "hello\u00A0world");
        same("mixed unicode search", Q + "caf%C3%A9+au+lait", "caf\u00e9 au lait");
        same("cjk search", Q + "%E6%97%A5%E6%9C%AC%E8%AA%9E", "\u65e5\u672c\u8a9e");
        same("reserved chars encoded", Q + "a%26b%3Dc%2Bd", "a&b=c+d");
        same("host with space is a search", Q + "example.com+is+down", "example.com is down");
        same("typed scheme passes through even with a space (rule 3 before rule 4)",
                "https://example.com x", "https://example.com x");
        same("host:port with space is a search", Q + "localhost%3A8080%2Ffoo+bar",
                "localhost:8080/foo bar");

        // --- Rule 5: hosts get https:// --------------------------------------------------------
        same("bare domain", "https://example.com", "example.com");
        same("subdomain", "https://sub.example.co.uk", "sub.example.co.uk");
        same("domain trims", "https://example.com", "   example.com   ");
        same("domain with path and query", "https://example.com/path?x=1", "example.com/path?x=1");
        same("domain with fragment", "https://example.com/a#top", "example.com/a#top");
        same("domain with query only", "https://example.com?x=1", "example.com?x=1");
        same("ipv4 host", "https://192.168.1.10", "192.168.1.10");
        same("ipv4 with port", "https://192.168.1.5:8080", "192.168.1.5:8080");
        same("ipv4 with port and path", "https://192.168.1.5:8080/x", "192.168.1.5:8080/x");
        same("localhost", "https://localhost", "localhost");
        same("LOCALHOST uppercase", "https://LOCALHOST", "LOCALHOST");
        same("localhost:port", "https://localhost:8080", "localhost:8080");
        same("localhost:port uppercase", "https://LOCALHOST:3000", "LOCALHOST:3000");
        same("localhost:port with path", "https://localhost:8080/admin", "localhost:8080/admin");
        same("localhost:port with query", "https://localhost:8080?x=1", "localhost:8080?x=1");
        same("localhost:port with fragment", "https://localhost:8080#top", "localhost:8080#top");
        same("domain:port", "https://example.com:3000", "example.com:3000");
        same("domain:port with path", "https://example.com:3000/x", "example.com:3000/x");
        same("domain:port with query", "https://example.com:3000?x=1", "example.com:3000?x=1");
        same("unicode host is not punycoded", "https://b\u00fccher.de", "b\u00fccher.de");
        same("unicode host with path", "https://b\u00fccher.de/kaufen", "b\u00fccher.de/kaufen");

        // --- Rule 6: everything else is a search ------------------------------------------------
        same("one word -> search", Q + "kittens", "kittens");
        same("hyphenated word -> search", Q + "rust-lang", "rust-lang");
        same("single letter -> search", Q + "x", "   x   ");
        same("localhost with a word after the colon is mechanically a scheme",
                "localhost:abc", "localhost:abc");
        same("localhost: with nothing after the colon is mechanically a scheme",
                "localhost:", "localhost:");
        same("single dot -> search", Q + ".", ".");
        same("double dot -> search", Q + "..", "..");
        same("colon alone -> search", Q + "%3A", ":");
        same("scheme-looking punctuation -> search", Q + "%3A%2F%2F", "://");
        same("slash only -> search", Q + "%2F", "/");
        same("query only -> search", Q + "%3F", "?");
        same("hash only -> search", Q + "%23", "#");
        same("scheme-relative is a search", Q + "%2F%2Fexample.com", "//example.com");
        same("star and tilde as URLEncoder leaves them", Q + "a*b%7Ec", "a*b~c");

        // --- Very long inputs: no throw, same rules ---------------------------------------------
        String longWord = "a".repeat(20000);
        same("long word -> search", Q + longWord, longWord);
        String longHost = "a.".repeat(10000) + "com";
        same("long host -> https", "https://" + longHost, longHost);
        String longWithSpace = "a".repeat(10000) + " " + "b".repeat(10000);
        same("long text with space -> search", Q + "a".repeat(10000) + "+" + "b".repeat(10000),
                longWithSpace);

        // --- scheme() ---------------------------------------------------------------------------
        check("scheme https lowercased", "https".equals(scheme("HTTPS://x")));
        check("scheme http", "http".equals(scheme("http://x")));
        check("scheme from about:blank", "about".equals(scheme("about:blank")));
        check("scheme mailto", "mailto".equals(scheme("mailto:a@b.c")));
        check("scheme tel", "tel".equals(scheme("tel:+1234")));
        check("scheme file", "file".equals(scheme("file:///sdcard/x")));
        check("scheme intent", "intent".equals(scheme("intent:#Intent;action=android.intent.action.VIEW;end")));
        check("scheme with +", "svn+ssh".equals(scheme("svn+ssh://host/repo")));
        check("scheme with digits", "h2".equals(scheme("h2://host")));
        check("scheme foo:bar", "foo".equals(scheme("foo:bar")));
        check("scheme trimmed", "https".equals(scheme("   https://x   ")));
        check("scheme javascript", "javascript".equals(scheme("javascript:alert(1)")));
        check("scheme digits then letters is a scheme", "foo".equals(scheme("foo:1abc")));
        check("scheme digits then colon is a scheme", "foo".equals(scheme("foo:12:34")));

        check("no scheme: bare domain", "".equals(scheme("example.com")));
        check("no scheme: plain word", "".equals(scheme("kittens")));
        check("no scheme: localhost:8080", "".equals(scheme("localhost:8080")));
        check("no scheme: localhost:8080/path", "".equals(scheme("localhost:8080/path")));
        check("no scheme: localhost:8080?x=1", "".equals(scheme("localhost:8080?x=1")));
        check("no scheme: localhost:8080#top", "".equals(scheme("localhost:8080#top")));
        check("no scheme: example.com:3000", "".equals(scheme("example.com:3000")));
        check("no scheme: example.com:3000/x", "".equals(scheme("example.com:3000/x")));
        check("no scheme: 192.168.1.5:8080", "".equals(scheme("192.168.1.5:8080")));
        check("no scheme: null", "".equals(scheme(null)));
        check("no scheme: empty", "".equals(scheme("")));
        check("no scheme: blank", "".equals(scheme("   ")));
        check("no scheme: colon alone", "".equals(scheme(":")));
        check("no scheme: ://", "".equals(scheme("://")));
        check("no scheme: leading digit", "".equals(scheme("1http://x")));
        check("no scheme: leading dot", "".equals(scheme(".http://x")));
        check("no scheme: slash before colon", "".equals(scheme("example.com/a:b")));
        check("no scheme: space before colon", "".equals(scheme("foo :bar")));
        check("no scheme: unicode first letter", "".equals(scheme("\u00fcber:x")));

        // --- inApp() ----------------------------------------------------------------------------
        check("inApp null", !inApp(null));
        check("inApp empty", !inApp(""));
        check("inApp blank", !inApp("   "));
        check("inApp http", inApp("http://example.com"));
        check("inApp https", inApp("https://example.com/a?b=1"));
        check("inApp https uppercase scheme", inApp("HTTPS://example.com"));
        check("inApp about:blank", inApp("about:blank"));
        check("inApp mailto -> other app", !inApp("mailto:a@b.c"));
        check("inApp intent -> other app", !inApp("intent:#Intent;action=android.intent.action.VIEW;end"));
        check("inApp tel -> other app", !inApp("tel:+1234"));
        check("inApp sms -> other app", !inApp("sms:+1234"));
        check("inApp geo -> other app", !inApp("geo:0,0?q=coffee"));
        check("inApp file -> other app", !inApp("file:///sdcard/index.html"));
        check("inApp ftp -> other app", !inApp("ftp://example.com/file"));
        check("inApp javascript -> other app", !inApp("javascript:alert(1)"));
        check("inApp data -> other app", !inApp("data:text/html,hi"));
        check("inApp host:port is not a URL yet", !inApp("localhost:8080"));
        check("inApp bare domain is not a URL yet", !inApp("example.com"));

        // --- resolve -> inApp agree on what loads inside the WebView -----------------------------
        check("resolved domain loads in app", inApp(resolve("example.com")));
        check("resolved localhost loads in app", inApp(resolve("localhost:8080")));
        check("resolved typed https loads in app", inApp(resolve("  https://example.com  ")));
        check("resolved mailto goes to another app", !inApp(resolve("mailto:a@b.c")));
        check("resolved intent goes to another app", !inApp(resolve("intent:#Intent;end")));
        check("resolved search loads in app", inApp(resolve("hello world")));
        check("resolved word search loads in app", inApp(resolve("kittens")));

        // --- Pathological input never throws ------------------------------------------------------
        String[] odd = {
            null, "", " ", "\t", "\n", ":", "::", "://", ":/", ":/:", "?", "#", "/", "//", "///",
            "   x   ", "x", ".", "..", "...", "-", "_", "%%%", "%20", "http://", "https://",
            "http:/", "about:", "localhost:", "localhost:/x", "localhost:?", "example.com:",
            "example.com:abc", "user:pass@example.com", "a@b.c", "mailto:", "?", "#?", "1",
            "0.0.0.0", "::1", "[::1]:8080", "\u0000", "a\u0000b", "\u00A0", "\u2028",
            "\uD83D\uDE00", "b\u00fccher", "\u00fccher.de", "x:y", "x:1", "a.".repeat(2000),
            "a ".repeat(20000), "*".repeat(50000), "9".repeat(50000), "localhost:" + "9".repeat(50000),
            "-".repeat(1000) + ".com", "\uFEFFhttps://example.com",
        };
        boolean clean = true;
        String bad = "";
        for (String s : odd) {
            try {
                String r = resolve(s);
                String sc = scheme(s);
                boolean ia = inApp(s);
                if (r == null || sc == null) {
                    clean = false;
                    bad = "null result for [" + s + "]";
                    break;
                }
                if (ia != (sc.equals("http") || sc.equals("https") || sc.equals("about"))) {
                    clean = false;
                    bad = "inApp disagrees with scheme for [" + s + "] -> " + sc;
                    break;
                }
            } catch (Throwable t) {
                clean = false;
                bad = t + " for [" + s + "]";
                break;
            }
        }
        if (!clean) {
            System.out.println("     " + bad);
        }
        check("pathological inputs never throw", clean);

        // resolve output is always non-empty for non-blank input, and always has a scheme
        boolean allUrls = true;
        for (String s : odd) {
            String r = resolve(s);
            if (!r.isEmpty() && scheme(r).isEmpty()) {
                allUrls = false;
                break;
            }
        }
        check("every resolved URL has a scheme", allUrls);

        System.out.println();
        if (failures > 0) {
            System.out.println(failures + " FAILURE(S)");
            System.exit(1);
        }
        System.out.println("ALL CHECKS PASSED (" + checks + " checks)");
    }
}
