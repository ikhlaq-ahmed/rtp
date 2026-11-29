// Performance runs: drop N generated RTPs, let the simulated Payment App settle them, and sample the service
// every second until the creditor has a final Status Report for every RTP. Records per-stage progress, the
// time each stage completed, throughput, and the service's heap and CPU from /actuator/prometheus.
import fs from 'node:fs/promises';
import path from 'node:path';
import { generate } from './pain013.mjs';

const FINAL_CODES = new Set(['ACSC', 'RJCT']);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export function parsePrometheus(text) {
  let heap = 0;
  let cpu = null;
  const counters = {};
  for (const line of text.split('\n')) {
    if (line.startsWith('#') || !line.trim()) continue;
    const sp = line.lastIndexOf(' ');
    const name = line.slice(0, sp);
    const value = Number(line.slice(sp + 1));
    if (name.startsWith('jvm_memory_used_bytes') && name.includes('area="heap"')) heap += value;
    else if (name === 'process_cpu_usage') cpu = value;
    else if (name.startsWith('rtp_')) counters[name] = value;
  }
  return { heapMb: Math.round(heap / 1048576), cpu, counters };
}

export class PerfRunner {
  constructor({ app, dropFile, paymentApp, creditor, dir, emit }) {
    Object.assign(this, { app, dropFile, paymentApp, creditor, dir, emit });
    this.current = null;
  }

  async list() {
    await fs.mkdir(this.dir, { recursive: true });
    const names = (await fs.readdir(this.dir)).filter((n) => n.startsWith('run-') && n.endsWith('.json')).sort().reverse();
    const runs = [];
    for (const n of names.slice(0, 50)) {
      const r = JSON.parse(await fs.readFile(path.join(this.dir, n), 'utf8'));
      runs.push({ ...r, samples: undefined });
    }
    return runs;
  }

  async get(id) {
    if (this.current?.id === id) return this.current;
    if (!/^[A-Za-z0-9-]+$/.test(id)) throw new Error('bad id');
    return JSON.parse(await fs.readFile(path.join(this.dir, `${id}.json`), 'utf8'));
  }

  start(params) {
    if (this.current && !this.current.finishedAt) throw new Error('A performance run is already in progress');
    const p = { rtps: 1000, files: 1, documentsPerFile: 1, delayMs: 0, actcFirst: false, timeoutSec: 900, ...params };
    const id = `run-${new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19)}`;
    this.current = { id, params: p, startedAt: new Date().toISOString(), samples: [], milestones: {}, status: 'running' };
    this.#run(this.current).catch((e) => {
      this.current.status = 'failed';
      this.current.error = e.message;
      this.current.finishedAt = new Date().toISOString();
      this.emit({ kind: 'error', text: `Performance run failed: ${e.message}` });
    });
    return this.current;
  }

  async #run(run) {
    const p = run.params;
    const previous = structuredClone(this.paymentApp.policy);
    this.paymentApp.setPolicy({ mode: 'auto', paused: false, delayMs: p.delayMs, actcFirst: p.actcFirst,
      settlePct: 100, rejectPct: 0, chaos: Object.fromEntries(Object.keys(previous.chaos).map((k) => [k, 0])) });
    try {
      const perDoc = Math.ceil(p.rtps / (p.files * p.documentsPerFile));
      const files = generate({ files: p.files, documentsPerFile: p.documentsPerFile, rtpsPerDocument: perDoc, mix: {} });
      const total = files.reduce((n, f) => n + f.documents.reduce((m, d) => m + d.rtps.length, 0), 0);
      const e2es = files.flatMap((f) => f.documents.flatMap((d) => d.rtps.map((r) => r.endToEndId)));
      run.total = total;
      run.bytes = files.reduce((n, f) => n + Buffer.byteLength(f.xml), 0);
      this.emit({ kind: 'perf', text: `Performance run ${run.id}: ${total} RTPs in ${files.length} file(s), ${(run.bytes / 1048576).toFixed(1)} MB` });

      const t0 = Date.now();
      for (const f of files) await this.dropFile(f);
      const names = new Set(files.map((f) => f.name));
      let fileIds = [];
      const mark = (name, cond, t) => {
        if (cond && run.milestones[name] === undefined) run.milestones[name] = t;
      };

      while (true) {
        await sleep(1000);
        const t = (Date.now() - t0) / 1000;
        if (fileIds.length < names.size) {
          const listed = await this.app.json('/api/files?limit=200');
          fileIds = listed.filter((f) => names.has(f.fileName)).map((f) => f.id);
        }
        const by = {};
        for (const id of fileIds) {
          const f = await this.app.json(`/api/files/${id}`);
          for (const [k, v] of Object.entries(f.rtpsByStatus)) by[k] = (by[k] ?? 0) + v;
        }
        const count = (...ks) => ks.reduce((n, k) => n + (by[k] ?? 0), 0);
        const received = Object.values(by).reduce((a, b) => a + b, 0);
        let reported = 0;
        for (const e of e2es) {
          if ((this.creditor.byE2e.get(e) ?? []).some((x) => FINAL_CODES.has(x.code))) reported++;
        }
        let metrics = {};
        try {
          metrics = parsePrometheus(await this.app.text('/actuator/prometheus'));
        } catch {
          // metrics are optional
        }
        const sample = {
          t,
          received,
          decided: received - count('RECEIVED'),
          sentToPaymentApp: count('IN_PAIN001', 'PAYMENT_ACCEPTED_TECH', 'SETTLED', 'PAYMENT_REJECTED', 'TIMED_OUT'),
          settled: count('SETTLED'),
          reported,
          heapMb: metrics.heapMb ?? null,
          cpu: metrics.cpu ?? null,
        };
        run.samples.push(sample);
        mark('ingested', received === total, t);
        mark('decided', sample.decided === total, t);
        mark('sentToPaymentApp', sample.sentToPaymentApp === total, t);
        mark('settled', sample.settled === total, t);
        mark('reported', reported === total, t);
        if (reported === total || t > p.timeoutSec) break;
      }
      const end = run.milestones.reported ?? run.samples.at(-1).t;
      run.status = run.milestones.reported !== undefined ? 'completed' : 'timed out';
      run.durationSec = end;
      run.throughput = Math.round(total / end);
      run.heapPeakMb = Math.max(...run.samples.map((s) => s.heapMb ?? 0));
      run.cpuPeak = Math.max(...run.samples.map((s) => s.cpu ?? 0));
      this.emit({ kind: 'perf', text: `Performance run ${run.id} ${run.status}: ${total} RTPs in ${end.toFixed(0)} s, ${run.throughput} RTPs/s end to end` });
    } finally {
      this.paymentApp.setPolicy(previous);
      run.finishedAt = new Date().toISOString();
      if (run.status === 'running') run.status = 'failed';
      await fs.mkdir(this.dir, { recursive: true });
      await fs.writeFile(path.join(this.dir, `${run.id}.json`), JSON.stringify(run, null, 1));
    }
  }
}
