browser.webRequest.onHeadersReceived.addListener(({requestId, responseHeaders, method, url, tabId}) => {
  const responseId = responseHeaders.find(header => header.name.toLowerCase() === "x-mock-response-id");
  if (responseId) {
    void fetch("http://127.0.0.1:8092/", {
      method: "POST", body: JSON.stringify({kind: "browser", id: Number(responseId.value),
        requestId, tabId, method, url})
    }).catch(console.error);
  }
}, {urls: ["http://shop.mock/shop/measure/*"]}, ["responseHeaders"]);
