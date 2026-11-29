// Runs resilience drills for the dashboard, one at a time, keeping every step and check as it happens.
import fs from 'node:fs/promises';
import path from 'node:path';
import { DRILLS, runDrill, servicePid } from './drills.mjs';

export class DrillRunner {
  constructor({ root, dir, appUrl, workbenchUrl, javaHome, emit }) {
    Object.assign(this, { root, dir, appUrl, workbenchUrl, javaHome, emit });
    this.current = null;
  }

  async summary() {
    let pid = null;
    try { pid = servicePid(this.appUrl); } catch { /* no netstat/lsof */ }
    return { drills: DRILLS, current: this.current, runs: await this.list(), canRestart: !!this.javaHome, servicePid: pid };
  }

  async list() {
    await fs.mkdir(this.dir, { recursive: true });
    const names = (await fs.readdir(this.dir)).filter((n) => n.startsWith('drill-') && n.endsWith('.json')).sort().reverse();
    const out = [];
    for (const n of names.slice(0, 30)) {
      const r = JSON.parse(await fs.readFile(path.join(this.dir, n), 'utf8'));
      out.push({ ...r, entries: undefined, checks: r.entries.filter((e) => e.kind === 'check').length });
    }
    return out;
  }

  async get(id) {
    if (this.current?.id === id) return this.current;
    if (!/^[A-Za-z0-9-]+$/.test(id)) throw new Error('bad id');
    return JSON.parse(await fs.readFile(path.join(this.dir, `${id}.json`), 'utf8'));
  }

  start({ drill, rtps }) {
    if (this.current && !this.current.finishedAt) throw new Error(`The drill "${this.current.title}" is still running`);
    const d = DRILLS.find((x) => x.id === drill);
    if (!d) throw new Error(`Unknown drill ${drill}`);
    if (d.kills && !this.javaHome) {
      throw new Error('This drill restarts the service, which needs JAVA_HOME. Start the workbench with JAVA_HOME set.');
    }
    const run = {
      id: `drill-${new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19)}`,
      drill: d.id, title: d.title, rtps: Number(rtps) || d.defaultRtps, startedAt: new Date().toISOString(),
      status: 'running', entries: [], failures: 0,
    };
    this.current = run;
    const report = (e) => {
      const entry = { at: new Date().toISOString(), ...e };
      run.entries.push(entry);
      if (e.kind === 'check' && !e.ok) run.failures++;
      this.emit({ kind: e.kind === 'check' && !e.ok ? 'error' : 'drill', text: `${d.title}: ${e.kind === 'check' ? (e.ok ? 'pass, ' : 'FAIL, ') : ''}${e.text}` });
    };
    this.emit({ kind: 'drill', text: `Drill started: ${d.title}` });
    runDrill(d.id, { rtps: run.rtps, root: this.root, appUrl: this.appUrl, workbenchUrl: this.workbenchUrl, javaHome: this.javaHome, report })
      .then(() => { run.status = run.failures ? 'failed' : 'passed'; })
      .catch((e) => {
        run.status = 'failed';
        report({ kind: 'check', ok: false, text: e.message });
      })
      .finally(async () => {
        run.finishedAt = new Date().toISOString();
        this.emit({ kind: run.status === 'passed' ? 'drill' : 'error', text: `Drill ${run.status}: ${d.title}` });
        await fs.mkdir(this.dir, { recursive: true });
        await fs.writeFile(path.join(this.dir, `${run.id}.json`), JSON.stringify(run, null, 1));
      });
    return run;
  }
}
