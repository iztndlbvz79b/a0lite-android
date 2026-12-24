(function (global, capability) {
    "use strict";
    if (typeof capability !== "string" || capability.length < 32) return { ok: false, error: "invalid capability" };
    // Do not install a wrapperable dispatcher into a realm whose security intrinsics
    // were replaced before injection. A tampered realm fails closed instead.
    try {
        if (typeof Object.defineProperty !== "function"
                || Function.prototype.toString.call(Object.defineProperty).indexOf("[native code]") < 0
                || Function.prototype.toString.call(Function.prototype.toString).indexOf("[native code]") < 0) {
            return { ok: false, error: "unsafe javascript realm" };
        }
    } catch (e) { return { ok: false, error: "unsafe javascript realm" }; }

    var CAP = 8000;
    var NOTE = "[truncated: snapshot capped at 8000 characters]";
    // This list deliberately lives in this closure, never on window. A page cannot rebind
    // a ref between snapshot and click/type. Each document gets a fresh closure on injection.
    var records = [];
    var snapshotDocument = null;

    function clean(value, limit) {
        var text = value == null ? "" : String(value);
        text = text.replace(/[\u0000-\u001f\u007f-\u009f]/g, " ").replace(/\s+/g, " ").trim();
        if (limit && text.length > limit) text = text.slice(0, limit - 1) + "…";
        return text;
    }

    function attr(element, name) {
        try { return element.getAttribute ? element.getAttribute(name) || "" : ""; }
        catch (e) { return ""; }
    }

    function hidden(element) {
        if (!element) return true;
        try {
            var style = element.ownerDocument && element.ownerDocument.defaultView
                ? element.ownerDocument.defaultView.getComputedStyle(element) : null;
            if (style && (style.display === "none" || style.visibility === "hidden")) return true;
        } catch (e) { }
        try {
            if (element.getClientRects && element.getClientRects().length === 0) return true;
        } catch (e) { }
        return false;
    }

    function interactive(root) {
        var selector = "a[href],button,input,select,textarea,[role=button],[role=link]," +
            "[contenteditable=true],[tabindex]:not([tabindex='-1'])";
        var found = root.querySelectorAll(selector);
        var result = [];
        for (var i = 0; i < found.length; i++) {
            if (!hidden(found[i])) result.push(found[i]);
        }
        return result;
    }

    function kind(element) {
        var tag = String(element.tagName || "element").toLowerCase();
        var type = clean(element.type || attr(element, "role") || "", 40).toLowerCase();
        return tag + (type ? ":" + type : "");
    }

    function label(element) {
        var tag = String(element.tagName || "").toLowerCase();
        var value = "";
        if (tag === "a" || tag === "button" || tag === "select") value = element.innerText || element.textContent;
        if (!value) value = attr(element, "aria-label") || attr(element, "placeholder") ||
            attr(element, "name") || element.id || attr(element, "title");
        if (!value && tag === "input") value = attr(element, "type");
        return clean(value || tag, 180);
    }

    // The raw value is retained only inside the closure for change detection. It is never
    // returned to Python or rendered in a snapshot/approval card.
    function rawHref(element) {
        try { return String(element.href || attr(element, "href") || ""); }
        catch (e) { return ""; }
    }

    function formAction(element) {
        try {
            var form = element.form || (element.closest ? element.closest("form") : null);
            return form ? String(form.action || attr(form, "action") || "") : "";
        } catch (e) { return ""; }
    }

    function rawLocation() {
        try { return String(global.location ? global.location.href : ""); }
        catch (e) { return ""; }
    }

    function handlerFingerprint(element) {
        var names = ["onclick", "onmousedown", "onmouseup", "onkeydown", "onkeypress",
            "onkeyup", "onsubmit", "onchange", "oninput"];
        var found = [];
        try {
            for (var i = 0; i < names.length; i++) {
                var value = element[names[i]];
                if (value != null) found.push(names[i] + "=" + String(value));
            }
            if (element.attributes) {
                for (var j = 0; j < element.attributes.length; j++) {
                    var item = element.attributes[j];
                    if (item && /^on/i.test(item.name || "")) {
                        found.push(String(item.name) + "=" + String(item.value || ""));
                    }
                }
            }
        } catch (e) { return "unavailable"; }
        return found.join("|");
    }

    function safeUrl(value) {
        var text = clean(value, 1000);
        if (!text || /^(javascript|data|file|content):/i.test(text)) return "";
        // Query strings, fragments and user-info can contain session or login tokens.
        text = text.split("?")[0].split("#")[0];
        text = text.replace(/^([a-z][a-z0-9+.-]*:\/\/)[^/@]*@/i, "$1");
        return clean(text, 240);
    }

    function href(element) {
        return safeUrl(rawHref(element));
    }

    function locationUrl() {
        try { return safeUrl(global.location ? global.location.href : ""); }
        catch (e) { return ""; }
    }

    function risk(element) {
        var tag = String(element.tagName || "").toLowerCase();
        var type = String(element.type || "").toLowerCase();
        if (type === "password") return "password";
        var description = clean([
            element.innerText || element.textContent || "",
            attr(element, "aria-label"), attr(element, "name"), attr(element, "id"),
            attr(element, "title"), rawHref(element), type
        ].join(" "), 600).toLowerCase();
        if (/buy|purchase|checkout|payment|pay now|add to cart|place order/.test(description)) return "purchase";
        if (/log ?in|sign ?in|signon|password/.test(description)) return "login";
        var form = element.form || (element.closest ? element.closest("form") : null);
        if (form) return "submit";
        if (type === "submit" || (tag === "button" && (!type || type === "submit"))) return "submit";
        // Unknown controls and destructive-sounding links fail closed. Only a plain,
        // absolute HTTP(S) link with no risky wording is considered read-only.
        if (/delete|remove|transfer|withdraw|deactivat|close account|reset account|unsubscribe|cancel subscription/.test(description)) {
            return "action";
        }
        if (handlerFingerprint(element)) return "action";
        var raw = rawHref(element);
        if (tag === "a" && /^https?:\/\/[^\/?#]+/i.test(raw)
                && !/^[a-z][a-z0-9+.-]*:\/\/[^/@]*@/i.test(raw)) return "readonly";
        return "action";
    }

    function snapshot(root) {
        root = root || global.document;
        records = [];
        snapshotDocument = root || null;
        if (!root || !root.querySelectorAll) return { text: "Error: no page document" };
        var all = interactive(root);
        var lines = [];
        var length = 0;
        var truncated = false;
        for (var i = 0; i < all.length; i++) {
            var element = all[i];
            var ref = String(records.length + 1);
            var danger = risk(element);
            var line = ref + ". [" + kind(element) + "] " + label(element) +
                (href(element) ? " " + href(element) : "") +
                (danger && danger !== "readonly" ? " [approval:" + danger + "]" : "");
            var extra = (lines.length ? 1 : 0) + line.length;
            if (length + extra + NOTE.length + 1 > CAP) {
                truncated = true;
                break;
            }
            lines.push(line);
            records.push({
                element: element,
                document: element.ownerDocument || root,
                risk: danger,
                href: rawHref(element),
                label: label(element),
                kind: kind(element),
                name: attr(element, "name"),
                formAction: formAction(element),
                location: rawLocation(),
                handlers: handlerFingerprint(element)
            });
            length += extra;
        }
        var text = lines.length ? lines.join("\n") : "No interactive elements.";
        if (truncated) text += "\n" + NOTE;
        if (text.length > CAP) text = text.slice(0, CAP - NOTE.length - 1) + "\n" + NOTE;
        return { text: text };
    }

    function valid(record) {
        if (!record || !record.element || !snapshotDocument || record.document !== snapshotDocument) return false;
        var element = record.element;
        try {
            if (element.ownerDocument && element.ownerDocument !== record.document) return false;
            // A detached element is not a valid target for an approval based on the outline.
            if (element.isConnected === false) return false;
            // Detect page mutation between snapshot/risk and the action. In particular, a
            // safe link must not become a destructive link after its approval was shown.
            if (kind(element) !== record.kind || label(element) !== record.label ||
                rawHref(element) !== record.href || risk(element) !== record.risk ||
                attr(element, "name") !== record.name || formAction(element) !== record.formAction ||
                rawLocation() !== record.location || handlerFingerprint(element) !== record.handlers) return false;
        } catch (e) {
            return false;
        }
        return true;
    }

    function recordFor(ref) {
        var text = String(ref == null ? "" : ref).trim();
        if (!/^[1-9][0-9]*$/.test(text)) return null;
        var record = records[Number(text) - 1];
        return valid(record) ? record : null;
    }

    function riskForRef(ref) {
        var record = recordFor(ref);
        if (!record) return { ok: false, error: "unknown ref" };
        return {
            ok: true,
            risk: record.risk,
            url: href(record.element) || locationUrl()
        };
    }

    function click(ref) {
        var record = recordFor(ref);
        if (!record) return { ok: false, error: "unknown ref" };
        var found = record.element;
        if (found.disabled) return { ok: false, error: "element is disabled" };
        try {
            if (found.scrollIntoView) found.scrollIntoView({ block: "center" });
            found.click();
            return { ok: true };
        } catch (e) {
            return { ok: false, error: "click failed" };
        }
    }

    function type(ref, text, submit) {
        var record = recordFor(ref);
        if (!record) return { ok: false, error: "unknown ref" };
        var found = record.element;
        if (found.disabled || found.readOnly) return { ok: false, error: "element is not editable" };
        try {
            var tag = String(found.tagName || "").toLowerCase();
            var editable = tag === "textarea" || tag === "input" || tag === "select"
                || attr(found, "contenteditable") === "true" || found.isContentEditable === true;
            if (!editable) return { ok: false, error: "element is not editable" };
            if (found.focus) found.focus();
            if (tag === "textarea" || tag === "input" || tag === "select") {
                found.value = String(text == null ? "" : text);
            } else {
                found.textContent = String(text == null ? "" : text);
            }
            if (found.dispatchEvent && found.ownerDocument && found.ownerDocument.createEvent) {
                var event = found.ownerDocument.createEvent("Event");
                event.initEvent("input", true, true);
                found.dispatchEvent(event);
                var change = found.ownerDocument.createEvent("Event");
                change.initEvent("change", true, true);
                found.dispatchEvent(change);
            }
            if (submit) {
                var form = found.form || (found.closest ? found.closest("form") : null);
                if (form) {
                    if (form.requestSubmit) form.requestSubmit();
                    else form.submit();
                } else if (found.click) found.click();
                else return { ok: false, error: "no form to submit" };
            }
            return { ok: true };
        } catch (e) {
            return { ok: false, error: "type failed" };
        }
    }

    function expose(name, value) {
        // Assignment/deletion by page script must not replace the trusted action helpers.
        Object.defineProperty(global, name, {
            value: value, writable: false, configurable: false, enumerable: false
        });
    }

    function dispatch(action, ref, text, submit, receivedCapability) {
        // The capability is captured in this closure and is never exposed as a global.
        // Page script can see the dispatcher, but cannot snapshot/reset refs or click
        // without the per-document secret supplied by Java.
        if (receivedCapability !== capability) return { ok: false, error: "unauthorized" };
        if (action === "snapshot") return snapshot(global.document);
        if (action === "risk") return riskForRef(ref);
        if (action === "click") return click(ref);
        if (action === "type") return type(ref, text, submit);
        return { ok: false, error: "unknown action" };
    }

    expose("__a0BrowserCall", dispatch);
    return { ok: true };
})
