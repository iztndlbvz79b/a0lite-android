package ai.agentzero.a0lite;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the Browser page's address bar loads, decided without views: the address bar text
 * becomes a URL, and a URL is told whether it may load inside the app's WebView or has to
 * go to another app.
 *
 * Pure Java on purpose (no Android imports): the host test (hosttest/BrowserUrlsTest.java)
 * compiles this file alone and pins every rule below.
 *
 * resolve(raw):
 *   null or blank after trim                -> ""
 *   has a scheme (see scheme)               -> the trimmed text, unchanged
 *   contains any whitespace                 -> search
 *   looks like a host                       -> "https://" + trimmed
 *   anything else                           -> search
 * looks like a host: the part before the first '/', '?' or '#' is "localhost",
 * "localhost:<port>", or contains a '.' ("example.com", "192.168.1.5:8080").
 * search: "https://duckduckgo.com/?q=" + the query URL-encoded ("hello world" ->
 * "?q=hello+world"), runs of whitespace collapsed to one space.
 *
 * inApp(url): true for http, https and about (the page uses about:blank internally);
 * anything else (mailto:, intent:, tel:, file:, ...) belongs to another app.
 */
final class BrowserUrls {

    /** Searches go here; the query is URL-encoded with '+' for spaces. */
    private static final String SEARCH_URL = "https://duckduckgo.com/?q=";

    private static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");

    private BrowserUrls() {
    }

    /** What the address bar text should load: "" when there is nothing to load. */
    static String resolve(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return "";
        }
        if (!scheme(text).isEmpty()) {
            return text; // http://..., https://..., about:blank, mailto:..., intent:... as typed
        }
        if (hasSpace(text)) {
            return search(text);
        }
        if (looksLikeHost(text)) {
            return "https://" + text;
        }
        return search(text);
    }

    /** Whether url may be loaded inside the app's WebView (http, https, about:). */
    static boolean inApp(String url) {
        String s = scheme(url); // null and blank give ""
        return "http".equals(s) || "https".equals(s) || "about".equals(s);
    }

    /**
     * Lower-case scheme of url ("https", "about", "mailto", ...) or "" when it has none.
     *
     * Mechanical rule: the text starts with ^[A-Za-z][A-Za-z0-9+.-]*: . The one ambiguity is
     * host:port, which matches that pattern too because '.' and digits are allowed in it:
     * "localhost:8080" and "example.com:3000" are hosts, not schemes. So a match is no
     * scheme when the text after the colon is only digits, optionally followed by '/', '?',
     * '#' or end. "http://x" keeps its scheme because the text after the colon starts with
     * '/', never a digit; "about:blank", "mailto:a@b" and "intent:#Intent..." keep theirs
     * because what follows the colon does not start with a digit.
     */
    static String scheme(String url) {
        if (url == null) {
            return "";
        }
        String text = url.trim();
        Matcher match = SCHEME.matcher(text);
        if (!match.lookingAt()) {
            return "";
        }
        int colon = match.end() - 1;
        if (isPort(text.substring(colon + 1))) {
            return "";
        }
        return text.substring(0, colon).toLowerCase(Locale.ROOT);
    }

    // --- Private rules --------------------------------------------------------------------------

    /** Whether the text right after a colon is only a port: digits, then '/', '?', '#' or end. */
    private static boolean isPort(String rest) {
        int digits = 0;
        while (digits < rest.length() && rest.charAt(digits) >= '0' && rest.charAt(digits) <= '9') {
            digits++;
        }
        if (digits == 0) {
            return false;
        }
        return digits == rest.length() || rest.charAt(digits) == '/' || rest.charAt(digits) == '?'
                || rest.charAt(digits) == '#';
    }

    private static boolean looksLikeHost(String text) {
        int end = text.length();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String host = text.substring(0, end);
        return isLocalhost(host) || hasDot(host);
    }

    /** "localhost" or "localhost:<port>", the port all digits. */
    private static boolean isLocalhost(String host) {
        if (host.equalsIgnoreCase("localhost")) {
            return true;
        }
        if (!host.regionMatches(true, 0, "localhost:", 0, 10) || host.length() == 10) {
            return false;
        }
        for (int i = 10; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /** A dot with something besides dots around it: "." and ".." alone are not hosts. */
    private static boolean hasDot(String host) {
        if (host.indexOf('.') < 0) {
            return false;
        }
        for (int i = 0; i < host.length(); i++) {
            if (host.charAt(i) != '.') {
                return true;
            }
        }
        return false;
    }

    private static String search(String text) {
        StringBuilder query = new StringBuilder(text.length());
        boolean gap = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isSpace(c)) {
                gap = query.length() > 0; // runs of whitespace collapse to one space, none kept at the ends
            } else {
                if (gap) {
                    query.append(' ');
                    gap = false;
                }
                query.append(c);
            }
        }
        return SEARCH_URL + encode(query.toString());
    }

    private static boolean hasSpace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (isSpace(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /** Whitespace and no-break spaces alike, so a pasted address with a U+00A0 still splits as a search. */
    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static String encode(String query) {
        try {
            return URLEncoder.encode(query, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return query; // UTF-8 is always there; never reached
        }
    }
}
