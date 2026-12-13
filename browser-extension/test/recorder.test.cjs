const {readFileSync} = require("node:fs");
const {join} = require("node:path");
const {runInContext, createContext} = require("node:vm");
const {createHash, webcrypto} = require("node:crypto");
const test = require("node:test");
const assert = require("node:assert/strict");

function load(file, globals) {
  const context = createContext(globals);
  runInContext(readFileSync(join(__dirname, "..", file), "utf8"), context);
  return context;
}

const event = {addListener() {}};
const events = new Proxy({}, {get: () => event});
const background = load("background.js", {
  TextEncoder, crypto: webcrypto, Uint8Array, browser: {
    webRequest: events, webNavigation: events, tabs: events, runtime: events,
    alarms: {onAlarm: event, async get() { return {name: "target-pruner-send"}; }}, action: events
  }
});

test("hashes form names and values in canonical order", async () => {
  const body = {formData: {"q": ["東京", "a"], "x": ["?"]}};
  const canonical = "71:61\n71:e69db1e4baac\n78:3f";
  const expected = createHash("sha256").update(canonical).digest("hex");
  assert.equal(await background.bodyDigest(body), "form:sha256:" + expected);
  assert.equal(await background.bodyDigest({raw: [{file: "file"}]}), undefined);
});

test("queue overflow replaces the oldest sequence range with a gap and extends it on repeated loss", () => {
  const queued = seq => ({session: "s", event: {type: "request", seq, time: seq * 10}});
  const recording = {queue: [1, 2, 3, 4, 5].map(queued)};
  background.discardOldest(recording);
  assert.equal(recording.queue.length, 4);
  assert.equal(recording.queue[0].event.fromSeq, 1);
  assert.equal(recording.queue[0].event.toSeq, 1);
  assert.equal(recording.queue[0].event.seq, 2);
  background.discardOldest(recording);
  assert.equal(recording.queue.length, 2);
  assert.equal(recording.queue[0].event.fromSeq, 1);
  assert.equal(recording.queue[0].event.toSeq, 3);
  assert.equal(recording.queue[0].event.seq, 4);
  assert.equal(recording.queue[0].event.timeFrom, 10);
  assert.equal(recording.queue[0].event.timeTo, 40);
});

test("labels icon clicks and Enter using the input's visible label", () => {
  const listeners = {};
  const sent = [];
  class Input {
    labels = [{innerText: " Keyword "}];
    type = "text";
    name = "q";
    getAttribute() { return null; }
  }
  const content = load("content.js", {
    document: {addEventListener: (name, callback) => { listeners[name] = callback; }},
    location: {href: "http://shop.test/"},
    HTMLInputElement: Input,
    browser: {runtime: {sendMessage: message => { sent.push(message); return Promise.resolve(); }}}
  });
  const node = {id: "", getAttribute: name => name === "class" ? "search-icon" : null,
    querySelector: () => null, matches: () => false};
  assert.equal(content.label(node), "（検索アイコン）");
  listeners.keydown({target: new Input(), key: "Enter", isTrusted: true, isComposing: true});
  listeners.keydown({target: new Input(), key: "Enter", isTrusted: true});
  assert.equal(sent.length, 1);
  assert.equal(sent[0].label, "Keyword（Enter）");
});
