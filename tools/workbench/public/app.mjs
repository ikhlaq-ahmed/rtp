// Entry point: tabs, the live route map, the activity feed.
import { $, $$, api, esc, lamp, time, toast, wireViewer } from './ui.mjs';
import { renderRoute } from './route.mjs';
import { renderScenarios } from './tab-scenarios.mjs';
import { renderGenerate } from './tab-generate.mjs';
import { renderPayApp } from './tab-payapp.mjs';
import { renderInspect } from './tab-inspect.mjs';
import { renderPerf } from './tab-perf.mjs';
import { renderResilience } from './tab-resilience.mjs';
import { renderControl } from './tab-control.mjs';
import { renderLive } from './tab-live.mjs';
import { renderMetrics } from './tab-metrics.mjs';
import { renderDatabase } from './tab-database.mjs';
import { renderArchitecture } from './tab-architecture.mjs';
import { renderReconciliation } from './tab-reconciliation.mjs';
import { renderLifecycle } from './tab-lifecycle.mjs';
import { renderExplain } from './tab-explain.mjs';

const rendered = new Map(); // tab -> refresh function (or true)

async function runScenario(id) {
  try {
    await api(`/api/scenarios/${id}`, { method: 'POST' });
    toast('Scenario started: follow it on the route');
  } catch (e) { toast(e.message); }
}

const RENDER = {
  scenarios: (el) => renderScenarios(el, {}),
  generate: (el) => renderGenerate(el),
  payapp: (el) => renderPayApp(el),
  inspect: (el) => renderInspect(el),
  perf: (el) => renderPerf(el),
  resilience: (el) => renderResilience(el, { navigate: (tab) => select(tab) }),
  control: (el) => renderControl(el),
  live: (el) => renderLive(el),
  metrics: (el) => renderMetrics(el),
  database: (el) => renderDatabase(el),
  architecture: (el) => renderArchitecture(el),
  reconciliation: (el) => renderReconciliation(el),
  lifecycle: (el) => renderLifecycle(el),
  explain: (el) => renderExplain(el, { runScenario }),
};

async function select(tab) {
  for (const b of $$('nav.tabs button')) b.setAttribute('aria-selected', String(b.dataset.tab === tab));
  for (const s of $$('main > section')) s.hidden = s.id !== `tab-${tab}`;
  const el = $(`#tab-${tab}`);
  const known = rendered.get(tab);
  if (typeof known === 'function') return known();
  if (known) return;
  rendered.set(tab, true);
  try {
    const refresh = await RENDER[tab](el);
    if (typeof refresh === 'function') rendered.set(tab, refresh);
  } catch (e) {
    rendered.delete(tab);
    el.innerHTML = `<p class="empty">${esc(e.message)}</p>`;
  }
  history.replaceState(null, '', `#${tab}`);
}

for (const b of $$('nav.tabs button')) b.onclick = () => select(b.dataset.tab);

// ---- live state ----
async function tick() {
  let state = null;
  let overview = null;
  try { state = await api('/api/state'); } catch { /* workbench down: nothing to show */ }
  if (state?.appUp) {
    try { overview = await api('/app/api/overview'); } catch { /* inspection API off */ }
  }
  $('#conn-app').innerHTML = lamp(state?.appUp ? (overview ? 'good' : 'wait') : 'bad', state?.appUp ? (overview ? 'service up' : 'service up, inspection API off') : 'service down');
  $('#conn-broker').innerHTML = lamp(state?.brokerUp ? 'good' : 'bad', state?.brokerUp ? 'broker connected' : 'broker not connected');
  const pa = state?.paymentApp?.policy;
  $('#conn-payapp').innerHTML = lamp(!pa ? 'bad' : pa.paused ? 'bad' : pa.mode === 'hold' ? 'wait' : 'good', !pa ? 'Payment App off' : pa.paused ? 'Payment App down' : pa.mode === 'hold' ? 'Payment App waits for you' : 'Payment App answering');
  renderRoute({ overview, state }, select);
  serviceButton(state);
}

// ---- start the service from the dashboard (when it is down) ----
const svcBtn = $('#svc-btn');
function serviceButton(state) {
  const svc = state?.service;
  if (!state || (state.appUp && !svc?.op)) { svcBtn.hidden = true; return; }
  svcBtn.hidden = false;
  if (svc?.op) {
    const secs = Math.round((Date.now() - new Date(svc.since)) / 1000);
    svcBtn.disabled = true;
    svcBtn.textContent = `${svc.op === 'stop' ? 'Stopping' : 'Starting'} the service… ${secs} s`;
    svcBtn.title = 'The first start compiles the service and can take a few minutes. Follow it in “What just happened”.';
  } else {
    svcBtn.disabled = !svc?.canStart;
    svcBtn.textContent = 'Start the service';
    svcBtn.title = svc?.canStart ? `Runs ./mvnw -Plocal spring-boot:run with ${svc.javaHome}`
      : 'No JDK 27 found: set JAVA_HOME (or RTP_JAVA_HOME in .env) and restart the workbench';
  }
}
svcBtn.onclick = async () => {
  svcBtn.disabled = true;
  try {
    await api('/api/service/start', { method: 'POST' });
    toast('Starting the service: the first start compiles it and can take a few minutes');
  } catch (e) { toast(e.message); }
  tick();
};
setInterval(tick, 2000);
tick();

// ---- activity feed ----
const feed = $('#feed');
function addEvent(e, prepend = true) {
  const li = document.createElement('li');
  li.className = `k-${e.kind}`;
  li.innerHTML = `<time>${time(e.at)}</time><span>${esc(e.text)}</span>`;
  if (prepend) feed.prepend(li); else feed.append(li);
  while (feed.children.length > 120) feed.lastChild.remove();
}
api('/api/events').then((list) => list.slice(0, 60).forEach((e) => addEvent(e, false))).catch(() => {});
const stream = new EventSource('/api/stream');
let refreshSoon = null;
stream.onmessage = (m) => {
  addEvent(JSON.parse(m.data));
  // keep the visible tab current without reloading it on every event
  clearTimeout(refreshSoon);
  refreshSoon = setTimeout(() => {
    const tab = $('nav.tabs button[aria-selected="true"]').dataset.tab;
    const r = rendered.get(tab);
    if (typeof r === 'function' && (tab === 'payapp' || tab === 'inspect')) r();
  }, 1500);
};

// ---- theme ----
const themeBtn = $('#theme');
const applyTheme = (t) => {
  if (t) document.documentElement.dataset.theme = t; else delete document.documentElement.dataset.theme;
  const dark = t ? t === 'dark' : matchMedia('(prefers-color-scheme: dark)').matches;
  themeBtn.textContent = dark ? 'Light' : 'Dark';
};
let theme = null;
try { theme = localStorage.getItem('rtp-theme'); } catch { /* private mode */ }
applyTheme(theme);
themeBtn.onclick = () => {
  const dark = themeBtn.textContent === 'Dark';
  theme = dark ? 'dark' : 'light';
  try { localStorage.setItem('rtp-theme', theme); } catch { /* ignore */ }
  applyTheme(theme);
};

wireViewer();
const fromHash = () => (location.hash.slice(1) in RENDER ? location.hash.slice(1) : 'scenarios');
window.addEventListener('hashchange', () => select(fromHash()));
select(fromHash());
