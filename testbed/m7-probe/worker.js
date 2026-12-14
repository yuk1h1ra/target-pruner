const filter = {urls: ["http://shop.mock/*"]};
const report = (event, details) => fetch("http://127.0.0.1:17322/", {
  method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify({event, details})
});
chrome.webRequest.onBeforeRequest.addListener(d => report("request", {
  url: d.url, requestId: d.requestId, initiator: d.initiator,
  formData: d.requestBody?.formData, raw: d.requestBody?.raw?.map(x => new Uint8Array(x.bytes).length)
}), filter, ["requestBody"]);
chrome.webRequest.onCompleted.addListener(d => report("completed", {
  url: d.url, requestId: d.requestId, statusCode: d.statusCode, fromCache: d.fromCache
}), filter);
chrome.webNavigation.onHistoryStateUpdated.addListener(d => report("history", {url: d.url, tabId: d.tabId}));
chrome.runtime.onInstalled.addListener(() => {
  chrome.alarms.create("probe", {periodInMinutes: .5});
  report("installed", {id: chrome.runtime.id});
});
chrome.alarms.onAlarm.addListener(a => report("alarm", {period: a.periodInMinutes}));
