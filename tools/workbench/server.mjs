#!/usr/bin/env node
// RTP workbench: pain.013 generator, simulated Payment App (pain.001 in, pain.002 out over MQ), creditor inbox
// (pain.014 out of FileAct), performance runs, and the dashboard that shows and explains every step.
// Zero dependencies: Node 20+.   node tools/workbench/server.mjs   then open http://localhost:8090
import http from 'node:http';
import fs from 'node:fs/promises';
import { createReadStream, readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { StompClient } from './lib/stomp.mjs';
import { PaymentApp, DEFAULT_POLICY } from './lib/paymentApp.mjs';
import { CreditorInbox } from './lib/creditor.mjs';
import { generate, hostile, duplicateMsgId, SCENARIOS as RTP_SCENARIOS, DEFAULTS as GEN_DEFAULTS } from './lib/pain013.mjs';
import { SCENARIOS } from './lib/scenarios.mjs';
import { PerfRunner } from './lib/perf.mjs';
import { DrillRunner } from './lib/drillRunner.mjs';
import { MetricsSampler } from './lib/metrics.mjs';
import { ContentionTest } from './lib/contention.mjs';
import { Settings } from './lib/settings.mjs';
import { servicePid, startService } from './lib/drills.mjs';
import { execSync } from 'node:child_process';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '..', '..');
/**
 * The JDK the service needs (Java 27): JAVA_HOME, else RTP_JAVA_HOME in the project's .env, else the first JDK 27
 * found in the usual install folders. Without one the dashboard cannot start, stop or restart the service.
 */
function findJavaHome() {
  const is27 = (dir) => {
    try { return /JAVA_VERSION="27/.test(readFileSync(path.join(dir, 'release'), 'utf8')); } catch { return false; }
  };
  let fromEnvFile;
  try { fromEnvFile = /^RTP_JAVA_HOME=(.+)$/m.exec(readFileSync(path.join(root, '.env'), 'utf8'))?.[1]?.trim(); } catch { /* no .env */ }
  for (const c of [process.env.JAVA_HOME, fromEnvFile]) if (c && is27(c)) return c;
  const bases = process.platform === 'win32'
    ? ['C:\\JAVA', 'C:\\Program Files\\Java', 'C:\\Program Files\\Eclipse Adoptium', 'C:\\Program Files\\Microsoft']
    : ['/usr/lib/jvm', '/opt/java', '/Library/Java/JavaVirtualMachines', path.join(process.env.HOME ?? '', '.sdkman/candidates/java')];
  for (const base of bases) {
    let names = [];
    try { names = readdirSync(base); } catch { continue; }
    for (const n of names.sort().reverse()) {
      for (const dir of [path.join(base, n), path.join(base, n, 'Contents', 'Home')]) if (is27(dir)) return dir;
    }
  }
  return process.env.JAVA_HOME || fromEnvFile || null;   // not 27, or unknown: let Maven say so
}

const CONFIG = {
  port: Number(process.env.WORKBENCH_PORT ?? 8090),
  appUrl: process.env.APP_URL ?? 'http://localhost:8080',
  stompHost: process.env.STOMP_HOST ?? '127.0.0.1',
  stompPort: Number(process.env.STOMP_PORT ?? 61613),
  inbox: path.resolve(process.env.FILEACT_IN ?? path.join(root, 'sim-data/fileact/in')),
  outbox: path.resolve(process.env.FILEACT_OUT ?? path.join(root, 'sim-data/fileact/out/pain014')),
  archive: path.resolve(process.env.FILEACT_ARCHIVE ?? path.join(root, 'sim-data/fileact/archive')),
  runs: path.resolve(process.env.WORKBENCH_RUNS ?? path.join(here, 'runs')),
  javaHome: findJavaHome(),
};

// ---- events (server-sent to the dashboard) ----
const events = [];
const listeners = new Set();
function emit(e) {
  const ev = { at: new Date().toISOString(), ...e };
  events.unshift(ev);
  if (events.length > 500) events.length = 500;
  for (const res of listeners) res.write(`data: ${JSON.stringify(ev)}\n\n`);
}

// ---- the service, through its inspection API ----
const app = {
  async raw(p, init = {}) {
    const { timeoutMs = 15000, ...rest } = init;
    return fetch(CONFIG.appUrl + p, { ...rest, signal: AbortSignal.timeout(timeoutMs) });
  },
  async json(p, init) {
    const r = await this.raw(p, init);
    if (!r.ok) throw new Error(`${p}: HTTP ${r.status}`);
    return r.json();
  },
  async text(p) {
    const r = await this.raw(p);
    if (!r.ok) throw new Error(`${p}: HTTP ${r.status}`);
    return r.text();
  },
};

// ---- MQ, Payment App, creditor ----
const stomp = new StompClient({ host: CONFIG.stompHost, port: CONFIG.stompPort }).start();
stomp.on('connected', () => emit({ kind: 'system', text: `Connected to the broker (STOMP ${CONFIG.stompHost}:${CONFIG.stompPort})` }));
stomp.on('disconnected', (why) => emit({ kind: 'error', text: `Lost the broker: ${why}. Retrying.` }));
stomp.on('stomp-error', (m) => emit({ kind: 'error', text: `Broker error: ${m}` }));
const paymentApp = new PaymentApp(stomp);
paymentApp.on('event', emit);
const deadLetters = [];
for (const [queue, level] of [['RTP.PAIN002.DLQ.L1', 'L1'], ['RTP.PAIN002.DLQ.L2', 'L2']]) {
  stomp.subscribe(queue, ({ headers, body }) => {
    deadLetters.unshift({ level, queue, at: new Date().toISOString(), reason: headers.rtpDeadLetterReason,
      deliveries: headers.rtpDeliveryCount, msgId: /<MsgId>([^<]*)</.exec(body)?.[1] ?? null, body });
    emit({ kind: 'dlq', text: `${level} dead letter: ${headers.rtpDeadLetterReason ?? ''}` });
  });
}
const creditor = new CreditorInbox(CONFIG.outbox).start();
creditor.on('event', emit);

// ---- generated files ----
const generated = new Map(); // name -> { name, run, kind, expected, documents, droppedAt, xml? }
// Kept on disk, so a restarted workbench can still check and resend what it generated before.
const GENERATED_FILE = path.join(CONFIG.runs, 'generated.json');
try {
  for (const g of JSON.parse(await fs.readFile(GENERATED_FILE, 'utf8'))) generated.set(g.name, g);
} catch { /* first start */ }
let saveTimer = null;
const saveGenerated = () => {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(async () => {
    await fs.mkdir(CONFIG.runs, { recursive: true });
    const keep = [...generated.values()].slice(-200); // newest 200; perf files carry no XML
    await fs.writeFile(GENERATED_FILE, JSON.stringify(keep));
  }, 500);
};
async function dropFile(f, { keepXml = true } = {}) {
  await fs.mkdir(CONFIG.inbox, { recursive: true });
  const part = path.join(CONFIG.inbox, f.name + '.part'); // written under another name, then renamed (gateway rule)
  await fs.writeFile(part, f.xml);
  await fs.rename(part, path.join(CONFIG.inbox, f.name));
  const rtps = f.documents?.reduce((n, d) => n + d.rtps.length, 0) ?? 0;
  generated.set(f.name, { name: f.name, run: f.run, kind: f.kind ?? 'generated', expected: f.expected ?? null,
    documents: f.documents ?? [], rtps, bytes: Buffer.byteLength(f.xml), droppedAt: new Date().toISOString(),
    xml: keepXml && f.xml.length < 5_000_000 ? f.xml : null });
  saveGenerated();
  emit({ kind: 'pain013', text: `Dropped ${f.name} in the FileAct inbox${rtps ? `: ${rtps} RTPs` : ''}`, ref: f.name });
}
const perf = new PerfRunner({ app, dropFile: (f) => dropFile(f, { keepXml: false }), paymentApp, creditor, dir: CONFIG.runs, emit });
const drills = new DrillRunner({ root, dir: CONFIG.runs, appUrl: CONFIG.appUrl, workbenchUrl: `http://localhost:${CONFIG.port}`,
  javaHome: CONFIG.javaHome, emit });
const metrics = new MetricsSampler(app).start();
const settings = new Settings(path.join(root, '.env'));

// ---- connection settings (Control tab): .env, tested by the service before it restarts on them ----
async function postToService(p, body) {
  const r = await app.raw(p, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body), timeoutMs: 30000 });
  if (r.status === 404) return null;
  if (!r.ok) throw new Error(`${p}: HTTP ${r.status}`);
  return r.json();
}
async function testDatabase(form) {
  if ((form.vendor ?? 'h2') === 'h2') return { ok: true, note: 'H2 runs inside the service: nothing to connect to.' };
  const password = form.password || await settings.password('db');
  const r = await postToService('/api/ops/connections/test-database', { ...form, password });
  return r ?? { ok: false, error: 'The service has no connection test (start it with the local profile, rtp.ops.connection-test-enabled).' };
}
async function testMq(form) {
  if ((form.transport ?? 'embedded') === 'embedded') return { ok: true, note: 'The embedded broker runs inside the service: nothing to connect to.' };
  const password = form.password || await settings.password('mq');
  const queues = [form.pain001Queue || 'RTP.PAIN001.OUT', form.pain002Queue || 'RTP.PAIN002.IN', form.dlqL1 || 'RTP.PAIN002.DLQ.L1', form.dlqL2 || 'RTP.PAIN002.DLQ.L2'];
  const r = await postToService('/api/ops/connections/test-mq', { ...form, port: form.port ? Number(form.port) : 1414, password, queues });
  return r ?? { ok: false, error: 'This service was started without the IBM MQ client, so it cannot test MQ. Save with transport IBM MQ and restart: the restart adds -Pibmmq. Then test again.' };
}
/** Start, stop or restart the local service; one operation at a time. */
let serviceOp = null;   // { action, since }
let restarting = null;  // the running operation's promise
async function waitForHealth(ms) {
  const until = Date.now() + ms;
  while (Date.now() < until) {
    try { if ((await app.raw('/actuator/health', { timeoutMs: 3000 })).ok) return true; } catch { /* not yet */ }
    await new Promise((r) => setTimeout(r, 2000));
  }
  return false;
}
async function stopRunningService() {
  const pid = servicePid(CONFIG.appUrl);
  if (!pid) return false;
  execSync(process.platform === 'win32' ? `taskkill /T /F /PID ${pid}` : `kill ${pid}`, { stdio: 'ignore' });
  for (let i = 0; i < 30 && servicePid(CONFIG.appUrl); i++) await new Promise((r) => setTimeout(r, 1000));
  return pid;
}
function serviceControl(action) {
  if (restarting) throw new Error(`The service is already busy (${serviceOp?.action})`);
  if (action !== 'start' && perf.current && !perf.current.finishedAt) throw new Error('A performance run is in progress; wait for it to finish');
  if (action !== 'start' && drills.current && !drills.current.finishedAt) throw new Error('A drill is in progress; wait for it to finish');
  if (action !== 'stop' && !CONFIG.javaHome) {
    throw new Error('No JDK 27 found. Set JAVA_HOME (or RTP_JAVA_HOME in .env) to a JDK 27 and restart the workbench.');
  }
  const running = servicePid(CONFIG.appUrl);
  if (action === 'start' && running) throw new Error(`The service is already running (process ${running})`);
  serviceOp = { action, since: new Date().toISOString() };
  restarting = (async () => {
    if (action !== 'start') {
      const pid = await stopRunningService();
      emit({ kind: 'system', text: pid ? `Stopped the service (process ${pid})` : 'The service was not running' });
      if (action === 'stop') return false;
    }
    emit({ kind: 'system', text: `Starting the service with the local profile (${action === 'restart' ? 'new settings; ' : ''}log: sim-data/logs/service.log). The first start compiles it and can take a few minutes.` });
    await startService({ root, javaHome: CONFIG.javaHome, logName: 'app.log' });
    const up = await waitForHealth(8 * 60000);
    emit({ kind: 'system', text: up ? 'The service is up' : 'The service did not come up within 8 minutes: see sim-data/logs/app.log (Maven) and service.log' });
    return up;
  })().finally(() => { restarting = null; serviceOp = null; });
  return { action, started: true, javaHome: CONFIG.javaHome };
}
const restartService = () => serviceControl('restart');
const contention = new ContentionTest({
  app, paymentApp, emit,
  dropFiles: async (count, rtpsPerFile) => {
    for (const f of generate({ files: count, rtpsPerDocument: rtpsPerFile })) await dropFile(f, { keepXml: false });
  },
});

// ---- expectation check: what the generator meant vs what the service did ----
const ACCEPTED_FAMILY = new Set(['RTP_ACCEPTED', 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH', 'SETTLED', 'PAYMENT_REJECTED', 'TIMED_OUT']);
async function check(name) {
  const g = generated.get(name);
  if (!g) throw new Error(`No generated file ${name}`);
  const files = await app.json('/api/files?limit=500');
  const f = files.find((x) => x.fileName === name);
  if (!f) return { name, status: 'not picked up yet', expected: g.expected, rows: [] };
  const detail = await app.json(`/api/files/${f.id}`);
  // EndToEndIds are not unique (that is what the AM05 rule is about), so keep every row per EndToEndId.
  const actual = new Map();
  for (let offset = 0; ; offset += 1000) {
    const page = await app.json(`/api/files/${f.id}/rtps?limit=1000&offset=${offset}`);
    for (const r of page) {
      if (!actual.has(r.endToEndId)) actual.set(r.endToEndId, []);
      actual.get(r.endToEndId).push(r);
    }
    if (page.length < 1000) break;
  }
  const verdictOf = (rtp, a) => {
    const [want, code] = rtp.expected.split(' ');
    if (!a) return 'pending';
    if (want === 'RTP_ACCEPTED') return ACCEPTED_FAMILY.has(a.currentStatus) ? 'pass' : a.currentStatus === 'RECEIVED' ? 'pending' : 'fail';
    if (a.currentStatus === 'RECEIVED') return 'pending';
    if (a.currentStatus === want && a.statusReasonCode === code) return 'pass';
    return rtp.scenario === 'pastExecution' && ACCEPTED_FAMILY.has(a.currentStatus) ? 'pass (before cut-off)' : 'fail';
  };
  const used = new Set();
  const rows = [];
  for (const d of g.documents) {
    for (const rtp of d.rtps) {
      // a schema-invalid EndToEndId is stored clipped to 35 characters
      const candidates = (actual.get(rtp.endToEndId)
        ?? [...actual.entries()].find(([e]) => e && e.length === 35 && rtp.endToEndId.startsWith(e.slice(0, 28)))?.[1] ?? [])
        .filter((x) => !used.has(x.instrId));
      // among RTPs sharing an EndToEndId, pair each expectation with a row that fulfils it if there is one
      const a = candidates.find((x) => verdictOf(rtp, x).startsWith('pass')) ?? candidates[0];
      if (a) used.add(a.instrId);
      // A file rejected as a whole: the guilty Document is rejected with its own code (expectedGroup), every other
      // Document with NARR ("file rejected because of another Document"). Compare at Document level.
      const doc = detail.documents?.find((x) => x.msgId === d.msgId);
      const wantGroup = d.expectedGroup ? d.expectedGroup.split(' ').at(-1) : detail.status === 'REJECTED_CONTROL_TOTALS' ? 'NARR' : null;
      const verdict = detail.status !== 'ACCEPTED'
        ? (wantGroup && doc?.groupStatus === 'RJCT' && doc.groupReasonCode === wantGroup) || (d.expectedGroup && !doc) ? 'pass' : 'fail'
        : verdictOf(rtp, a);
      rows.push({ document: d.msgId, endToEndId: rtp.endToEndId, scenario: rtp.scenario,
        expected: detail.status !== 'ACCEPTED' && wantGroup ? `Document rejected: ${wantGroup}` : rtp.expected,
        instrId: a?.instrId ?? null,
        actual: detail.status !== 'ACCEPTED' ? (doc?.groupStatus ? `Document rejected: ${doc.groupReasonCode}` : `file ${detail.status}`)
          : a ? `${a.currentStatus}${a.statusReasonCode ? ' ' + a.statusReasonCode : ''}` : null,
        reported: (creditor.byE2e.get(a?.endToEndId ?? rtp.endToEndId) ?? []).map((x) => x.code + (x.reason ? ' ' + x.reason : '')),
        verdict });
    }
  }
  const summary = {};
  for (const r of rows) summary[r.verdict] = (summary[r.verdict] ?? 0) + 1;
  return { name, fileId: f.id, fileStatus: detail.status, expected: g.expected ?? (g.documents.map((d) => d.expectedGroup).filter(Boolean).join('; ') || null), summary, rows };
}

/**
 * Starts again from nothing: the service empties its database (local profile only), and the workbench empties the
 * FileAct folders and forgets what it generated, received and sent. Run history can be kept for comparison.
 */
async function cleanup({ keepHistory = true } = {}) {
  if (perf.current && !perf.current.finishedAt) throw new Error('A performance run is in progress; wait for it to finish');
  if (drills.current && !drills.current.finishedAt) throw new Error('A drill is in progress; wait for it to finish');
  emit({ kind: 'system', text: 'Data cleanup started: the service pauses its jobs and empties its database' });
  const r = await app.raw('/api/ops/reset', { method: 'POST', timeoutMs: 600000 });
  if (!r.ok) throw new Error(r.status === 403 ? 'The service does not allow a data reset: run it with the local profile' : `Reset failed: HTTP ${r.status}`);
  const service = await r.json();
  let files = 0;
  const emptyDir = async (dir) => {
    let entries = [];
    try { entries = await fs.readdir(dir); } catch { return; }
    for (const name of entries) {
      const p = path.join(dir, name);
      const stat = await fs.stat(p);
      if (stat.isDirectory()) {
        await emptyDir(p);
        await fs.rmdir(p).catch(() => {});
      } else {
        await fs.rm(p, { force: true });
        files++;
      }
    }
  };
  await emptyDir(CONFIG.inbox);
  await emptyDir(CONFIG.archive);
  await emptyDir(CONFIG.outbox);
  generated.clear();
  saveGenerated();
  paymentApp.pain001s.clear();
  paymentApp.sent.length = 0;
  deadLetters.length = 0;
  creditor.reports.clear();
  creditor.byE2e.clear();
  let runs = 0;
  if (!keepHistory) {
    for (const n of await fs.readdir(CONFIG.runs).catch(() => [])) {
      if (/^(run|drill)-.*\.json$/.test(n)) {
        await fs.rm(path.join(CONFIG.runs, n), { force: true });
        runs++;
      }
    }
  }
  const rows = Object.values(service.deleted).reduce((a, b) => a + b, 0);
  events.length = 0;
  emit({ kind: 'system', text: `Data cleaned up: ${rows.toLocaleString('en-GB')} database rows, ${files} files${keepHistory ? '' : `, ${runs} saved runs`}` });
  return { rows, deleted: service.deleted, files, runs, millis: service.millis };
}

async function runScenario(s) {
  if (s.policy) paymentApp.setPolicy(structuredClone(s.policy));
  if (s.hostile) {
    const h = hostile(s.hostile);
    await dropFile({ ...h, kind: 'hostile', documents: [] });
    return { dropped: [h.name] };
  }
  const files = generate(s.generate ?? {});
  for (const f of files) await dropFile(f);
  const dropped = files.map((f) => f.name);
  if (s.then) {
    setTimeout(async () => {
      for (const step of s.then) {
        const original = files[0];
        if (step === 'resend-identical') await dropFile({ ...original, name: original.name.replace('.xml', '-resent.xml'), kind: 'duplicate', expected: 'REJECTED_DUPLICATE (same bytes), no Status Report' });
        if (step === 'resend-same-msgid') await dropFile({ ...duplicateMsgId(original), documents: [], kind: 'duplicate' });
      }
    }, 6000);
  }
  return { dropped };
}

// ---- HTTP ----
const TYPES = { '.html': 'text/html; charset=utf-8', '.mjs': 'text/javascript', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.json': 'application/json' };
const send = (res, status, body, type = 'application/json') => {
  res.writeHead(status, { 'content-type': type, 'cache-control': 'no-store' });
  res.end(typeof body === 'string' ? body : JSON.stringify(body));
};
const readBody = async (req) => {
  let s = '';
  for await (const c of req) {
    s += c;
    if (s.length > 20_000_000) throw new Error('body too large');
  }
  return s ? JSON.parse(s) : {};
};

const routes = [
  ['GET', /^\/api\/state$/, async () => {
    let appUp = false;
    let health = null;
    try {
      health = await app.json('/actuator/health');
      appUp = true;
    } catch { /* down */ }
    return { config: { appUrl: CONFIG.appUrl, stomp: `${CONFIG.stompHost}:${CONFIG.stompPort}`, inbox: CONFIG.inbox, outbox: CONFIG.outbox },
      appUp, health, brokerUp: stomp.connected,
      service: { op: serviceOp?.action ?? null, since: serviceOp?.since ?? null, canStart: Boolean(CONFIG.javaHome), javaHome: CONFIG.javaHome }, paymentApp: paymentApp.summary(), creditorReports: creditor.reports.size,
      generated: generated.size, deadLetters: deadLetters.length, perf: perf.current && { id: perf.current.id, status: perf.current.status } };
  }],
  ['GET', /^\/api\/events$/, async () => events.slice(0, 200)],
  ['GET', /^\/api\/generator$/, async () => ({ defaults: GEN_DEFAULTS, scenarios: RTP_SCENARIOS })],
  ['POST', /^\/api\/generate$/, async (b) => {
    const files = generate(b.options ?? {});
    if (b.drop) for (const f of files) await dropFile(f);
    return files.map((f) => ({ name: f.name, xml: f.xml.length > 200_000 ? f.xml.slice(0, 200_000) + '\n<!-- preview truncated -->' : f.xml,
      bytes: Buffer.byteLength(f.xml), documents: f.documents.map((d) => ({ msgId: d.msgId, rtps: d.rtps.length, expectedGroup: d.expectedGroup ?? null })),
      expected: Object.entries(f.documents.flatMap((d) => d.rtps).reduce((m, r) => ({ ...m, [r.expected]: (m[r.expected] ?? 0) + 1 }), {})), dropped: !!b.drop }));
  }],
  ['POST', /^\/api\/generate\/hostile$/, async (b) => {
    const h = hostile(b.kind);
    await dropFile({ ...h, kind: 'hostile', documents: [] });
    return h;
  }],
  ['POST', /^\/api\/generate\/resend$/, async (b) => {
    const g = generated.get(b.name);
    if (!g?.xml) throw new Error(`Nothing to resend for ${b.name}`);
    const f = b.sameMsgId ? { ...duplicateMsgId({ name: g.name, xml: g.xml }), documents: [] }
      : { name: g.name.replace('.xml', `-resent-${Date.now().toString(36)}.xml`), xml: g.xml, documents: [], expected: 'REJECTED_DUPLICATE (same bytes)' };
    await dropFile({ ...f, kind: 'duplicate' });
    return { name: f.name };
  }],
  ['GET', /^\/api\/generated$/, async () => [...generated.values()].map(({ xml, documents, ...g }) => ({ ...g, documents: documents.length })).reverse()],
  ['GET', /^\/api\/generated\/([^/]+)\/xml$/, async (_, [name]) => generated.get(decodeURIComponent(name))?.xml ?? ''],
  ['GET', /^\/api\/check\/([^/]+)$/, async (_, [name]) => check(decodeURIComponent(name))],
  ['GET', /^\/api\/scenarios$/, async () => SCENARIOS],
  ['POST', /^\/api\/scenarios\/([^/]+)$/, async (_, [id]) => {
    const s = SCENARIOS.find((x) => x.id === id);
    if (!s) throw new Error(`No scenario ${id}`);
    emit({ kind: 'scenario', text: `Scenario: ${s.title}` });
    return runScenario(s);
  }],
  ['GET', /^\/api\/payment-app$/, async () => ({ ...paymentApp.summary(), defaults: DEFAULT_POLICY })],
  ['PUT', /^\/api\/payment-app\/policy$/, async (b) => paymentApp.setPolicy(b)],
  ['GET', /^\/api\/payment-app\/pain001$/, async () => [...paymentApp.pain001s.values()].reverse().map(({ xml, parsed, answers, ...e }) => ({
    ...e, payments: parsed.payments, pmtInfs: parsed.pmtInfs.length, ctrlSum: parsed.ctrlSum, answers: answers.map(({ xml: x, ...a }) => a) }))],
  ['GET', /^\/api\/payment-app\/pain001\/([^/]+)$/, async (_, [id]) => {
    const e = paymentApp.pain001s.get(decodeURIComponent(id));
    if (!e) throw new Error('unknown pain.001');
    return { ...e, answers: e.answers };
  }],
  ['POST', /^\/api\/payment-app\/answer$/, async (b) => ({ xml: await paymentApp.answer(b.msgId, b) })],
  ['POST', /^\/api\/payment-app\/send$/, async (b) => paymentApp.sendRaw(b.xml)],
  ['GET', /^\/api\/payment-app\/pain002$/, async () => paymentApp.sent.slice(0, 300)],
  ['GET', /^\/api\/creditor$/, async () => creditor.list()],
  ['GET', /^\/api\/creditor\/([^/]+)$/, async (_, [name]) => creditor.xml(decodeURIComponent(name))],
  ['GET', /^\/api\/dead-letters$/, async () => deadLetters],
  ['GET', /^\/api\/perf$/, async () => ({ current: perf.current, runs: await perf.list() })],
  ['GET', /^\/api\/perf\/([^/]+)$/, async (_, [id]) => perf.get(id)],
  ['POST', /^\/api\/perf$/, async (b) => perf.start(b)],
  ['GET', /^\/api\/drills$/, async () => drills.summary()],
  ['GET', /^\/api\/drills\/([^/]+)$/, async (_, [id]) => drills.get(id)],
  ['POST', /^\/api\/drills$/, async (b) => drills.start(b)],
  ['POST', /^\/api\/cleanup$/, async (b) => cleanup(b)],
  ['GET', /^\/api\/settings$/, async () => {
    const view = await settings.view();
    const current = await app.json('/api/ops/connections').catch(() => null);
    return { ...view, current, restarting: Boolean(restarting), canRestart: Boolean(CONFIG.javaHome) };
  }],
  ['PUT', /^\/api\/settings\/(db|mq)$/, async (b, [kind]) => settings.save(kind, b)],
  ['POST', /^\/api\/settings\/db\/test$/, async (b) => testDatabase(b)],
  ['POST', /^\/api\/settings\/mq\/test$/, async (b) => testMq(b)],
  ['POST', /^\/api\/settings\/restart$/, async () => restartService()],
  ['POST', /^\/api\/service\/(start|stop|restart)$/, async (_, [action]) => serviceControl(action)],
  ['GET', /^\/api\/metrics$/, async (_, __, url) => metrics.since(Number(url.searchParams.get('minutes') ?? 15))],
  ['GET', /^\/api\/contention$/, async () => ({ current: contention.current, history: contention.history })],
  ['POST', /^\/api\/contention$/, async (b) => contention.start(b)],
];

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x');
  try {
    if (url.pathname === '/api/stream') {
      res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store', connection: 'keep-alive' });
      res.write('retry: 2000\n\n');
      listeners.add(res);
      req.on('close', () => listeners.delete(res));
      return;
    }
    if (url.pathname.startsWith('/app/')) { // proxy to the service: inspection, ops, exceptions, reconciliation, actuator
      const target = url.pathname.slice(4) + url.search;
      const body = req.method === 'GET' ? undefined : JSON.stringify(await readBody(req));
      const r = await app.raw(target, { method: req.method, body, headers: body ? { 'content-type': 'application/json' } : {} });
      res.writeHead(r.status, { 'content-type': r.headers.get('content-type') ?? 'text/plain', 'cache-control': 'no-store' });
      return res.end(Buffer.from(await r.arrayBuffer()));
    }
    for (const [method, re, handler] of routes) {
      const m = re.exec(url.pathname);
      if (m && req.method === method) {
        const out = await handler(method === 'GET' ? {} : await readBody(req), m.slice(1), url);
        return send(res, 200, out, typeof out === 'string' ? 'application/xml' : 'application/json');
      }
    }
    let file = path.normalize(path.join(here, 'public', url.pathname === '/' ? 'index.html' : url.pathname));
    if (!file.startsWith(path.join(here, 'public'))) return send(res, 403, { error: 'forbidden' });
    await fs.access(file);
    res.writeHead(200, { 'content-type': TYPES[path.extname(file)] ?? 'application/octet-stream', 'cache-control': 'no-store' });
    createReadStream(file).pipe(res);
  } catch (e) {
    const status = e.code === 'ENOENT' ? 404 : e.cause?.code === 'ECONNREFUSED' ? 502 : 400;
    send(res, status, { error: status === 502 ? `The service at ${CONFIG.appUrl} is not reachable. Start it with ./mvnw -Plocal spring-boot:run` : e.message });
  }
});

server.listen(CONFIG.port, '127.0.0.1', () => {
  console.log(`RTP workbench on http://localhost:${CONFIG.port}`);
  console.log(`  service ${CONFIG.appUrl} | broker STOMP ${CONFIG.stompHost}:${CONFIG.stompPort}`);
  console.log(`  FileAct in ${CONFIG.inbox} | pain.014 out ${CONFIG.outbox}`);
  emit({ kind: 'system', text: 'Workbench started' });
});
