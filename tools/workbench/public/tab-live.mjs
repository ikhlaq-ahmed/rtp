// Live: follow one file through the flow as it happens, stage by stage, once a second.
import { $, api, esc, n, pill, toast } from './ui.mjs';

let timer = null;
let fileId = null;
let follow = true;
let marks = {}; // stage -> seconds after the file arrived when it completed
let startedAt = null;

const FINAL_REPORTED = ['VALIDATION_FAILED', 'RTP_REJECTED', 'SETTLED', 'PAYMENT_REJECTED'];
const sum = (o, ...k) => k.reduce((t, x) => t + (o?.[x] ?? 0), 0);

export async function renderLive(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Live</h2></div>
    <p class="lede">One file, followed through every stage while it happens. Drop a file and watch it load in chunks, get decided, become Payments, get answered by the Payment App, and come back to the creditor as Status Reports.</p>
    <div class="row" style="margin-bottom:18px">
      <label class="field" style="flex:1 1 320px"><span>File</span><select id="live-file"></select></label>
      <label class="check" style="flex:0 1 230px"><input type="checkbox" id="live-follow" ${follow ? 'checked' : ''}> Always follow the newest file</label>
      <label class="field" style="flex:0 1 130px"><span>RTPs</span><input type="number" id="live-rtps" min="10" max="50000" value="2000"></label>
      <button class="btn primary" type="button" id="live-drop">Drop a file and watch it</button>
    </div>
    <div id="live-view"><p class="empty">No file yet. Drop one to watch it.</p></div>`;

  $('#live-follow', root).onchange = (e) => { follow = e.target.checked; tick(); };
  $('#live-file', root).onchange = (e) => { follow = false; $('#live-follow', root).checked = false; choose(Number(e.target.value)); };
  $('#live-drop', root).onclick = async () => {
    try {
      const [f] = await api('/api/generate', { method: 'POST', body: { options: { rtpsPerDocument: Number($('#live-rtps', root).value), mix: { closedDebtor: 3, overLimit: 2 } }, drop: true } });
      follow = true;
      $('#live-follow', root).checked = true;
      toast(`Dropped ${f.name}: following it`);
    } catch (e) { toast(e.message); }
  };

  function choose(id) {
    if (id !== fileId) {
      fileId = id;
      marks = {};
      startedAt = null;
    }
    tick();
  }

  async function tick() {
    clearTimeout(timer);
    try {
      const files = await api('/app/api/files?limit=25');
      const sel = $('#live-file', root);
      if (follow && files.length && files[0].id !== fileId) {
        fileId = files[0].id;
        marks = {};
        startedAt = null;
      }
      if (!fileId && files.length) fileId = files[0].id;
      sel.innerHTML = files.map((f) => `<option value="${f.id}" ${f.id === fileId ? 'selected' : ''}>${f.id}: ${esc(f.fileName)} (${n(f.rtps)} RTPs, ${esc(f.status.toLowerCase())})</option>`).join('');
      if (fileId) draw(await api(`/app/api/files/${fileId}/progress`));
    } catch (e) {
      $('#live-view', root).innerHTML = `<p class="empty">${esc(e.message)}</p>`;
    }
    if (!root.hidden) timer = setTimeout(tick, 1000);
  }

  function draw(p) {
    const s = p.rtpsByStatus;
    const total = p.declared || 0;
    const loaded = Object.values(s).reduce((a, b) => a + b, 0);
    const rejectedEarly = sum(s, 'VALIDATION_FAILED', 'RTP_REJECTED');
    const decided = loaded - sum(s, 'RECEIVED');
    const accepted = decided - rejectedEarly;
    const inPayment = sum(s, 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH', 'SETTLED', 'PAYMENT_REJECTED', 'TIMED_OUT');
    const answered = sum(s, 'PAYMENT_ACCEPTED_TECH', 'SETTLED', 'PAYMENT_REJECTED');
    const outcome = sum(s, 'SETTLED', 'PAYMENT_REJECTED');
    const reportedFinal = sum(p.reported, ...FINAL_REPORTED);
    const reportedAny = Object.values(p.reported ?? {}).reduce((a, b) => a + b, 0);
    const rejectedFile = p.status.startsWith('REJECTED');
    if (!startedAt) startedAt = Date.now() - 0;
    const now = (Date.now() - startedAt) / 1000;
    const stage = (key, done, of) => {
      if (of > 0 && done >= of && marks[key] === undefined) marks[key] = now;
      return marks[key];
    };

    const rows = rejectedFile ? [] : [
      { key: 'load', name: 'Loaded', who: 'Spring Batch, chunks of 500', done: loaded, of: total,
        detail: p.loading ? `${n(p.loading.commitCount)} chunks committed, ${n(p.loading.writeCount)} written, run ${esc(p.loading.status.toLowerCase())}` : 'waiting for the poller' },
      { key: 'decide', name: 'Decided', who: 'Decision rules', done: decided, of: total,
        detail: `${n(accepted)} accepted, ${n(sum(s, 'RTP_REJECTED'))} rejected, ${n(sum(s, 'VALIDATION_FAILED'))} failed validation` },
      { key: 'pay', name: 'Sent as Payments', who: 'pain.001 over MQ', done: inPayment, of: accepted,
        detail: `${n(p.pain001?.sent)} of ${n(p.pain001?.files)} pain.001 published` },
      { key: 'answer', name: 'Answered by the Payment App', who: 'pain.002 back over MQ', done: answered + sum(s, 'TIMED_OUT'), of: accepted,
        detail: `${n(p.pain002)} pain.002 received, ${n(sum(s, 'PAYMENT_ACCEPTED_TECH'))} technically accepted so far${s.TIMED_OUT ? `, ${n(s.TIMED_OUT)} timed out` : ''}` },
      { key: 'outcome', name: 'Final outcome', who: 'settled or rejected', done: outcome, of: accepted,
        detail: `${n(sum(s, 'SETTLED'))} settled, ${n(sum(s, 'PAYMENT_REJECTED'))} rejected by the Payment App` },
      { key: 'report', name: 'Reported to the creditor', who: 'pain.014 over FileAct', done: reportedFinal, of: total,
        detail: `${n(p.statusReports)} Status Reports; ${n(reportedAny)} RTPs reported at least once, ${n(reportedFinal)} with their final status` },
      { key: 'reconcile', name: 'Reconciled', who: 'counts and amounts', done: p.reconciled?.complete ? 1 : 0, of: 1,
        detail: p.reconciled ? `counts ${esc(p.reconciled.countCheck.toLowerCase())}, amounts ${esc(p.reconciled.amountCheck.toLowerCase().replace('_', ' '))}` : 'not yet' },
    ];
    $('#live-view', root).innerHTML = `
      <div class="panel"><header><h3>File ${p.id}: ${esc(p.fileName)}</h3>${pill(p.status)}${p.paused ? ' ' + pill('wait', 'paused') : ''}
        <span class="muted small">${n(total)} RTPs declared, watching for ${Math.round(now)} s</span>
        ${p.status === 'RECEIVED' ? `<div class="actions"><button class="btn small" type="button" data-ingest="${p.paused ? 'resume' : 'pause'}" data-file="${p.id}">${p.paused ? 'Resume loading' : 'Pause loading'}</button></div>` : ''}</header>
      ${p.paused ? '<p class="small" style="margin:0 0 8px">Loading is paused: Spring Batch stopped at a chunk boundary and the poller leaves the file alone. Resume restarts the same job from its last committed chunk.</p>' : ''}
      ${rejectedFile ? `<p class="empty">This file was rejected as a whole (${esc(p.status)}); nothing flows further. See Inspect for the reason.</p>` : `
      <ol class="live">${rows.map((r) => {
        const pct = r.of > 0 ? Math.min(100, (r.done / r.of) * 100) : 0;
        const at = stage(r.key, r.done, r.of);
        return `<li class="${pct >= 100 ? 'done' : r.done > 0 ? 'moving' : ''}">
          <div class="live-head"><strong>${esc(r.name)}</strong><span class="faint small">${esc(r.who)}</span>
            <span class="live-num">${r.key === 'reconcile' ? (r.done ? 'complete' : 'open') : `${n(r.done)} of ${n(r.of)}`}</span>
            <span class="faint small live-at">${at !== undefined ? `done after ${at.toFixed(0)} s` : ''}</span></div>
          <div class="bar ${pct >= 100 ? 'good' : ''}"><span style="width:${pct}%"></span></div>
          <p class="small muted">${r.detail}</p></li>`;
      }).join('')}</ol>`}
      <p class="small faint">“Done after” counts from when this view started following the file. Open it in Inspect for every RTP’s own story.</p></div>`;
  }

  // Pause / Resume (delegated: the view redraws every second)
  $('#live-view', root).addEventListener('click', async (e) => {
    const b = e.target.closest('[data-ingest]');
    if (!b) return;
    b.disabled = true;
    try {
      const st = await api(`/app/api/ops/ingest/${b.dataset.file}/${b.dataset.ingest}`, { method: 'POST' });
      toast(b.dataset.ingest === 'pause' ? `Pausing file ${st.fileId}: the job stops at its next chunk of 500` : `File ${st.fileId} resumed: the poller restarts it within seconds`);
    } catch (err) { toast(err.message); }
    tick();
  });

  await tick();
  return tick;
}
