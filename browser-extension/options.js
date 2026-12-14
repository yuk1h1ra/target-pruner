const extensionApi = globalThis.browser ?? globalThis.chrome;
const form = document.querySelector("form");
const status = document.getElementById("status");
extensionApi.runtime.sendMessage({type: "settings"}).then(settings => {
  form.elements.port.value = settings.port ?? 17321;
  form.elements.token.value = settings.token ?? "";
  status.textContent = settings.problem || (settings.token ? "待機中のイベント " + settings.pending + " 件" : "");
});
form.addEventListener("submit", async event => {
  event.preventDefault();
  const result = await extensionApi.runtime.sendMessage({type: "pair",
    port: form.elements.port.valueAsNumber, token: form.elements.token.value.trim(),
    discard: form.elements.discard.checked});
  status.textContent = result.problem || "Burp とペアリングしました。";
});
