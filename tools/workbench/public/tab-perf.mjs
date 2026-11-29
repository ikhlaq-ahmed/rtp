// Performance: one end-to-end run at a time, file drop to the creditor's last final Status Report.
import { $, api, esc, n, pill, toast, dateTime } from './ui.mjs';
import { lineChart } from './chart.mjs';

const STAGES = [
  ['received', 'Loaded', 'var(--s1)', 'Loaded'],
  ['decided', 'Decided', 'var(--s2)', 'Decided'],
  ['sentToPaymentApp', 'In a Payment', 'var(--s3)', 'In a Payment'],
  ['settled', 'Settled', 'var(--s4)', 'Settled'],
  ['reported', 'Final report at creditor', 'var(--s5)', 'Reported'],
];
const secs = (v) => (v == null ? '–' : `${Number(v).toFixed(0)} s`);
let timer = null;

export async function renderPerf(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Performance</h2></div>
    <p class="lede">A run drops generated RTPs, lets the simulated Payment App settle all of them, and samples the service every second until the creditor holds a final Status Report for each one. It measures the whole chain, not one component.</p>
    <form class="panel" id="perf-form" autocomplete="off">
      <header><h3>New run</h3><span class="muted small">The Payment App’s settings are replaced for the run and restored afterwards.</span></header>
      <div class="row">
        <label class="field"><span>RTPs</span><input type="number" name="rtps" min="10" max="100000" value="1000"></label>
        <label class="field"><span>Files</span><input type="number" name="files" min="1" max="20" value="1"></label>
        <label class="field"><span>Documents per file</span><input type="number" name="documentsPerFile" min="1" max="20" value="1"></label>
        <label class="field"><span>Payment App answer delay (ms)</span><input type="number" name="delayMs" min="0" value="0"></label>
        <label class="check" style="flex:0 1 220px"><input type="checkbox" name="actcFirst"> ACTC before ACSC</label>
        <button class="btn primary" type="submit">Start run</button>
      </div>
      <p class="small faint">10,000 RTPs is the brief’s file size. The local service runs on H2 and an embedded broker, so absolute numbers are a lower bound for comparing changes, not a production capacity figure.</p>
    </form>
    <div id="perf-current"></div>
    <div class="panel quiet"><header><h3>Earlier runs</h3></header><div id="perf-runs" class="wrap-table"></div></div>`;

  $('#perf-form', root).onsubmit = async (ev) => {
    ev.preventDefault();
    const f = ev.target.elements;
    try {
      await api('/api/perf', { method: 'POST', body: { rtps: Number(f.rtps.value), files: Number(f.files.value), documentsPerFile: Number(f.documentsPerFile.value), delayMs: Number(f.delayMs.value), actcFirst: f.actcFirst.checked } });
      toast('Run started');
      poll();
    } catch (e) { toast(e.message); }
  };
  await poll();
}

async function poll() {
  clearTimeout(timer);
  const { current, runs } = await api('/api/perf');
  if (current) show(current);
  $('#perf-runs').innerHTML = runs.length ? `<table><thead><tr><th>Run</th><th class="r">RTPs</th><th>Status</th><th class="r">Loaded</th><th class="r">Decided</th><th class="r">Settled</th><th class="r">Reported</th><th class="r">RTPs/s</th><th class="r">Heap peak</th><th></th></tr></thead><tbody>
    ${runs.map((r) => `<tr><td class="small">${dateTime(r.startedAt)}</td><td class="r">${n(r.total)}</td><td>${pill(r.status === 'completed' ? 'pass' : 'fail', r.status)}</td>
      <td class="r">${secs(r.milestones?.ingested)}</td><td class="r">${secs(r.milestones?.decided)}</td><td class="r">${secs(r.milestones?.settled)}</td>
      <td class="r">${secs(r.milestones?.reported)}</td><td class="r">${n(r.throughput)}</td><td class="r">${r.heapPeakMb ? n(r.heapPeakMb) + ' MB' : '–'}</td>
      <td><button class="btn small" type="button" data-run="${esc(r.id)}">Show</button></td></tr>`).join('')}</tbody></table>` : '<p class="empty">No runs yet.</p>';
  for (const b of document.querySelectorAll('#perf-runs [data-run]')) b.onclick = async () => show(await api(`/api/perf/${b.dataset.run}`));
  if (current && !current.finishedAt) timer = setTimeout(poll, 2000);
}

function show(run) {
  const box = $('#perf-current');
  const ms = run.milestones ?? {};
  const last = run.samples.at(-1);
  box.innerHTML = `<div class="panel"><header><h3>${run.finishedAt ? 'Run' : 'Running'}: ${n(run.total ?? run.params.rtps)} RTPs</h3>${pill(run.status === 'completed' ? 'pass' : run.status === 'running' ? 'pending' : 'fail', run.status)}
      <span class="muted small">${run.bytes ? (run.bytes / 1048576).toFixed(1) + ' MB of pain.013, ' : ''}started ${dateTime(run.startedAt)}</span></header>
    <div class="stats">
      <div class="stat"><strong>${secs(ms.ingested)}</strong><span>all loaded</span></div>
      <div class="stat"><strong>${secs(ms.decided)}</strong><span>all decided</span></div>
      <div class="stat"><strong>${secs(ms.sentToPaymentApp)}</strong><span>all in a Payment</span></div>
      <div class="stat"><strong>${secs(ms.settled)}</strong><span>all settled</span></div>
      <div class="stat"><strong>${secs(ms.reported)}</strong><span>all reported final</span></div>
      <div class="stat"><strong>${run.throughput ? n(run.throughput) : last ? n(Math.round(last.reported / Math.max(1, last.t))) : '–'}</strong><span>RTPs per second end to end</span></div>
    </div>
    <h4>RTPs that have reached each stage</h4>
    <div id="perf-chart"></div>
    <h4 style="margin-top:18px">Service heap in use</h4>
    <div id="perf-heap"></div>
    ${run.error ? `<p class="empty">${esc(run.error)}</p>` : ''}</div>`;
  const xs = run.samples.map((s) => s.t);
  lineChart($('#perf-chart'), { xs, yLabel: 'RTPs', format: { x: (t) => `${Math.round(t)} s`, y: (v) => Math.round(v).toLocaleString('en-GB') },
    series: STAGES.map(([key, label, color, short]) => ({ key, label, short, color, values: run.samples.map((s) => s[key]) })) });
  lineChart($('#perf-heap'), { xs, height: 160, yLabel: 'Heap MB', format: { x: (t) => `${Math.round(t)} s`, y: (v) => `${Math.round(v)} MB` },
    series: [{ key: 'heap', label: 'Heap', color: 'var(--s1)', values: run.samples.map((s) => s.heapMb) }] });
}
