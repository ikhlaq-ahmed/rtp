#!/usr/bin/env node
// Screenshots of the dashboard through the DevTools protocol of a headless Edge/Chrome (no dependencies).
//   node tools/workbench/scripts/screenshot.mjs <out-dir> [tab ...] [--width=1440] [--height=1400] [--dark]
// Tabs: scenarios generate payapp inspect perf explain. Waits for the page's live data before each shot.
import { spawn } from 'node:child_process';
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { existsSync } from 'node:fs';

const args = process.argv.slice(2);
const opt = (name, dflt) => args.find((a) => a.startsWith(`--${name}=`))?.split('=')[1] ?? dflt;
const out = path.resolve(args.find((a) => !a.startsWith('--')) ?? 'shots');
const tabs = args.filter((a) => !a.startsWith('--')).slice(1);
const width = Number(opt('width', 1440));
const height = Number(opt('height', 1400));
const dark = args.includes('--dark');
const url = opt('url', 'http://localhost:8090');
const browser = opt('browser', process.env.BROWSER
  ?? ['C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Google/Chrome/Application/chrome.exe']
    .find((p) => existsSync(p)));
const port = 9333;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const profile = await fs.mkdtemp(path.join(os.tmpdir(), 'rtp-shot-'));
const proc = spawn(browser, [`--remote-debugging-port=${port}`, '--headless=new', '--disable-gpu', '--no-first-run',
  `--user-data-dir=${profile}`, `--window-size=${width},${height}`, 'about:blank'], { stdio: 'ignore' });

try {
  let target;
  for (let i = 0; i < 50 && !target; i++) {
    await sleep(200);
    try { target = (await (await fetch(`http://127.0.0.1:${port}/json`)).json()).find((t) => t.type === 'page'); } catch { /* starting */ }
  }
  if (!target) throw new Error('Browser did not start');
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0;
  const pending = new Map();
  ws.onmessage = (m) => {
    const msg = JSON.parse(m.data);
    if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
  };
  const send = (method, params = {}) => new Promise((r) => { const i = ++id; pending.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
  await send('Page.enable');
  await send('Runtime.enable');
  ws.addEventListener('message', (m) => {
    const msg = JSON.parse(m.data);
    if (msg.method === 'Runtime.exceptionThrown') console.log('page error:', msg.params.exceptionDetails.exception?.description ?? msg.params.exceptionDetails.text);
    if (msg.method === 'Runtime.consoleAPICalled' && msg.params.type === 'error') console.log('console error:', msg.params.args.map((a) => a.value ?? a.description).join(' '));
  });
  await send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile: width < 700 });
  if (dark) await send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'dark' }] });
  await fs.mkdir(out, { recursive: true });
  for (const tab of tabs.length ? tabs : ['scenarios']) {
    await send('Page.navigate', { url: `${url}/#${tab}` });
    await sleep(Number(opt('wait', 6000))); // live data: state polling, overview, tab content
    const { result } = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: true });
    const file = path.join(out, `${tab}${dark ? '-dark' : ''}${width < 700 ? '-mobile' : ''}.png`);
    await fs.writeFile(file, Buffer.from(result.data, 'base64'));
    console.log(file);
  }
  ws.close();
} finally {
  proc.kill();
  await sleep(300);
  await fs.rm(profile, { recursive: true, force: true }).catch(() => {});
}
