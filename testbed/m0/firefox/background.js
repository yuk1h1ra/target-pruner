const site = "http://m0.test:8090/";
const bridge = "http://127.0.0.1:18790/event";

async function record(event, details) {
  const result = await fetch(bridge, {
    method: "POST",
    headers: {Authorization: "Bearer m0-fixture", "Content-Type": "application/json"},
    body: JSON.stringify({event, details})
  });
  console.log("M0", event, result.status);
}

browser.webRequest.onBeforeRequest.addListener(details => {
  const {requestBody, ...fields} = details;
  if (requestBody?.raw) {
    requestBody.raw = requestBody.raw.map(part => part.bytes
      ? {text: new TextDecoder().decode(part.bytes)}
      : {file: part.file});
  }
  void record("request", {...fields, requestBody});
}, {urls: ["http://m0.test/*"]}, ["requestBody"]);

browser.webNavigation.onCommitted.addListener(details => {
  if (details.url.startsWith(site)) void record("navigation", details);
});

browser.tabs.onCreated.addListener(({id, openerTabId}) => {
  void record("tab", {id, openerTabId});
});

browser.runtime.onMessage.addListener((message, sender) => {
  void record(message.event, {...message, tabId: sender.tab.id, frameId: sender.frameId});
  if (message.event === "click" && message.label === "Measure alarm") {
    const start = Date.now();
    void browser.alarms.create(String(start), {delayInMinutes: 1 / 60, periodInMinutes: 1 / 60});
  }
});

browser.alarms.onAlarm.addListener(alarm => {
  void record("alarm", {...alarm, observedAt: Date.now()});
});

browser.permissions.getAll().then(permissions => record("permissions", permissions));
