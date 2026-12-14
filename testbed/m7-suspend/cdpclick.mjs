// Usage: node cdpclick.mjs <url-substring-of-tab> <css-selector>
// Clicks the element's centre with Input.dispatchMouseEvent, so the page sees a trusted click.
const [, , match, selector] = process.argv;
const targets = await (await fetch('http://127.0.0.1:9223/json')).json();
const target = targets.find(t => t.type === 'page' && t.url.includes(match));
if (!target) {
  console.log(JSON.stringify(targets.map(t => [t.type, t.url])));
  process.exit(1);
}
const ws = new WebSocket(target.webSocketDebuggerUrl);
await new Promise(resolve => ws.addEventListener('open', resolve));
let id = 0;
const pending = new Map();
ws.addEventListener('message', event => {
  const message = JSON.parse(event.data);
  pending.get(message.id)?.(message);
});
const call = (method, params) => new Promise(resolve => {
  pending.set(++id, resolve);
  ws.send(JSON.stringify({id, method, params}));
});
await call('Page.bringToFront', {});
const box = (await call('Runtime.evaluate', {returnByValue: true, expression:
  `(() => { const s = ${JSON.stringify(selector)};
    const e = s.startsWith('text=') ? [...document.querySelectorAll('a,button')].find(x => x.textContent.trim() === s.slice(5))
      : document.querySelector(s);
    const r = e?.getBoundingClientRect();
    return r && {x: r.x + r.width / 2, y: r.y + r.height / 2}; })()`})).result?.result?.value;
if (!box) {
  console.log('not found: ' + selector);
  process.exit(1);
}
for (const type of ['mousePressed', 'mouseReleased']) {
  await call('Input.dispatchMouseEvent', {type, x: box.x, y: box.y, button: 'left', clickCount: 1});
}
console.log(JSON.stringify({clicked: selector, at: Date.now()}));
ws.close();
