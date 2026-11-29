// Metrics: the service's own Prometheus metrics over time, sampled by the workbench every 5 seconds (no Prometheus
// server needed). Counters are shown as rates; gauges as they are. One measure per chart, never two axes.
import { $, api, esc, n } from './ui.mjs';
import { lineChart } from './chart.mjs';

let timer = null;
const S = ['var(--s1)', 'var(--s2)', 'var(--s3)', 'var(--s4)', 'var(--s5)'];

const rate = (samples, key) => samples.map((s, i) => {
  if (i === 0) return null;
  const a = samples[i - 1][key];
  const b = s[key];
  if (a == null || b == null || b < a) return null; // restart resets counters
  return (b - a) / ((s.t - samples[i - 1].t) / 1000);
});
const sumOf = (obj, keys) => keys.reduce((t, k) => t + (obj?.[k] ?? 0), 0);

export async function renderMetrics(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Metrics</h2>
      <div class="actions" style="margin-left:auto"><select id="m-window"><option value="15">Last 15 minutes</option><option value="5">Last 5 minutes</option><option value="60">Last hour</option><option value="120">Last 2 hours</option></select></div></div>
    <p class="lede">The service’s own metrics from /actuator/prometheus, sampled every 5 seconds by the workbench while it runs. Run a scenario or a performance test and watch them move.</p>
    <div class="stats" id="m-now"></div>
    <div class="grid-2">
      <div class="panel"><header><h3>RTPs by state</h3></header><div id="m-states"></div></div>
      <div class="panel"><header><h3>Messages per second</h3></header><div id="m-rates"></div></div>
      <div class="panel"><header><h3>Database connections</h3></header><div id="m-pool"></div></div>
      <div class="panel"><header><h3>Lock contention (cumulative)</h3></header><div id="m-contention"></div></div>
      <div class="panel"><header><h3>Heap in use</h3></header><div id="m-heap"></div></div>
      <div class="panel"><header><h3>CPU</h3><span class="muted small">share of the machine used by the service</span></header><div id="m-cpu"></div></div>
      <div class="panel"><header><h3>Work waiting</h3></header><div id="m-waiting"></div></div>
      <div class="panel"><header><h3>Open exception cases</h3></header><div id="m-cases"></div></div>
    </div>`;

  const draw = async () => {
    const minutes = Number($('#m-window', root).value);
    const m = await api(`/api/metrics?minutes=${minutes}`);
    const s = m.samples;
    if (!s.length) {
      $('#m-now', root).innerHTML = `<p class="empty">${m.error ? esc(m.error) : 'No samples yet: the workbench collects one every 5 seconds.'}</p>`;
      return;
    }
    const t0 = s[0].t;
    const xs = s.map((x) => (x.t - t0) / 1000);
    const fx = (sec) => new Date(t0 + sec * 1000).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
    const last = s.at(-1);
    const r002 = rate(s, 'pain002');
    $('#m-now', root).innerHTML = [
      [n(Object.values(last.byStatus).reduce((a, b) => a + b, 0)), 'RTPs stored'],
      [(r002.at(-1) ?? 0).toFixed(1), 'pain.002 per second now'],
      [`${n(Math.round(last.heapMb))} MB`, `heap in use${last.heapMaxMb > 0 ? ` of ${n(Math.round(last.heapMaxMb))} MB` : ''}`],
      [`${n(last.poolActive)} of ${n(last.poolMax)}`, 'database connections in use'],
      [n(sumOf(last.openCases, Object.keys(last.openCases ?? {}))), 'open exception cases'],
    ].map(([v, l]) => `<div class="stat"><strong>${v}</strong><span>${l}</span></div>`).join('');

    const opts = (y) => ({ xs, height: 220, format: { x: fx, y }, minY: y === int ? 4 : undefined });
    const int = (v) => Math.round(v).toLocaleString('en-GB');
    lineChart($('#m-states', root), { ...opts(int), yLabel: 'RTPs', series: [
      { label: 'In progress', short: 'In progress', color: S[0], values: s.map((x) => sumOf(x.byStatus, ['RECEIVED', 'RTP_ACCEPTED', 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH'])) },
      { label: 'Settled', short: 'Settled', color: S[1], values: s.map((x) => x.byStatus.SETTLED ?? 0) },
      { label: 'Rejected', short: 'Rejected', color: S[2], values: s.map((x) => sumOf(x.byStatus, ['VALIDATION_FAILED', 'RTP_REJECTED', 'PAYMENT_REJECTED'])) },
      { label: 'Timed out', short: 'Timed out', color: S[3], values: s.map((x) => x.byStatus.TIMED_OUT ?? 0) },
    ] });
    const per = (v) => v.toFixed(v < 10 ? 1 : 0);
    lineChart($('#m-rates', root), { ...opts(per), yLabel: 'per second', series: [
      { label: 'pain.001 sent', short: 'pain.001', color: S[0], values: rate(s, 'pain001Sent') },
      { label: 'pain.002 received', short: 'pain.002', color: S[1], values: r002 },
      { label: 'pain.014 sent', short: 'pain.014', color: S[2], values: rate(s, 'pain014Sent') },
    ] });
    lineChart($('#m-pool', root), { ...opts(int), yLabel: 'connections', series: [
      { label: 'In use', short: 'In use', color: S[0], values: s.map((x) => x.poolActive) },
      { label: 'Idle', short: 'Idle', color: S[1], values: s.map((x) => x.poolIdle) },
      { label: 'Threads waiting', short: 'Waiting', color: S[2], values: s.map((x) => x.poolPending) },
    ] });
    lineChart($('#m-contention', root), { ...opts(int), yLabel: 'events', series: [
      { label: 'Deadlocks', short: 'Deadlocks', color: S[0], values: s.map((x) => x.contention?.deadlock ?? 0) },
      { label: 'Lock timeouts', short: 'Lock timeouts', color: S[1], values: s.map((x) => x.contention?.lock_timeout ?? 0) },
      { label: 'Optimistic conflicts', short: 'Optimistic', color: S[2], values: s.map((x) => x.contention?.optimistic ?? 0) },
      { label: 'Reporter conflicts', short: 'Reporter', color: S[3], values: s.map((x) => (x.contention?.report_conflict ?? 0) + (x.contention?.transient ?? 0)) },
    ] });
    lineChart($('#m-heap', root), { ...opts((v) => `${Math.round(v)} MB`), height: 180, yLabel: 'MB', series: [
      { label: 'Heap', short: 'Heap', color: S[0], values: s.map((x) => x.heapMb) }] });
    lineChart($('#m-cpu', root), { ...opts((v) => `${Math.round(v * 100)} %`), height: 180, yLabel: 'CPU', series: [
      { label: 'CPU', short: 'CPU', color: S[0], values: s.map((x) => x.cpu) }] });
    lineChart($('#m-waiting', root), { ...opts(int), height: 180, yLabel: 'items', series: [
      { label: 'Outbox messages waiting', short: 'Outbox', color: S[0], values: s.map((x) => x.outboxPending) },
      { label: 'Changes waiting to be reported', short: 'To report', color: S[1], values: s.map((x) => x.reportsDue) },
    ] });
    const caseTypes = ['TIMED_OUT', 'TERMINAL_ERROR', 'UNMATCHED_PAIN002', 'CONFLICTING_OUTCOME', 'DUPLICATE_FILE'];
    lineChart($('#m-cases', root), { ...opts(int), height: 180, yLabel: 'cases', series: caseTypes.map((k, i) => ({
      label: k.toLowerCase().replace(/_/g, ' '), short: k.toLowerCase().replace(/_/g, ' '), color: S[i], values: s.map((x) => x.openCases?.[k] ?? 0) })) });
  };

  $('#m-window', root).onchange = draw;
  clearInterval(timer);
  timer = setInterval(() => { if (!root.hidden) draw(); }, 5000);
  await draw();
  return draw;
}
