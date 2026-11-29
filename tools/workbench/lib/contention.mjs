// Contention test: put the database under concurrent pressure on purpose and count what it costs. Several files
// land at once, the Payment App answers instantly, and every background job is fired over and over in parallel
// while the files flow, so the same RTP rows are read and written by many transactions at the same time.
// Records deadlocks, lock timeouts, optimistic conflicts and pool waits before and after.
const JOBS = ['report', 'sweep-timeouts', 'reconcile', 'decide', 'build-payments', 'publish-outbox'];
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export class ContentionTest {
  constructor({ app, dropFiles, paymentApp, emit }) {
    Object.assign(this, { app, dropFiles, paymentApp, emit });
    this.current = null;
    this.history = [];
  }

  start({ files = 4, rtpsPerFile = 2500, seconds = 60, parallel = 4 }) {
    if (this.current && !this.current.finishedAt) throw new Error('A contention test is already running');
    const run = { id: Date.now().toString(36), params: { files, rtpsPerFile, seconds, parallel }, startedAt: new Date().toISOString(),
      status: 'running', jobCalls: 0, jobErrors: 0, poolWaitMax: 0, poolActiveMax: 0, samples: [] };
    this.current = run;
    this.#run(run).catch((e) => { run.status = 'failed'; run.error = e.message; })
      .finally(() => { run.finishedAt = new Date().toISOString(); this.history.unshift({ ...run, samples: undefined }); this.history.length = Math.min(this.history.length, 20); });
    return run;
  }

  async #run(run) {
    const { files, rtpsPerFile, seconds, parallel } = run.params;
    run.before = await this.app.json('/api/db/contention');
    const previous = structuredClone(this.paymentApp.policy);
    this.paymentApp.setPolicy({ mode: 'auto', paused: false, delayMs: 0, actcFirst: true, finalDelayMs: 0, settlePct: 90, rejectPct: 10 });
    this.emit({ kind: 'perf', text: `Contention test: ${files} files of ${rtpsPerFile.toLocaleString('en-GB')} RTPs at once, every job fired ${parallel} at a time for ${seconds} s` });
    try {
      await this.dropFiles(files, rtpsPerFile);
      const end = Date.now() + seconds * 1000;
      const worker = async () => {
        while (Date.now() < end) {
          const job = JOBS[Math.floor(Math.random() * JOBS.length)];
          try {
            const r = await this.app.raw(`/api/ops/${job}`, { method: 'POST', timeoutMs: 120000 });
            run.jobCalls++;
            if (!r.ok) run.jobErrors++;
          } catch {
            run.jobErrors++;
          }
        }
      };
      const sampler = (async () => {
        while (Date.now() < end) {
          try {
            const p = await this.app.json('/api/db/pool');
            run.poolWaitMax = Math.max(run.poolWaitMax, p.waiting ?? 0);
            run.poolActiveMax = Math.max(run.poolActiveMax, p.active ?? 0);
            run.samples.push({ t: Date.now(), active: p.active, waiting: p.waiting });
          } catch { /* busy */ }
          await sleep(500);
        }
      })();
      await Promise.all([...Array.from({ length: parallel }, worker), sampler]);
      run.after = await this.app.json('/api/db/contention');
      run.delta = Object.fromEntries(Object.keys(run.after).map((k) => [k, (run.after[k] ?? 0) - (run.before[k] ?? 0)]));
      run.status = 'completed';
      this.emit({ kind: 'perf', text: `Contention test done: ${Object.entries(run.delta).map(([k, v]) => `${v} ${k.replace('_', ' ')}`).join(', ')}; pool wait peak ${run.poolWaitMax}` });
    } finally {
      this.paymentApp.setPolicy(previous);
    }
  }
}
