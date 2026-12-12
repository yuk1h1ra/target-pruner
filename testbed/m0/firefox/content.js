function record(event, element) {
  void browser.runtime.sendMessage({
    event,
    label: element.getAttribute("aria-label") || element.textContent.trim(),
    timeStamp: Date.now()
  });
}

document.addEventListener("click", event => {
  const element = event.target.closest("button, a");
  if (element && event.isTrusted) record("click", element);
}, true);

document.addEventListener("keydown", event => {
  if (event.key === "Enter" && event.isTrusted && event.target.form) {
    record("enter", event.target);
  }
}, true);
