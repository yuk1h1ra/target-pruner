// Usage: node stopsw.mjs <url-substring-of-tab>
// Stops service workers (as Chromium does when it suspends an idle extension) through the tab's
// DevTools ServiceWorker domain, then waits until no extension service worker target is listed.
const [, , match] = process.argv;
const list = async () => (await fetch('http://127.0.0.1:9223/json')).json();
const target = (await list()).find(t => t.type === 'page' && t.url.includes(match));
if (!target) {
  console.log('no tab');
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
const call = (method, params = {}) => new Promise(resolve => {
  pending.set(++id, resolve);
  ws.send(JSON.stringify({id, method, params}));
});
console.log(JSON.stringify(await call('ServiceWorker.enable')));
console.log(JSON.stringify(await call('ServiceWorker.stopAllWorkers')));
ws.close();
for (let i = 0; i < 50; i++) {
  const workers = (await list()).filter(t => t.type === 'service_worker' && t.url.startsWith('chrome-extension://'));
  if (!workers.length) {
    console.log(JSON.stringify({stopped: Date.now()}));
    process.exit(0);
  }
  await new Promise(resolve => setTimeout(resolve, 100));
}
console.log('still running');
process.exit(2);
