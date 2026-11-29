// Reconciliation: does every RTP of a file end in exactly one bucket, and do the counts and amounts add back up to
// what the file declared? Shows each accepted file's last saved result, lets you reconcile one (or all open ones)
// by hand, and draws the equation for the file you pick: live now, next to what was last saved.
import { $, api, esc, n, pill, time, toast } from './ui.mjs';

/** Equation order, with fixed colours (categorical, never cycled); pending is neutral on purpose. */
const BUCKETS = [
  ['VALIDATION_FAILED', 'Validation failed', 'var(--s5)', 'validationFailed'],
  ['RTP_REJECTED', 'RTP rejected', 'var(--s4)', 'rtpRejected'],
  ['SETTLED', 'Settled', 'var(--s1)', 'settled'],
  ['PAYMENT_REJECTED', 'Payment rejected', 'var(--s2)', 'paymentRejected'],
  ['PENDING', 'Still pending', 'var(--ink-3)', 'pending'],
];
const money = (v) => (v == null ? '–' : Number(v).toLocaleString('en-GB', { minimumFractionDigits: 2, maximumFractionDigits: 2 }));
const CHECK = { BALANCED: ['pass', 'balanced'], UNBALANCED: ['fail', 'unbalanced'], NOT_CHECKED: ['neutral', 'not checked'], NOT_APPLICABLE: ['neutral', 'not applicable'] };
const checkPill = (c) => pill(...(CHECK[c] ?? ['neutral', String(c ?? 'not yet').toLowerCase()]));

let selected = null;
let timer = null;

function stateOf(r) {
  if (!r.computedAt) return ['pending', 'not reconciled yet'];
  if (r.countCheck === 'UNBALANCED' || r.amountCheck === 'UNBALANCED') return ['fail', 'unbalanced'];
  return r.complete ? ['pass', 'complete'] : ['pending', 'open'];
}

export async function renderReconciliation(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Reconciliation</h2></div>
    <p class="lede">Every RTP of a file must end in exactly one bucket, and the buckets must add back up to what the file declared:
      <strong>received = validation failed + RTP rejected + settled + Payment rejected + still pending</strong>, for counts and for amounts.
      A file is <em>complete</em> when nothing is pending and nothing is unbalanced; the scheduled job then stops looking at it. An unbalanced file opens a RECONCILIATION_BREAK case, which closes itself when the file balances again.</p>
    <div class="stats" id="rc-stats"></div>
    <div class="row" style="margin:14px 0 10px">
      <label class="field" style="flex:0 1 220px"><span>Show</span><select id="rc-state">
        <option value="">All accepted files</option><option value="open">Open (not complete)</option>
        <option value="complete">Complete</option><option value="unbalanced">Unbalanced</option></select></label>
      <div class="actions" style="align-self:flex-end">
        <button class="btn" type="button" id="rc-refresh">Refresh</button>
        <button class="btn primary" type="button" id="rc-all">Reconcile all open files now</button></div>
    </div>
    <div class="rc-grid">
      <div class="panel"><header><h3>Files</h3><span class="muted small">last saved result, newest first; pick one</span></header><div id="rc-list" class="wrap-table"></div></div>
      <div class="panel" id="rc-detail"><p class="empty">Pick a file to see its equation.</p></div>
    </div>`;

  const list = async () => {
    const rows = await api(`/app/api/reconciliations?state=${$('#rc-state', root).value}&limit=100`);
    const all = $('#rc-state', root).value ? null : rows;
    if (all) {
      const count = (k) => all.filter((r) => stateOf(r)[1] === k).length;
      $('#rc-stats', root).innerHTML = [[count('complete'), 'complete'], [count('open') + count('not reconciled yet'), 'open'],
        [count('unbalanced'), 'unbalanced'], [all.reduce((t, r) => t + (r.openBreaks ?? 0), 0), 'open break cases']]
        .map(([v, l]) => `<div class="stat"><strong>${n(v)}</strong><span>${l} (of the last ${n(all.length)} files)</span></div>`).join('');
    }
    $('#rc-list', root).innerHTML = rows.length ? `<table><thead><tr><th>#</th><th>File</th><th class="r">RTPs</th><th>State</th><th>Last checked</th></tr></thead><tbody>
      ${rows.map((r) => {
        const [k, label] = stateOf(r);
        return `<tr class="pick${r.fileId === selected ? ' sel' : ''}" data-row="${r.fileId}"><td>${r.fileId}</td><td><a href="#" data-show="${r.fileId}" title="${esc(r.fileName)}">${esc(r.fileName.replace(/.xml$/, ''))}</a></td>
          <td class="r">${n(r.declaredCount)}</td>
          <td>${pill(k, label)}${r.openBreaks ? `<br>${pill('fail', 'break case open')}` : ''}</td>
          <td class="small">${r.computedAt ? time(r.computedAt) : '–'}</td></tr>`;
      }).join('')}</tbody></table>` : '<p class="empty">No accepted files match.</p>';
    for (const a of root.querySelectorAll('[data-show]')) a.onclick = (e) => { e.preventDefault(); show(Number(a.dataset.show)); };
    for (const tr of root.querySelectorAll('[data-row]')) tr.onclick = (e) => { if (!e.target.closest('a')) show(Number(tr.dataset.row)); };
    return rows;
  };

  const reconcileOne = async (id, btn) => {
    if (btn) btn.disabled = true;
    try {
      const before = (await api(`/app/api/reconciliations?limit=100`)).find((r) => r.fileId === id);
      const r = await api(`/app/files/${id}/reconciliation`, { method: 'POST' });
      const was = before ? stateOf(before)[1] : 'not reconciled yet';
      const now = r.complete ? 'complete' : (r.countCheck === 'UNBALANCED' || r.amountCheck === 'UNBALANCED') ? 'unbalanced' : 'open';
      toast(`File ${id} reconciled: ${now}${was !== now ? ` (was ${was})` : ''}`);
      selected = id;
      await list();
      await show(id);
    } catch (e) { toast(e.message); }
    if (btn) btn.disabled = false;
  };

  const show = async (id) => {
    selected = id;
    for (const tr of root.querySelectorAll('#rc-list tr')) tr.classList.toggle('sel', tr.querySelector(`[data-show="${id}"]`) != null);
    const [live, saved] = await Promise.all([api(`/app/files/${id}/reconciliation`),
      api(`/app/api/reconciliations?limit=100`).then((rows) => rows.find((r) => r.fileId === id))]);
    $('#rc-detail', root).innerHTML = detail(live, saved);
    $('#rc-detail [data-rec-here]', root).onclick = (e) => reconcileOne(id, e.target);
  };

  $('#rc-state', root).onchange = list;
  $('#rc-refresh', root).onclick = async () => { await list(); if (selected) show(selected); };
  $('#rc-all', root).onclick = async (e) => {
    e.target.disabled = true;
    try {
      const r = await api('/app/api/ops/reconcile', { method: 'POST', timeoutMs: 120000 });
      toast(`Reconciled ${n(r.result)} open file(s)`);
      await list();
      if (selected) show(selected);
    } catch (err) { toast(err.message); }
    e.target.disabled = false;
  };

  const rows = await list();
  if (!selected && rows.length) await show(rows[0].fileId);
  else if (selected) await show(selected);
  clearInterval(timer);
  timer = setInterval(() => { if (!root.hidden) list().catch(() => {}); }, 10000);
  return async () => { await list(); if (selected) show(selected); };
}

/** The equation for one file: live now, the bars for counts and amounts, and what was last saved. */
function detail(r, saved) {
  if (r.countCheck === 'NOT_APPLICABLE') {
    return `<header><h3>File ${r.fileId}</h3>${pill(r.fileStatus)}</header><p class="empty">A rejected file does not enter the equation.</p>`;
  }
  const b = (k) => r.buckets?.[k] ?? { count: 0, amount: 0 };
  const parts = BUCKETS.map(([k, label, color]) => ({ k, label, color, count: b(k).count, amount: Number(b(k).amount ?? 0) }));
  const accounted = parts.reduce((t, p) => t + p.count, 0);
  const accountedAmount = parts.reduce((t, p) => t + p.amount, 0);
  const gapCount = r.received - accounted;
  const gapAmount = r.declaredAmount == null ? 0 : Number(r.declaredAmount) - accountedAmount;
  const changed = saved?.computedAt && BUCKETS.some(([k, , , col]) => Number(saved[col + 'Count'] ?? 0) !== b(k).count);

  const bar = (field, total, gap, fmt) => {
    const scale = Math.max(total, parts.reduce((t, p) => t + p[field], 0) + Math.max(0, gap)) || 1;
    const segs = parts.filter((p) => p[field] > 0).map((p) =>
      `<span class="seg${p.k === 'PENDING' ? ' pending' : ''}" style="width:${(p[field] / scale) * 100}%;background:${p.color}" title="${esc(p.label)}: ${fmt(p[field])}"></span>`);
    if (gap > 0) segs.push(`<span class="seg missing" style="width:${(gap / scale) * 100}%" title="Declared but not found: ${fmt(gap)}"></span>`);
    return `<div class="eqbar">${segs.join('')}</div>`;
  };

  return `
    <header><h3>File ${r.fileId}</h3>
      ${r.complete ? pill('pass', 'complete') : (r.countCheck === 'UNBALANCED' || r.amountCheck === 'UNBALANCED') ? pill('fail', 'unbalanced') : pill('pending', 'open')}
      <div class="actions"><button class="btn small primary" type="button" data-rec-here>Reconcile now</button></div></header>
    <p class="small muted">Live, computed just now from the RTPs’ statuses. “Reconcile now” also saves it and opens or closes the break case.</p>

    <h4>Count ${checkPill(r.countCheck)}</h4>
    ${bar('count', r.received, gapCount, (v) => n(v))}
    <h4 style="margin-top:12px">Amount ${checkPill(r.amountCheck)}</h4>
    ${r.declaredAmount == null ? '<p class="small muted">No control sum in the file (or an RTP without a readable amount): the amount is not checked.</p>' : bar('amount', Number(r.declaredAmount), gapAmount, money)}

    <table class="eqtable" style="margin-top:14px"><thead><tr><th>Bucket</th><th class="r">Count</th><th class="r">Amount</th></tr></thead><tbody>
      ${parts.map((p) => `<tr><td><i style="background:${p.color}"></i>${esc(p.label)}</td><td class="r">${n(p.count)}</td><td class="r">${money(p.amount)}</td></tr>`).join('')}
      <tr class="sum"><td>= Accounted for</td><td class="r">${n(accounted)}</td><td class="r">${money(accountedAmount)}</td></tr>
      <tr><td>Declared in the file</td><td class="r">${n(r.received)}</td><td class="r">${money(r.declaredAmount)}</td></tr>
      <tr class="${gapCount || (r.amountDifference != null && Number(r.amountDifference) !== 0) ? 'bad' : ''}"><td>Difference</td>
        <td class="r">${n(r.countDifference)}</td><td class="r">${r.amountDifference == null ? 'not checked' : money(r.amountDifference)}</td></tr>
    </tbody></table>
    ${gapCount > 0 || gapAmount > 0 ? '<p class="small" style="margin-top:6px"><span class="legend"><span><i class="missing"></i>hatched: declared in the file but not found</span></span></p>' : ''}

    <p style="margin-top:12px"><strong>Settled amount:</strong> ${money(r.settledAmount)}</p>

    <details style="margin-top:10px" ${changed ? 'open' : ''}><summary class="small">Live now vs last saved ${saved?.computedAt ? `(${time(saved.computedAt)})` : '(never saved)'}${changed ? ' – changed since' : ''}</summary>
      <table><thead><tr><th>Bucket</th><th class="r">Count now</th><th class="r">Saved</th><th class="r">Amount now</th><th class="r">Saved</th></tr></thead><tbody>
      ${BUCKETS.map(([k, label, , col]) => `<tr><td>${esc(label)}</td><td class="r">${n(b(k).count)}</td><td class="r">${saved?.computedAt ? n(saved[col + 'Count']) : '–'}</td>
        <td class="r">${money(b(k).amount)}</td><td class="r">${saved?.computedAt ? money(saved[col + 'Amount']) : '–'}</td></tr>`).join('')}
      </tbody></table></details>
    ${saved?.openBreaks ? `<p class="small" style="margin-top:10px">${pill('fail', 'break case open')} See Inspect → exception cases. It closes by itself once the file balances.</p>` : ''}`;
}
