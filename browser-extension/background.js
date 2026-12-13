const extensionApi = globalThis.browser ?? globalThis.chrome;
const serviceWorker = typeof ServiceWorkerGlobalScope !== "undefined";
const urls = {urls: ["http://*/*", "https://*/*"]};
const queueLimit = 20000;
const maxBatchBytes = 900 * 1024;
const encoder = new TextEncoder();
const alarm = "target-pruner-send";
let storageWork = Promise.resolve();
let sending = false;

function inStorage(operation) {
  const next = storageWork.then(operation);
  storageWork = next.catch(error => console.error("Target Pruner storage", error));
  return next;
}

async function state() {
  const stored = (await extensionApi.storage.local.get("recording")).recording;
  return stored ?? {session: crypto.randomUUID(), next: 1, queue: []};
}

function save(recording) {
  return extensionApi.storage.local.set({recording});
}

function beginSession() {
  void inStorage(async () => {
    const recording = await state();
    recording.session = crypto.randomUUID();
    recording.next = 1;
    await save(recording);
  }).then(send).catch(error => console.error("Target Pruner session", error));
}

extensionApi.runtime.onStartup.addListener(beginSession);
extensionApi.runtime.onInstalled.addListener(beginSession);

function record(type, details, digest) {
  const time = Math.trunc(details.timeStamp ?? Date.now());
  void inStorage(async () => {
    const recording = await state();
    if (!recording.token) return;
    if (details.url && excluded(details.url, recording.port)) return;
    const event = {...details, type, seq: recording.next++, time};
    delete event.timeStamp;
    if (digest) event.bodyDigest = await digest;
    const payload = encoder.encode(JSON.stringify(event)).length <= maxBatchBytes ? event
      : {type: "gap", seq: event.seq, time, fromSeq: event.seq, toSeq: event.seq, timeFrom: time, timeTo: time};
    recording.queue.push({session: recording.session, event: payload});
    if (recording.queue.length > queueLimit) discardOldest(recording);
    await save(recording);
  }).then(send).catch(error => console.error("Target Pruner recording", error));
}

function discardOldest(recording) {
  const first = recording.queue[0];
  const existingGap = first.event.type === "gap";
  const lost = recording.queue.splice(existingGap ? 1 : 0, 2);
  if (existingGap) recording.queue.shift();
  const group = new Map();
  for (const row of existingGap ? [first, ...lost] : lost) {
    const e = row.event;
    const prior = group.get(row.session);
    group.set(row.session, {
      type: "gap", time: Date.now(), seq: e.seq,
      fromSeq: prior?.fromSeq ?? e.fromSeq ?? e.seq,
      toSeq: e.seq - 1,
      timeFrom: prior?.timeFrom ?? e.timeFrom ?? e.time,
      timeTo: e.timeTo ?? e.time
    });
  }
  recording.queue.unshift(...Array.from(group, ([session, event]) =>
    event.toSeq >= event.fromSeq ? {session, event} : lost.find(row => row.session === session)));
}

function excluded(url, port) {
  return url.startsWith("http://127.0.0.1:" + port + "/") || url.startsWith(extensionApi.runtime.getURL(""));
}

async function bodyDigest(body) {
  if (!body || body.error) return undefined;
  const hex = bytes => Array.from(bytes, b => b.toString(16).padStart(2, "0")).join("");
  if (body.formData) {
    const pairs = Object.entries(body.formData).flatMap(([name, values]) =>
      values.map(value => hex(encoder.encode(name)) + ":" + hex(encoder.encode(value))));
    const hash = await crypto.subtle.digest("SHA-256", encoder.encode(pairs.sort().join("\n")));
    return "form:sha256:" + hex(new Uint8Array(hash));
  }
  if (!body.raw?.length || body.raw.some(part => !part.bytes)) return undefined;
  const bytes = new Uint8Array(body.raw.reduce((total, part) => total + part.bytes.byteLength, 0));
  let offset = 0;
  for (const part of body.raw) {
    bytes.set(new Uint8Array(part.bytes), offset);
    offset += part.bytes.byteLength;
  }
  return "sha256:" + hex(new Uint8Array(await crypto.subtle.digest("SHA-256", bytes)));
}

extensionApi.webRequest.onBeforeRequest.addListener(d => {
  const {requestBody, type, ...details} = d;
  record("request", {...details, requestType: type}, bodyDigest(requestBody).catch(() => undefined));
}, urls, ["requestBody"]);

for (const name of ["onCompleted", "onErrorOccurred", "onBeforeRedirect"]) {
  extensionApi.webRequest[name].addListener(({requestId, timeStamp, url, statusCode, fromCache, error}) =>
    record("requestDone", {requestId, timeStamp, url, statusCode, fromCache, error}), urls);
}

for (const [name, event] of Object.entries({
  onCommitted: "committed", onHistoryStateUpdated: "historyStateUpdated",
  onReferenceFragmentUpdated: "historyStateUpdated", onCompleted: "completed"
})) {
  extensionApi.webNavigation[name].addListener(d => {
    if (d.frameId === 0 && /^https?:/.test(d.url)) record("navigation", {...d, event});
  });
}
extensionApi.webNavigation.onCreatedNavigationTarget.addListener(d => record("tabCreated", d));
extensionApi.tabs.onCreated.addListener(tab => record("tabCreated", {tabId: tab.id, openerTabId: tab.openerTabId}));
extensionApi.tabs.onRemoved.addListener(tabId => record("tabRemoved", {tabId}));
extensionApi.action.onClicked.addListener(() => extensionApi.runtime.openOptionsPage());
extensionApi.runtime.onMessage.addListener((message, sender, respond) => {
  if (message.type === "action" && sender.tab) {
    const {kind, label, labelContext, pageUrl, timeStamp} = message;
    record("action", {kind, label, labelContext, pageUrl, timeStamp, tabId: sender.tab.id, frameId: sender.frameId});
  }
  if (sender.url !== extensionApi.runtime.getURL("options.html")) return undefined;
  let reply;
  if (message.type === "settings") reply = inStorage(state).then(({port, token, problem, queue}) =>
    ({port, token, problem, pending: queue.length}));
  if (message.type === "pair") reply = configure(message);
  if (!reply) return undefined;
  reply.then(respond, () => respond({problem: "拡張の保存領域を読み込めません。"}));
  return true;
});

async function post(recording, endpoint, body) {
  return fetch("http://127.0.0.1:" + recording.port + "/v1/" + endpoint, {
    method: "POST",
    headers: {Authorization: "Bearer " + recording.token, "Content-Type": "application/json"},
    body: JSON.stringify(body),
    redirect: "error",
    signal: AbortSignal.timeout(10000)
  });
}

async function configure({port, token, discard}) {
  if (!Number.isInteger(port) || port < 1 || port > 65535 || !/^[A-Za-z0-9_-]{32,128}$/.test(token)) {
    return {problem: "ポート番号とトークンを確認してください。"};
  }
  try {
    const pending = await inStorage(state);
    if (pending.token && pending.token !== token && pending.queue.length && !discard) {
      return {problem: "前の案件に送信待ちのイベントがあります。送信を待つか、破棄を選んでください。"};
    }
    const response = await post({port, token}, "pair", {});
    if (!response.ok) return {problem: "接続できません（HTTP " + response.status + "）。"};
    await inStorage(async () => {
      const recording = await state();
      if (recording.token && recording.token !== token) {
        recording.queue = [];
        recording.session = crypto.randomUUID();
        recording.next = 1;
      }
      Object.assign(recording, {port, token, problem: "", retryAt: 0, retry: 0, lastSent: 0});
      await save(recording);
    });
    await extensionApi.action.setBadgeText({text: ""});
    void send();
    return {};
  } catch {
    return {problem: "Burp の待ち受けとブラウザーのプロキシー例外を確認してください。"};
  }
}

extensionApi.alarms.onAlarm.addListener(({name}) => {
  if (name === alarm) void send();
});

async function ensureAlarm() {
  if (!await extensionApi.alarms.get(alarm)) {
    await extensionApi.alarms.create(alarm, {periodInMinutes: serviceWorker ? 0.5 : 1 / 60});
  }
}

void ensureAlarm().catch(error => console.error("Target Pruner alarm", error));

async function send() {
  if (sending) return;
  sending = true;
  let more = false;
  try {
    const recording = await inStorage(state);
    if (!recording.token || recording.problem || recording.retryAt > Date.now()) return;
    const session = recording.queue[0]?.session ?? recording.session;
    if (!recording.queue.length && Date.now() - recording.lastSent < 15000) return;
    const events = [];
    let bytes = 0;
    for (const row of recording.queue) {
      if (row.session !== session || events.length === 200) break;
      bytes += encoder.encode(JSON.stringify(row.event)).length + 1;
      if (events.length && bytes > maxBatchBytes) break;
      events.push(row.event);
    }
    let response;
    let ack;
    try {
      response = await post(recording, "events", {protocol: 1, browserSessionId: session, events});
      if (response.ok) ack = await response.json();
    } catch {
      // Pending events remain durable when the receiver is unavailable.
    }
    await inStorage(async () => {
      const current = await state();
      if (current.token !== recording.token || current.port !== recording.port) return;
      if (ack) {
        current.queue = current.queue.filter(row => row.session !== session || row.event.seq > ack.ackSeq);
        current.lastSent = Date.now();
        current.retryAt = Date.now() + (events.length && ack.ackSeq < events[0].seq ? 1000 : 0);
        current.retry = 0;
        more = current.queue.length > 0 && (!events.length || ack.ackSeq >= events[0].seq);
      } else if ([400, 401, 403, 415, 421, 426].includes(response?.status)) {
        current.problem = "Burp のトークン、ペアリング、ポート、拡張の版を確認してください（HTTP " + response.status + "）。";
        await extensionApi.action.setBadgeText({text: "!"});
      } else {
        current.retry = Math.min(30000, (current.retry || 500) * 2);
        current.retryAt = Date.now() + current.retry;
      }
      await save(current);
    });
  } catch (error) {
    more = false;
    console.error("Target Pruner send", error);
  } finally {
    sending = false;
  }
  if (more) void send();
}
