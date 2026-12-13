const extensionApi = globalThis.browser ?? globalThis.chrome;
const actionable = 'a,button,input[type="submit"],input[type="button"],input[type="image"],[role="button"],[role="link"],[role="menuitem"],[role="tab"],label,summary';
const headings = "h1,h2,h3,h4,h5,h6,[role=heading],legend";
const clean = value => (value ?? "").replace(/\s+/g, " ").trim();
const first = (...values) => values.map(clean).find(Boolean) ?? "";
const shorten = (text, limit) => Array.from(text).length > limit ? Array.from(text).slice(0, limit - 1).join("") + "…" : text;
const text = node => node?.innerText;
const attribute = (node, name) => node.getAttribute(name);

function label(node) {
  const labelledBy = clean(attribute(node, "aria-labelledby")).split(" ").filter(Boolean)
    .map(id => text(document.getElementById(id))).join(" ");
  const visible = first(text(node), attribute(node, "aria-label"), labelledBy, attribute(node, "title"),
    attribute(node, "alt"), node.querySelector("img")?.alt,
    node.matches("input[type=submit],input[type=button]") ? node.value : "", attribute(node, "placeholder"));
  if (visible) return shorten(visible, 40);
  if (/search|magnif/i.test([node.id, attribute(node, "class"), node.querySelector("svg")?.outerHTML].join(" "))) {
    return "（検索アイコン）";
  }
  return node.matches("input[type=image], img") || node.querySelector("img") ? "（画像ボタン）" : "（" + (
    node.matches("a,[role=link]") ? "リンク" : node.matches("button,[role=button]") ? "ボタン" : "要素") + "）";
}

function context(node, name) {
  const same = Array.from(document.querySelectorAll(actionable)).filter(candidate => candidate.getClientRects().length
    && getComputedStyle(candidate).visibility === "visible" && label(candidate) === name);
  if (same.length < 2) return "";
  const row = node.closest("tr,[role=row]");
  const cell = Array.from(row?.querySelectorAll("td,th,[role=cell],[role=gridcell]") ?? [])
    .map(text).map(clean).find(Boolean);
  const item = node.closest("li,article,[role=listitem]");
  const previous = Array.from(document.querySelectorAll(headings)).reverse().find(heading =>
    heading.compareDocumentPosition(node) & Node.DOCUMENT_POSITION_FOLLOWING);
  return shorten(first(cell, text(item?.querySelector(headings)), shorten(clean(text(item)), 20), text(previous),
    (same.indexOf(node) + 1) + "番目"), 30);
}

function record(kind, label, labelContext, timeStamp = Date.now()) {
  void extensionApi.runtime.sendMessage({type: "action", kind, label, labelContext, timeStamp, pageUrl: location.href})
    .catch(() => {});
}

let enter;
document.addEventListener("click", event => {
  if (!event.isTrusted || !(event.target instanceof Element)) return;
  const node = event.target.closest(actionable) ?? event.target;
  if (event.detail === 0 && enter && Date.now() - enter.time < 500 && node.form === enter.input.form) return;
  const name = label(node);
  record("click", name, context(node, name));
}, true);

document.addEventListener("keydown", event => {
  const input = event.target;
  if (!event.isTrusted || event.key !== "Enter" || event.isComposing || event.repeat
      || !(input instanceof HTMLInputElement) || /^(submit|button|reset|image|checkbox|radio|file)$/.test(input.type)) return;
  const labels = Array.from(input.labels ?? []);
  const explicit = labels.find(label => label.htmlFor && label.htmlFor === input.id);
  const name = first(text(explicit), ...labels.map(text), attribute(input, "aria-label"),
    input.placeholder, input.name, "入力欄");
  const time = Date.now();
  enter = {input, time};
  record("enter", shorten(name, 33) + "（Enter）", "", time);
}, true);
