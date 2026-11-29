// Inspect: what happened at each step. Files -> Documents, reconciliation, messages -> RTPs -> one RTP's
// timeline, with every message it appeared in. Plus exception cases, the creditor's inbox, and pain.002 results.
import { $, api, dateTime, esc, n, pill, showXml, time, toast } from './ui.mjs';

const STATUSES = ['RECEIVED', 'VALIDATION_FAILED', 'RTP_ACCEPTED', 'RTP_REJECTED', 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH', 'SETTLED', 'PAYMENT_REJECTED', 'TIMED_OUT'];
let currentFile = null;
let showAllCases = false;

export async function renderInspect(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Inspect</h2></div>
    <p class="lede">Follow any request through the service: pick a file, then an RTP, to see every status change and the message behind it. Or search by InstrId, EndToEndId, or any MsgId.</p>
    <form class="row" id="ins-search" style="margin-bottom:22px">
      <label class="field" style="flex:1 1 360px"><span>Find</span><input type="text" name="q" placeholder="InstrId, EndToEndId, Document / pain.001 / pain.002 / pain.014 MsgId"></label>
      <button class="btn" type="submit">Find</button>
    </form>
    <div id="ins-found"></div>
    <div class="grid-2">
      <div class="panel"><header><h3>Inbound files</h3><div class="actions"><button class="btn small" type="button" id="ins-refresh">Refresh</button></div></header><div id="ins-files" class="wrap-table"></div></div>
      <div class="panel" id="ins-rtp"><header><h3>One RTP</h3></header><p class="empty">Choose an RTP in a file to see its whole story.</p></div>
    </div>
    <div id="ins-file"></div>
    <div class="grid-2">
      <div class="panel quiet"><header><h3>Exception cases</h3><div class="actions">
        <select id="ins-ex-filter"><option value="OPEN">Open</option><option value="ALL">All</option><option value="CLOSED">Closed</option></select></div></header>
        <div id="ins-ex" class="wrap-table"></div></div>
      <div class="panel quiet"><header><h3>pain.002 received</h3></header><div id="ins-p2" class="wrap-table"></div></div>
    </div>
    <div class="panel quiet"><header><h3>Creditor inbox: pain.014 delivered over FileAct</h3></header><div id="ins-cred" class="wrap-table"></div></div>`;

  $('#ins-refresh', root).onclick = () => refresh();
  $('#ins-ex-filter', root).onchange = () => { showAllCases = false; exceptions(); };
  $('#ins-search', root).onsubmit = async (ev) => {
    ev.preventDefault();
    const q = ev.target.elements.q.value.trim();
    try {
      const hits = await api(`/app/api/search?q=${encodeURIComponent(q)}`);
      const box = $('#ins-found', root);
      box.innerHTML = hits.length ? `<div class="panel quiet"><header><h3>Found</h3></header><ul>${hits.map((h, i) => `<li><button class="btn small" type="button" data-hit="${i}">${esc(h.kind)}: ${esc(h.label ?? h.id)}</button></li>`).join('')}</ul></div>`
        : `<p class="empty">Nothing matches ${esc(q)}. IDs must be complete.</p>`;
      for (const b of box.querySelectorAll('[data-hit]')) {
        b.onclick = () => {
          const h = hits[b.dataset.hit];
          if (h.kind === 'RTP') rtp(h.id);
          else if (h.kind === 'DOCUMENT') file(Number(h.id));
          else if (h.kind === 'PAIN002') pain002(h.id);
          else message(h.kind, h.id);
        };
      }
    } catch (e) { toast(e.message); }
  };

  async function refresh() {
    try {
      const files = await api('/app/api/files?limit=100');
      $('#ins-files', root).innerHTML = files.length ? `<table><thead><tr><th>#</th><th>File</th><th>Status</th><th class="r">RTPs</th><th>Reconciled</th></tr></thead><tbody>
        ${files.map((f) => `<tr class="clickable ${currentFile === f.id ? 'sel' : ''}" data-file="${f.id}" tabindex="0"><td>${f.id}</td><td class="small">${esc(f.fileName)}<br><span class="faint">${time(f.receivedAt)}</span></td>
          <td>${pill(f.status)}${f.ingestRuns > 1 ? `<br>${pill('late', 'resumed after interruption')}` : ''}</td><td class="r">${n(f.rtps)}</td><td>${f.reconciled === true ? pill('pass', 'complete') : f.status === 'ACCEPTED' ? pill('pending', 'open') : '–'}</td></tr>`).join('')}</tbody></table>`
        : '<p class="empty">No files yet. Run a scenario or drop a generated file.</p>';
      for (const tr of root.querySelectorAll('[data-file]')) {
        tr.onclick = () => file(Number(tr.dataset.file));
        tr.onkeydown = (e) => e.key === 'Enter' && file(Number(tr.dataset.file));
      }
      if (currentFile) file(currentFile, true);
      exceptions();
      pain002s();
      creditor();
    } catch (e) {
      $('#ins-files', root).innerHTML = `<p class="empty">${esc(e.message)}</p>`;
    }
  }

  async function file(id, quiet) {
    currentFile = id;
    const f = await api(`/app/api/files/${id}`);
    const rec = f.reconciliation;
    const b = rec?.buckets ?? {};
    const term = (label, t) => `<span class="term"><b>${n(t?.count)}</b><small>${label}</small><small class="faint">${t ? n(t.amount) + ' EUR' : ''}</small></span>`;
    $('#ins-file', root).innerHTML = `<div class="panel"><header><h3>File ${f.id}: ${esc(f.fileName)}</h3>${pill(f.status)}
        ${f.rejectionReason ? `<span class="small muted">${esc(f.rejectionReason)}</span>` : ''}</header>
      ${rec && rec.countCheck !== 'NOT_APPLICABLE' ? `<h4>Reconciliation</h4>
        <div class="equation"><span class="term"><b>${n(rec.received)}</b><small>received</small><small class="faint">${rec.declaredAmount == null ? 'no CtrlSum' : n(rec.declaredAmount) + ' EUR'}</small></span>
          <span class="op">=</span>${term('validation failed', b.VALIDATION_FAILED)}<span class="op">+</span>${term('rejected', b.RTP_REJECTED)}
          <span class="op">+</span>${term('settled', b.SETTLED)}<span class="op">+</span>${term('payment rejected', b.PAYMENT_REJECTED)}
          <span class="op">+</span>${term('pending', b.PENDING)}</div>
        <p class="small" style="margin-bottom:14px">Counts ${pill(rec.countCheck === 'BALANCED' ? 'pass' : 'fail', rec.countCheck.toLowerCase())}, amounts ${pill(rec.amountCheck === 'BALANCED' ? 'pass' : rec.amountCheck === 'UNBALANCED' ? 'fail' : 'pending', rec.amountCheck.toLowerCase().replace('_', ' '))}. ${rec.complete ? 'Complete: nothing pending.' : 'Still open: RTPs pending.'}</p>` : ''}
      <div class="grid-3">
        <div><h4>Documents</h4><table><tbody>${f.documents.map((d) => `<tr><td class="small">${esc(d.msgId)}${d.groupStatus ? '<br>' + pill('RJCT', `${d.groupStatus} ${d.groupReasonCode}`) : ''}</td><td class="r">${n(d.nbOfTxs)}</td></tr>`).join('') || '<tr><td class="faint">none stored</td></tr>'}</tbody></table></div>
        <div><h4>pain.001 sent</h4><table><tbody>${f.pain001s.map((p) => `<tr class="clickable" data-msg="PAIN001" data-key="${esc(p.msgId)}"><td class="small">${esc(p.msgId)}</td><td class="r">${n(p.nbOfTxs)}</td><td>${p.publishedAt ? pill('good', 'sent') : pill('pending', 'waiting')}</td></tr>`).join('') || '<tr><td class="faint">none</td></tr>'}</tbody></table></div>
        <div><h4>Status Reports</h4><table><tbody>${f.statusReports.map((p) => `<tr class="clickable" data-msg="PAIN014" data-key="${esc(p.msgId)}"><td class="small">${esc(p.msgId)}</td><td class="r">${p.groupStatus ? esc('group ' + p.groupStatus) : n(p.nbOfItems) + ' items'}</td></tr>`).join('') || '<tr><td class="faint">none yet</td></tr>'}</tbody></table></div>
      </div>
      ${f.ingestRuns?.length ? `<h4 style="margin-top:16px">Loading runs</h4>
        <p class="small muted">${f.ingestRuns.length > 1 ? 'This file was interrupted and resumed: each later run carried on from the last committed chunk of 500.' : 'Loaded in one run.'} Times are the service’s local time.</p>
        <table><thead><tr><th>Run</th><th>Result</th><th>Started</th><th>Ended</th><th class="r">RTPs written</th><th class="r">Chunks committed</th></tr></thead><tbody>
        ${f.ingestRuns.map((r) => `<tr><td>${r.executionId}</td><td>${pill(r.status === 'COMPLETED' ? 'pass' : r.status === 'FAILED' ? 'fail' : 'pending', r.status.toLowerCase())}${r.exitCode && r.exitCode !== r.status ? ` <span class="faint small">${esc(r.exitCode.toLowerCase())}</span>` : ''}</td>
          <td class="small">${esc((r.startedLocal ?? '').slice(0, 19))}</td><td class="small">${esc((r.endedLocal ?? 'never: the process died').slice(0, 30))}</td>
          <td class="r">${n(r.writeCount)}</td><td class="r">${n(r.commitCount)}</td></tr>`).join('')}</tbody></table>` : ''}
      ${f.exceptions.length ? `<h4 style="margin-top:16px">Exception cases</h4><table><tbody>${f.exceptions.map((x) => `<tr><td>${pill('bad', x.caseType)}</td><td class="small"><span class="clamp">${esc(x.detail)}</span></td><td>${x.closedAt ? pill('good', 'closed') : pill('pending', 'open')}</td></tr>`).join('')}</tbody></table>` : ''}
      <h4 style="margin-top:18px">RTPs</h4>
      <div class="row" style="margin-bottom:8px"><label class="field" style="flex:0 1 260px"><span>Status</span><select id="ins-st"><option value="">All (${n(Object.values(f.rtpsByStatus).reduce((a, x) => a + x, 0))})</option>
        ${STATUSES.filter((s) => f.rtpsByStatus[s]).map((s) => `<option value="${s}">${s} (${n(f.rtpsByStatus[s])})</option>`).join('')}</select></label></div>
      <div id="ins-rtps" class="wrap-table"></div></div>`;
    for (const tr of root.querySelectorAll('#ins-file [data-msg]')) tr.onclick = () => message(tr.dataset.msg, tr.dataset.key);
    const list = async () => {
      const rows = await api(`/app/api/files/${id}/rtps?limit=200&status=${$('#ins-st', root).value}`);
      $('#ins-rtps', root).innerHTML = rows.length ? `<table><thead><tr><th>EndToEndId</th><th class="r">Amount</th><th>Status</th><th>Reason</th><th>Last reported</th></tr></thead><tbody>
        ${rows.map((r) => `<tr class="clickable" data-rtp="${esc(r.instrId)}" tabindex="0"><td class="small">${esc(r.endToEndId)}</td><td class="r">${n(Number(r.amount ?? 0))}</td>
          <td>${pill(r.currentStatus)}${r.timedOutFrom ? ` <span class="faint small">from ${esc(r.timedOutFrom)}</span>` : ''}${r.paymentHold ? ' ' + pill('wait', 'held') : ''}</td>
          <td class="small">${esc(r.statusReasonCode ?? '')}</td><td class="small">${esc(r.lastReportedStatus ?? '–')}</td></tr>`).join('')}</tbody></table>
        ${rows.length === 200 ? '<p class="small faint">First 200; filter by status to narrow down.</p>' : ''}` : '<p class="empty">No RTPs: the file was rejected before any were loaded.</p>';
      for (const tr of root.querySelectorAll('[data-rtp]')) {
        tr.onclick = () => rtp(tr.dataset.rtp);
        tr.onkeydown = (e) => e.key === 'Enter' && rtp(tr.dataset.rtp);
      }
    };
    $('#ins-st', root).onchange = list;
    await list();
    if (!quiet) $('#ins-file', root).scrollIntoView({ behavior: 'smooth', block: 'start' });
  }

  async function rtp(instrId) {
    const r = await api(`/app/api/rtps/${encodeURIComponent(instrId)}`);
    const steps = [];
    for (const h of r.history) {
      steps.push({ at: h.changedAt, html: `${h.fromStatus ? esc(h.fromStatus) + ' to ' : 'Created as '}${pill(h.toStatus)}
        ${h.sourceMsgId ? `<br><span class="small muted">because of</span> <button class="btn small" type="button" data-src="${esc(h.sourceMsgId)}">${esc(h.sourceMsgId)}</button>` : ''}` });
    }
    for (const o of r.paymentOutcomes.filter((x) => x.result !== 'APPLIED')) {
      steps.push({ at: o.receivedAt, html: `pain.002 <button class="btn small" type="button" data-p2="${esc(o.pain002MsgId)}">${esc(o.pain002MsgId)}</button> said ${pill(o.statusCode ?? 'none', o.statusCode ?? 'nothing')} at ${esc(o.statusLevel)} level: ${pill(o.result)}` });
    }
    for (const s of r.statusReportItems) {
      steps.push({ at: s.createdAt, html: `Reported to the creditor as ${pill(s.reportedCode)}${s.reasonCode ? ' ' + esc(s.reasonCode) : ''} in <button class="btn small" type="button" data-p14="${esc(s.pain014MsgId)}">${esc(s.pain014MsgId)}</button><br><span class="faint small">StsId ${esc(s.stsId)}</span>` });
    }
    for (const x of r.exceptions) {
      steps.push({ at: x.openedAt, html: `${pill('bad', x.caseType)} opened: <span class="small">${esc(x.detail)}</span>` });
      if (x.closedAt) steps.push({ at: x.closedAt, html: `${pill('good', x.caseType + ' closed')} <span class="small">${esc(x.resolution)}</span>` });
    }
    steps.sort((a, b) => (a.at ?? '').localeCompare(b.at ?? ''));
    const box = $('#ins-rtp', root);
    box.innerHTML = `<header><h3>RTP ${esc(r.instrId)}</h3>${pill(r.currentStatus)}</header>
      <table class="small" style="margin-bottom:14px"><tbody>
        <tr><td class="muted">EndToEndId (creditor)</td><td>${esc(r.endToEndId)}</td></tr>
        <tr><td class="muted">Creditor InstrId</td><td>${esc(r.orgnlInstrId ?? '–')}</td></tr>
        <tr><td class="muted">Document</td><td>${esc(r.documentMsgId)}, PmtInf ${esc(r.orgnlPmtInfId ?? '–')}</td></tr>
        <tr><td class="muted">Amount</td><td>${esc(r.amount)} ${esc(r.currency ?? '')}</td></tr>
        <tr><td class="muted">Debtor / creditor</td><td>${esc(r.debtorIban ?? '–')} / ${esc(r.creditorIban ?? '–')}</td></tr>
        <tr><td class="muted">Execution date</td><td>${esc(r.exctnDt ?? r.reqdExctnDt ?? '–')}</td></tr>
        <tr><td class="muted">Payment</td><td>${r.pain001MsgId ? `${esc(r.pain001MsgId)}, PmtInf ${esc(r.pmtInfId)}` : '–'}</td></tr>
        <tr><td class="muted">SLA deadline</td><td>${r.statusDeadline ? dateTime(r.statusDeadline) : '–'}</td></tr>
      </tbody></table>
      <ol class="timeline">${steps.map((s) => `<li><span class="when">${dateTime(s.at)}</span><br>${s.html}</li>`).join('')}</ol>`;
    for (const b of box.querySelectorAll('[data-src]')) {
      b.onclick = () => {
        const id = b.dataset.src;
        if (id === r.pain001MsgId) message('PAIN001', id, r.instrId);
        else if (id === 'SLA') toast('Changed by the SLA sweeper, not by a message');
        else if (id === r.documentMsgId) toast('The pain.013 Document itself');
        else pain002(id, r.instrId);
      };
    }
    for (const b of box.querySelectorAll('[data-p2]')) b.onclick = () => pain002(b.dataset.p2, r.instrId);
    for (const b of box.querySelectorAll('[data-p14]')) b.onclick = () => message('PAIN014', b.dataset.p14, r.endToEndId);
    box.scrollIntoView({ behavior: 'smooth', block: 'start' });
  }

  async function message(type, key, mark) {
    try { showXml(`${type === 'PAIN001' ? 'pain.001' : 'pain.014'} ${key}`, await api(`/app/api/messages/${type}/${encodeURIComponent(key)}`), mark); } catch (e) { toast(e.message); }
  }
  async function pain002(msgId, mark) {
    try {
      const p = await api(`/app/api/pain002/${encodeURIComponent(msgId)}`);
      showXml(`pain.002 ${msgId}: ${p.result ?? 'in progress'}`, p.payload, mark);
    } catch (e) { toast(e.message); }
  }

  async function exceptions() {
    const list = await api(`/app/exceptions?status=${$('#ins-ex-filter', root).value}&limit=500`);
    const box = $('#ins-ex', root);
    const byType = {};
    for (const x of list) byType[x.type] = (byType[x.type] ?? 0) + 1;
    const visible = showAllCases ? list : list.slice(0, 10);
    box.innerHTML = list.length ? `<p class="small" style="margin-bottom:8px">${Object.entries(byType).map(([t, c]) => `${pill('bad', t)} ${n(c)}`).join(' ')}${list.length === 500 ? ' (newest 500)' : ''}</p>
      <table><thead><tr><th>Type</th><th>Opened</th><th>Detail</th><th></th></tr></thead><tbody>
      ${visible.map((x) => `<tr><td>${pill(x.open === false || x.closedAt ? 'good' : 'bad', x.type)}</td><td>${time(x.openedAt)}</td>
        <td class="small"><span class="clamp" title="Click to show all">${esc(x.detail)}</span>${x.resolution ? `<span class="faint">Resolution: ${esc(x.resolution)}</span>` : ''}${x.instrId ? `<br><button class="btn small" type="button" data-xrtp="${esc(x.instrId)}">RTP</button>` : ''}</td>
        <td>${x.closedAt ? '' : `<button class="btn small" type="button" data-close="${x.id}">Close</button>`}</td></tr>`).join('')}</tbody></table>
      ${list.length > visible.length ? `<p style="margin-top:8px"><button class="btn small" type="button" id="ins-ex-all">Show all ${n(list.length)}</button></p>` : ''}`
      : '<p class="empty">No exception cases. That is what a clean run looks like.</p>';
    const all = $('#ins-ex-all', root);
    if (all) all.onclick = () => { showAllCases = true; exceptions(); };
    for (const b of box.querySelectorAll('[data-xrtp]')) b.onclick = () => rtp(b.dataset.xrtp);
    for (const c of box.querySelectorAll('.clamp')) c.onclick = () => c.classList.toggle('open');
    for (const b of box.querySelectorAll('[data-close]')) {
      b.onclick = async () => {
        const resolution = prompt('How was it resolved?');
        if (!resolution) return;
        try {
          await api(`/app/exceptions/${b.dataset.close}/close`, { method: 'POST', body: { resolution } });
          toast('Case closed');
          exceptions();
        } catch (e) { toast(e.message); }
      };
    }
  }

  async function pain002s() {
    const list = await api('/app/api/pain002?limit=20');
    const box = $('#ins-p2', root);
    box.innerHTML = list.length ? `<table><thead><tr><th>pain.002</th><th>Received</th><th class="r">Items</th><th>Result</th></tr></thead><tbody>
      ${list.map((p) => `<tr class="clickable" data-p="${esc(p.msgId)}"><td class="small">${esc(p.msgId)}</td><td>${time(p.receivedAt)}</td><td class="r">${n(p.items)}</td><td>${pill(p.result ?? 'pending', p.result ?? 'in progress')}</td></tr>`).join('')}</tbody></table>`
      : '<p class="empty">No pain.002 received yet.</p>';
    for (const tr of box.querySelectorAll('[data-p]')) tr.onclick = () => pain002(tr.dataset.p);
  }

  async function creditor() {
    const list = await api('/api/creditor');
    const box = $('#ins-cred', root);
    box.innerHTML = list.length ? `<table><thead><tr><th>pain.014</th><th>Answers Document</th><th>Picked up</th><th>Says</th></tr></thead><tbody>
      ${list.slice(0, 20).map((r) => `<tr class="clickable" data-c="${esc(r.name)}"><td class="small">${esc(r.msgId)}</td><td class="small">${esc(r.orgnlMsgId)}</td><td>${time(r.at)}</td>
        <td>${r.groupStatus ? pill(r.groupStatus, `group ${r.groupStatus} ${r.groupReason ?? ''}`) : Object.entries(r.counts).map(([k, v]) => pill(k, `${n(v)} ${k}`)).join(' ')}</td></tr>`).join('')}</tbody></table>`
      : '<p class="empty">The creditor has received no Status Report yet. The reporter runs every 5 seconds locally.</p>';
    for (const tr of box.querySelectorAll('[data-c]')) tr.onclick = async () => showXml(`pain.014 ${tr.dataset.c}`, await api(`/api/creditor/${encodeURIComponent(tr.dataset.c)}`));
  }

  refresh();
  return refresh;
}
