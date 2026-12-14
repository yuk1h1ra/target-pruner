// Usage: node swwatch.mjs <seconds> <log>
// Logs when Chromium creates and destroys extension service worker targets, without attaching to them.
import {appendFileSync, writeFileSync} from 'node:fs';
const [, , seconds, log] = process.argv;
const version = await (await fetch('http://127.0.0.1:9223/json/version')).json();
const ws = new WebSocket(version.webSocketDebuggerUrl);
await new Promise(resolve => ws.addEventListener('open', resolve));
writeFileSync(log, `${Date.now()} start\n`);
ws.addEventListener('message', event => {
  const {method, params} = JSON.parse(event.data);
  if (method === 'Target.targetCreated' && params.targetInfo.type === 'service_worker') {
    appendFileSync(log, `${Date.now()} created ${params.targetInfo.targetId} ${params.targetInfo.url}\n`);
  }
  if (method === 'Target.targetDestroyed') appendFileSync(log, `${Date.now()} destroyed ${params.targetId}\n`);
});
ws.send(JSON.stringify({id: 1, method: 'Target.setDiscoverTargets', params: {discover: true}}));
setTimeout(() => {
  appendFileSync(log, `${Date.now()} end\n`);
  ws.close();
  process.exit(0);
}, Number(seconds) * 1000);
