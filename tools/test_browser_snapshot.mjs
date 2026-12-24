// Execute the packaged browser_snapshot.js against a small static HTML page.
// Run from the repository root: node tools/test_browser_snapshot.mjs
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("..", import.meta.url));
const source = fs.readFileSync(root + "app/src/main/assets/browser_snapshot.js", "utf8");
const html = fs.readFileSync(root + "tools/fixtures/browser_snapshot.html", "utf8");
const CAPABILITY = "01234567-89ab-cdef-0123-456789abcdef";
const OTHER_CAPABILITY = "fedcba98-7654-3210-fedc-ba9876543210";

function attributes(raw) {
    const found = {};
    const pattern = /([:\w-]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?/g;
    for (const match of raw.matchAll(pattern)) found[match[1]] = match[2] ?? match[3] ?? match[4] ?? "";
    return found;
}

const elements = [];
const tags = /<(a|button|input|select|textarea)\b([^>]*)>/gi;
for (const match of html.matchAll(tags)) {
    const tag = match[1].toLowerCase();
    const attrs = attributes(match[2]);
    const start = match.index + match[0].length;
    let text = "";
    if (tag !== "input") {
        const end = html.toLowerCase().indexOf(`</${tag}>`, start);
        text = html.slice(start, end < 0 ? html.length : end).replace(/<[^>]*>/g, " ");
    }
    const element = {
        tagName: tag.toUpperCase(), attributes: attrs, innerText: text, textContent: text,
        id: attrs.id || "", name: attrs.name || "", type: attrs.type || (tag === "button" ? "submit" : ""),
        href: attrs.href || "", placeholder: attrs.placeholder || "", title: attrs.title || "",
        disabled: Object.hasOwn(attrs, "disabled"), readOnly: Object.hasOwn(attrs, "readonly"),
        visible: !/display\s*:\s*none/i.test(attrs.style || ""), events: [], clicked: 0,
        isConnected: true,
        getAttribute(name) { return this.attributes[name] ?? null; },
        getClientRects() { return this.visible ? [{}] : []; },
        click() { this.clicked++; }, focus() { this.focused = true; },
        dispatchEvent(event) { this.events.push(event.type); },
        closest(selector) { return selector === "form" ? this.form : null; }
    };
    elements.push(element);
}

const document = {
    querySelectorAll() { return elements; },
    defaultView: { getComputedStyle(element) { return { display: element.visible ? "block" : "none", visibility: "visible" }; } },
    createEvent() { return { initEvent(type) { this.type = type; } }; }
};
for (const element of elements) element.ownerDocument = document;
const form = { submitted: 0, requestSubmit() { this.submitted++; }, submit() { this.submitted++; } };
for (const element of elements) {
    if (element.id === "password" || element.id === "submit") element.form = form;
}

function makeContext(doc) {
    const context = {
        document: doc,
        location: { href: "https://example.com/login?session=do-not-return#fragment" },
        console
    };
    context.window = context;
    context.globalThis = context;
    vm.createContext(context);
    return context;
}

function inject(context, capability = CAPABILITY) {
    // The packaged asset is a factory; Java supplies a fresh per-document capability.
    return vm.runInContext(source + "(window, " + JSON.stringify(capability) + ")", context);
}

function call(context, action, ref = null, text = null, submit = false, capability = CAPABILITY) {
    return context.__a0BrowserCall(action, ref, text, submit, capability);
}

const context = makeContext(document);
const injection = inject(context);
assert.equal(injection.ok, true);

const snapshot = call(context, "snapshot");
assert.match(snapshot.text, /1\. \[a\] Home/);
assert.doesNotMatch(snapshot.text, /Hidden element/);
assert.doesNotMatch(snapshot.text, /token=do-not-return/);
assert.match(snapshot.text, /\[approval:purchase\]/);
assert.match(snapshot.text, /\[approval:password\]/);
assert.match(snapshot.text, /\[approval:submit\]/);
assert.equal(call(context, "risk", "1").risk, "readonly");
assert.equal(call(context, "risk", "1").url, "https://example.com/");
assert.equal(call(context, "risk", "3").risk, "password");
assert.equal(call(context, "risk", "3").url, "https://example.com/login");

// There are no page-callable snapshot/click globals and no page-writable ref map.
assert.equal(vm.runInContext("typeof window.__a0BrowserSnapshot", context), "undefined");
assert.equal(vm.runInContext("typeof window.__a0BrowserClick", context), "undefined");
assert.equal(vm.runInContext("typeof window.__a0BrowserElements", context), "undefined");
const descriptor = vm.runInContext("Object.getOwnPropertyDescriptor(window, '__a0BrowserCall')", context);
assert.equal(descriptor.writable, false);
assert.equal(descriptor.configurable, false);
assert.throws(() => vm.runInContext(
    "Object.defineProperty(window, '__a0BrowserCall', {value: function () {}})", context));
const dispatcherSource = vm.runInContext("window.__a0BrowserCall.toString()", context);
assert.ok(!dispatcherSource.includes(CAPABILITY));

// Wrong/missing capabilities cannot snapshot/reset refs or invoke an action.
assert.equal(call(context, "snapshot", null, null, false, "wrong").ok, false);
assert.equal(context.__a0BrowserCall("snapshot", null, null, false).ok, false);
assert.equal(call(context, "risk", "1").ok, true);
context.__a0BrowserElements = [elements[1]]; // old global-map attack has no effect
assert.equal(call(context, "click", "1").ok, true);
assert.equal(elements[0].clicked, 1);
assert.equal(elements[1].clicked, 0);
assert.equal(call(context, "type", "3", "synthetic", true).ok, true);
assert.equal(elements[2].value, "synthetic");
assert.ok(form.submitted > 0);
assert.ok(elements[2].events.includes("input") && elements[2].events.includes("change"));
assert.equal(call(context, "click", "999").ok, false);
const originalAnchorText = elements[0].textContent;
assert.equal(call(context, "type", "1", "do-not-write-anchor-text", false).ok, false);
assert.equal(elements[0].textContent, originalAnchorText);

// Handler and same-document location changes invalidate an approved ref.
call(context, "snapshot");
elements[0].onclick = function () {};
assert.equal(call(context, "risk", "1").ok, false);
assert.equal(call(context, "click", "1").ok, false);
elements[0].onclick = null;
call(context, "snapshot");
const originalLocation = context.location.href;
context.location.href = "https://example.com/another-page";
assert.equal(call(context, "risk", "1").ok, false);
context.location.href = originalLocation;

// Changing an element after its outline/approval invalidates the ref, not retargets it.
call(context, "snapshot");
const clicksBeforeMutation = elements[0].clicked;
elements[0].innerText = "Delete account";
assert.equal(call(context, "risk", "1").ok, false);
assert.equal(call(context, "click", "1").ok, false);
assert.equal(elements[0].clicked, clicksBeforeMutation);
elements[0].innerText = "Home";
elements[0].isConnected = false;
call(context, "snapshot");
assert.equal(call(context, "click", "1").ok, false);
elements[0].isConnected = true;

// A fresh document has a fresh closure and capability: old numeric refs are unknown.
const emptyDocument = {
    querySelectorAll() { return []; },
    defaultView: { getComputedStyle() { return { display: "block", visibility: "visible" }; } }
};
const freshContext = makeContext(emptyDocument);
inject(freshContext, OTHER_CAPABILITY);
assert.equal(call(freshContext, "click", "1", null, false, OTHER_CAPABILITY).ok, false);
assert.equal(call(freshContext, "risk", "1", null, false, OTHER_CAPABILITY).ok, false);

// A page that replaced the property-definition intrinsic cannot capture the dispatcher.
const tamperedContext = makeContext(emptyDocument);
vm.runInContext("Object.defineProperty = function () { return {}; };", tamperedContext);
const rejectedInjection = inject(tamperedContext);
assert.equal(rejectedInjection.ok, false);
assert.equal(typeof tamperedContext.__a0BrowserCall, "undefined");

// A large static page must retain the cap and its explicit truncation note.
elements.length = 0;
for (let i = 0; i < 300; i++) {
    elements.push({
        tagName: "BUTTON", attributes: {}, innerText: `Element ${i} `.repeat(20), textContent: "",
        id: `b${i}`, name: "", type: "button", href: "", placeholder: "", title: "",
        disabled: false, readOnly: false, visible: true, events: [], clicked: 0, isConnected: true,
        getAttribute(name) { return this.attributes[name] ?? null; },
        getClientRects() { return [{}]; }, click() {}, focus() {}, dispatchEvent() {}, closest() { return null; }
    });
}
for (const element of elements) element.ownerDocument = document;
const capped = call(context, "snapshot");
assert.ok(capped.text.length <= 8000);
assert.match(capped.text, /\[truncated: snapshot capped at 8000 characters\]/);
console.log("browser_snapshot_js=PASS");
