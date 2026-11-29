// Resilience drills: interrupt the local service at the worst moments (a hard kill, like a power cut), restart it,
// and check that it carries on exactly where it stopped. Used by the dashboard's Resilience tab and by
// scripts/crash-drill.mjs. Only for a service running on this machine with the local profile.
import { spawn, execSync } from 'node:child_process';
import fs from 'node:fs/promises';
import path from 'node:path';
import { serviceProfiles } from './settings.mjs';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export const DRILLS = [
  {
    id: 'partial-transfer', title: 'File cut off during transfer', kills: false, defaultRtps: 50,
    what: 'Writes half a file under a .part name, as a FileAct gateway does mid-transfer; renames the truncated half to .xml, as a broken gateway would; then delivers the complete file.',
    proves: 'A file still being written is never read; a truncated file is refused as a whole with nothing loaded; the full resend is accepted, not called a duplicate.',
  },
  {
    id: 'pause-resume', title: 'Loading paused and resumed', kills: false, defaultRtps: 30000,
    what: 'Drops a large file, presses Pause while Spring Batch is loading it, waits through several polls, then presses Resume.',
    proves: 'The job stops at a chunk boundary (a multiple of 500, nothing half written); the poller leaves a paused file alone; Resume restarts the same job instance from its last committed chunk: every RTP exactly once, one registration, runs STOPPED then COMPLETED.',
  },
  {
    id: 'kill-ingest', title: 'Service killed while loading a file', kills: true, defaultRtps: 20000,
    what: 'Drops a large file and kills the service as soon as part of it is loaded, then restarts it.',
    proves: 'The load resumes from the last committed chunk of 500: every RTP exactly once, one registration, no duplicate, no false exception case (ADR-0007).',
  },
  {
    id: 'kill-decisions', title: 'Service killed during Decisions', kills: true, defaultRtps: 10000,
    what: 'Waits until a 10,000-RTP file is loaded, kills the service while Decisions run, restarts it.',
    proves: 'RTPs left undecided are picked up by the Decision sweeper (after 2 minutes locally), and the file still balances.',
  },
  {
    id: 'kill-in-flight', title: 'Service killed with messages in flight', kills: true, defaultRtps: 3000,
    what: 'Kills the service while pain.001 and pain.002 are moving between it and the Payment App, restarts it, waits for answers and the 3-minute SLA.',
    proves: 'Nothing stays stuck before the Payment App (outbox and pain.001 building recover) and every RTP is in a status. The local broker is not persistent, so Payments whose message died with it show as TIMED_OUT, never vanish; with IBM MQ they settle.',
  },
];

/**
 * Runs one drill. `report(entry)` receives { kind: 'step' | 'check' | 'note', text, ok? } as it happens.
 * Returns the number of failed checks. Throws only for setup problems.
 */
export async function runDrill(id, { rtps, appUrl, workbenchUrl, root, report, javaHome, waitMs = 240000 }) {
  let failures = 0;
  const step = (text) => report({ kind: 'step', text });
  const note = (text) => report({ kind: 'note', text });
  const check = (ok, text) => { report({ kind: 'check', ok, text }); if (!ok) failures++; };
  const json = async (url, init) => {
    const r = await fetch(url, { ...init, signal: AbortSignal.timeout(60000) });
    if (!r.ok) throw new Error(`${url}: HTTP ${r.status}`);
    return r.json();
  };
  const post = (url, body) => json(url, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
  const fileByName = async (name) => (await json(`${appUrl}/api/files?limit=200`)).filter((f) => f.fileName === name);
  const fileDetail = async (fid) => json(`${appUrl}/api/files/${fid}`);
  const waitFor = async (what, test, timeoutMs = 300000) => {
    const end = Date.now() + timeoutMs;
    while (Date.now() < end) {
      try {
        const v = await test();
        if (v) return v;
      } catch { /* service restarting */ }
      await sleep(1000);
    }
    throw new Error(`Timed out waiting for ${what}`);
  };
  const drop = async (n) => {
    const [f] = await post(`${workbenchUrl}/api/generate`, { options: { rtpsPerDocument: n }, drop: true });
    step(`Dropped ${f.name} with ${n.toLocaleString('en-GB')} RTPs in the FileAct inbox`);
    return f.name;
  };
  const kill = () => {
    const pid = servicePid(appUrl);
    if (!pid) throw new Error('The service is not running');
    execSync(process.platform === 'win32' ? `taskkill /F /PID ${pid}` : `kill -9 ${pid}`, { stdio: 'ignore' });
    step(`Killed the service (process ${pid}) with no chance to shut down`);
  };
  const restart = async () => {
    step('Restarting the service with the local profile');
    await startService({ root, javaHome });
    await waitFor('the service to come back', async () => (await fetch(`${appUrl}/actuator/health`)).ok, 180000);
    step('The service is back up');
  };
  const verify = async (name, total) => {
    const [f, ...dups] = await fileByName(name);
    const d = await fileDetail(f.id);
    const count = Object.values(d.rtpsByStatus).reduce((a, b) => a + b, 0);
    check(dups.length === 0, `One registration of the file (found ${1 + dups.length})`);
    check(d.status === 'ACCEPTED', `File accepted (status ${d.status})`);
    check(count === total, `Every RTP exactly once: ${count.toLocaleString('en-GB')} of ${total.toLocaleString('en-GB')}`);
    check(d.reconciliation?.countCheck === 'BALANCED', `Counts reconcile with the declared NbOfTxs (${d.reconciliation?.countCheck})`);
    check(!d.exceptions.some((x) => x.caseType === 'DUPLICATE_FILE'), 'No false DUPLICATE_FILE case');
    if ((d.ingestRuns?.length ?? 0) > 1) note(`Batch history: ${d.ingestRuns.map((r) => r.status).join(' then ')}`);
    return { fileId: f.id, statuses: d.rtpsByStatus };
  };

  if (DRILLS.find((x) => x.id === id)?.kills && !javaHome) {
    throw new Error('JAVA_HOME is not set for the workbench, so it cannot restart the service. Start the workbench with JAVA_HOME set.');
  }

  switch (id) {
    case 'partial-transfer': {
      const inbox = path.join(root, 'sim-data/fileact/in');
      const [f] = await post(`${workbenchUrl}/api/generate`, { options: { rtpsPerDocument: rtps } });
      const half = f.xml.slice(0, Math.floor(f.xml.length / 2));
      await fs.writeFile(path.join(inbox, f.name + '.part'), half);
      step('Wrote half the file under a .part name, as a gateway mid-transfer would');
      await sleep(6000);
      check((await fileByName(f.name)).length === 0, 'A file still being written is not picked up');
      const truncated = f.name.replace('.xml', '-truncated.xml');
      await fs.rename(path.join(inbox, f.name + '.part'), path.join(inbox, truncated));
      step('Renamed the half file to .xml, as a broken gateway would');
      const rejected = await waitFor('the truncated file to be refused', async () => {
        const [x] = await fileByName(truncated);
        return x?.status?.startsWith('REJECTED') ? x : null;
      }, 60000);
      check(rejected.status === 'REJECTED_SCHEMA' && rejected.rtps === 0, `Truncated file refused as a whole: ${rejected.status}, ${rejected.rtps} RTPs loaded`);
      await fs.writeFile(path.join(inbox, f.name + '.part'), f.xml);
      await fs.rename(path.join(inbox, f.name + '.part'), path.join(inbox, f.name));
      step('Delivered the complete file');
      await waitFor('the complete file', async () => (await fileByName(f.name))[0]?.status === 'ACCEPTED', 120000);
      await verify(f.name, rtps);
      break;
    }
    case 'pause-resume': {
      const name = await drop(rtps);
      const f = await waitFor('the load to be under way', async () => {
        const [x] = await fileByName(name);
        return x && x.status === 'RECEIVED' && x.rtps >= Math.min(2000, rtps / 4) ? x : null;
      }, 120000);
      await post(`${appUrl}/api/ops/ingest/${f.id}/pause`, {});
      step(`Pressed Pause with about ${f.rtps.toLocaleString('en-GB')} RTPs loaded`);
      const stopped = await waitFor('the job to stop at a chunk boundary', async () => {
        const st = await json(`${appUrl}/api/ops/ingest/${f.id}`);
        return st.jobStatus === 'STOPPED' ? st : null;
      }, 60000);
      const loaded = (await fileByName(name))[0].rtps;
      check(stopped.paused, 'The file is marked paused');
      check(loaded === stopped.writeCount, `What the job wrote is what is stored: ${loaded.toLocaleString('en-GB')} RTPs`);
      check(loaded < rtps, `Stopped before the end (${loaded.toLocaleString('en-GB')} of ${rtps.toLocaleString('en-GB')})`);
      check(loaded % 500 === 0, `Stopped at a chunk boundary: ${loaded.toLocaleString('en-GB')} is a whole number of chunks of 500`);
      step('Waiting 10 seconds: five polls of the inbox');
      await sleep(10000);
      const still = await json(`${appUrl}/api/ops/ingest/${f.id}`);
      const after = (await fileByName(name))[0].rtps;
      check(after === loaded && still.paused && still.jobStatus === 'STOPPED', `Nothing moved while paused (${after.toLocaleString('en-GB')} RTPs, job ${still.jobStatus})`);
      await post(`${appUrl}/api/ops/ingest/${f.id}/resume`, {});
      step('Pressed Resume');
      await waitFor('the file to finish loading', async () => (await fileByName(name))[0]?.status === 'ACCEPTED', 300000);
      step('The load finished');
      await verify(name, rtps);
      const runs = (await fileDetail(f.id)).ingestRuns ?? [];
      check(runs.length === 2 && runs.map((r) => r.status).join(',') === 'STOPPED,COMPLETED',
        `One job instance, two runs: ${runs.map((r) => `${r.status} (${(r.writeCount ?? 0).toLocaleString('en-GB')} written)`).join(' then ')}`);
      break;
    }
    case 'kill-ingest': {
      const name = await drop(rtps);
      const at = await waitFor('the load to be under way', async () => {
        const [f] = await fileByName(name);
        return f && f.status === 'RECEIVED' && f.rtps >= Math.min(2000, rtps / 4) ? f.rtps : null;
      }, 120000);
      kill();
      note(`Killed with ${at.toLocaleString('en-GB')} of ${rtps.toLocaleString('en-GB')} RTPs loaded`);
      await restart();
      await waitFor('the file to finish loading', async () => (await fileByName(name))[0]?.status === 'ACCEPTED', 300000);
      step('The load finished after the restart');
      await verify(name, rtps);
      break;
    }
    case 'kill-decisions': {
      const name = await drop(rtps);
      await waitFor('the file to be loaded', async () => (await fileByName(name))[0]?.status === 'ACCEPTED', 180000);
      const [f] = await fileByName(name);
      const before = (await fileDetail(f.id)).rtpsByStatus.RECEIVED ?? 0;
      kill();
      note(`${before.toLocaleString('en-GB')} RTPs were still waiting for a Decision`);
      await restart();
      step('Waiting for the Decision sweeper (it decides RTPs waiting longer than 2 minutes)');
      await waitFor('every RTP to be decided', async () => !((await fileDetail(f.id)).rtpsByStatus.RECEIVED > 0), 360000);
      step('Every RTP decided');
      await verify(name, rtps);
      break;
    }
    case 'kill-in-flight': {
      await fetch(`${workbenchUrl}/api/payment-app/policy`, { method: 'PUT', headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ mode: 'auto', paused: false, delayMs: 3000, actcFirst: true, finalDelayMs: 3000, settlePct: 100, rejectPct: 0 }) });
      step('Payment App set to answer after 3 s, ACTC first, then ACSC');
      const name = await drop(rtps);
      await waitFor('pain.001 on the queue', async () => {
        const [f] = await fileByName(name);
        return f && ((await fileDetail(f.id)).rtpsByStatus.IN_PAIN001 ?? 0) > 0;
      }, 180000);
      kill();
      await restart();
      const [f] = await fileByName(name);
      await waitFor('every accepted RTP to be sent as a Payment', async () => {
        const s = (await fileDetail(f.id)).rtpsByStatus;
        return !(s.RECEIVED > 0) && !(s.RTP_ACCEPTED > 0);
      }, 240000);
      step(`Waiting ${Math.round(waitMs / 1000)} s for answers and for the 3-minute SLA`);
      await sleep(waitMs);
      const s = (await fileDetail(f.id)).rtpsByStatus;
      note(`After the restart: ${Object.entries(s).map(([k, v]) => `${v.toLocaleString('en-GB')} ${k}`).join(', ')}`);
      check(!(s.RTP_ACCEPTED > 0), 'Nothing stuck before the Payment App: outbox and pain.001 building recovered');
      const lost = (s.IN_PAIN001 ?? 0) + (s.PAYMENT_ACCEPTED_TECH ?? 0) + (s.TIMED_OUT ?? 0);
      if (lost) note(`${lost.toLocaleString('en-GB')} Payments lost their message with the non-persistent local broker: they show as in flight or TIMED_OUT, with exception cases`);
      await verify(name, rtps);
      break;
    }
    default:
      throw new Error(`Unknown drill ${id}`);
  }
  return failures;
}

export function servicePid(appUrl) {
  const port = new URL(appUrl).port || '8080';
  if (process.platform === 'win32') {
    const line = execSync('netstat -ano', { encoding: 'utf8' }).split('\n')
      .find((l) => new RegExp(`:${port}\\s+\\S+\\s+LISTENING`).test(l));
    return line?.trim().split(/\s+/).at(-1);
  }
  try {
    return execSync(`lsof -ti tcp:${port} -sTCP:LISTEN`, { encoding: 'utf8' }).trim().split('\n')[0] || null;
  } catch {
    return null;
  }
}

/** Starts the service detached with the local profile (plus ibmmq if .env asks for it); it outlives the workbench. */
export async function startService({ root, javaHome, logName = 'app-drill.log' }) {
  await fs.mkdir(path.join(root, 'sim-data/logs'), { recursive: true });
  const log = await fs.open(path.join(root, 'sim-data/logs', logName), 'w');
  const mvnArgs = ['-B', `-P${serviceProfiles(path.join(root, '.env'))}`, 'spring-boot:run', '-Dspring-boot.run.jvmArguments=-Xmx512m'];
  const [cmd, cmdArgs] = process.platform === 'win32'
    ? ['cmd.exe', ['/c', path.join(root, 'mvnw.cmd'), ...mvnArgs]]
    : [path.join(root, 'mvnw'), mvnArgs];
  spawn(cmd, cmdArgs, { cwd: root, detached: true, windowsHide: true, stdio: ['ignore', log.fd, log.fd],
    env: { ...process.env, ...(javaHome ? { JAVA_HOME: javaHome } : {}) } }).unref();
}
