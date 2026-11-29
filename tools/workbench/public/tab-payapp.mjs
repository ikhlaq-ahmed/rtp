// Payment App: the simulator's policy, every pain.001 it read, its answers, a free-form pain.002, dead letters.
import { $, api, esc, n, pill, showXml, time, toast } from './ui.mjs';

const CHAOS = [
  ['duplicatePct', 'Send the same pain.002 twice', 'DUPLICATE: ignored'],
  ['lateActcPct', 'Send ACTC again after the outcome', 'SUPERSEDED: stale, no error'],
  ['conflictPct', 'Send RJCT after ACSC', 'CONFLICT: exception case, stays SETTLED'],
  ['unmatchedPct', 'Add an InstrId we never sent', 'UNMATCHED: exception case'],
  ['unknownOrgnlPct', 'Answer a pain.001 that does not exist', 'UNMATCHED: exception case'],
  ['invalidXmlPct', 'Send broken XML', 'L2 dead letter + TERMINAL_ERROR'],
];

export async function renderPayApp(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Payment App</h2></div>
    <p class="lede">This stands in for the Payment App, which another team owns. It reads every pain.001 the service puts on MQ and answers with pain.002 the way you set it here, including the awkward cases.</p>
    <div class="grid-2">
      <form class="panel" id="pa-form" autocomplete="off"></form>
      <div>
        <div class="panel"><header><h3>Answer one pain.001 by hand</h3><span class="muted small">Pick one below, or write any pain.002.</span></header>
          <label class="field"><span>pain.002 to send</span><textarea id="pa-raw" rows="12" spellcheck="false" placeholder="Choose “Write pain.002” on a pain.001 below to start from a template."></textarea></label>
          <button class="btn primary" type="button" id="pa-send">Send pain.002</button>
        </div>
        <div class="panel quiet"><header><h3>Dead letters</h3><span class="muted small">Read off the L1 and L2 queues for display.</span></header><div id="pa-dlq"></div></div>
      </div>
    </div>
    <div class="panel"><header><h3>pain.001 read from MQ</h3><div class="actions"><button class="btn small" type="button" id="pa-refresh">Refresh</button></div></header>
      <div id="pa-pain001" class="wrap-table"></div></div>
    <div class="panel"><header><h3>pain.002 sent</h3></header><div id="pa-pain002" class="wrap-table"></div></div>`;

  const { policy } = await api('/api/payment-app');
  renderPolicy(policy);
  $('#pa-send', root).onclick = async () => {
    try {
      const r = await api('/api/payment-app/send', { method: 'POST', body: { xml: $('#pa-raw', root).value } });
      toast(`Sent pain.002 ${r.msgId}`);
      refresh();
    } catch (e) { toast(e.message); }
  };
  $('#pa-refresh', root).onclick = refresh;
  refresh();

  function renderPolicy(p) {
    const f = $('#pa-form', root);
    f.innerHTML = `<header><h3>How it answers</h3></header>
      <div class="row">
        <label class="field"><span>Mode</span><select name="mode">
          <option value="auto" ${p.mode === 'auto' ? 'selected' : ''}>Answer automatically by these rules</option>
          <option value="hold" ${p.mode === 'hold' ? 'selected' : ''}>Hold every pain.001 for me</option></select></label>
        <label class="check" style="flex:1 1 200px"><input type="checkbox" name="paused" ${p.paused ? 'checked' : ''}> Down: read nothing from MQ</label>
      </div>
      <div class="row">
        <label class="field"><span>First answer after (ms)</span><input type="number" name="delayMs" min="0" value="${p.delayMs}"></label>
        <label class="field"><span>Outcome after ACTC (ms)</span><input type="number" name="finalDelayMs" min="0" value="${p.finalDelayMs}"></label>
      </div>
      <label class="check"><input type="checkbox" name="actcFirst" ${p.actcFirst ? 'checked' : ''}> Send ACTC before the outcome</label>
      <label class="check"><input type="checkbox" name="echoInstrId" ${p.echoInstrId ? 'checked' : ''}> Echo the service’s InstrId (otherwise EndToEndId only)</label>
      <div class="row">
        <label class="field"><span>Settle (ACSC) %</span><input type="number" name="settlePct" min="0" max="100" value="${p.settlePct}"></label>
        <label class="field"><span>Reject (RJCT) %</span><input type="number" name="rejectPct" min="0" max="100" value="${p.rejectPct}"></label>
        <label class="field"><span>Reject reasons</span><input type="text" name="rejectReasons" value="${esc(p.rejectReasons.join(' '))}"></label>
      </div>
      <p class="small faint" style="margin:-4px 0 14px">Whatever is left of 100 % gets no final answer: those Payments time out.</p>
      <h3 style="margin-bottom:8px">Misbehaviour</h3>
      <div class="mix">
        <span class="small faint">What it does</span><span class="small faint">% of pain.001</span><span class="small faint">The service should</span>
        ${CHAOS.map(([k, l, e]) => `<label for="c-${k}">${esc(l)}</label><input id="c-${k}" type="number" min="0" max="100" value="${p.chaos[k]}" data-chaos="${k}"><span class="code-col">${esc(e)}</span>`).join('')}
      </div>
      <div class="row" style="margin-top:16px"><button class="btn primary" type="button" id="pa-save">Apply</button></div>`;
    $('#pa-save', root).onclick = async () => {
      const el = f.elements;
      const chaos = {};
      for (const i of f.querySelectorAll('[data-chaos]')) chaos[i.dataset.chaos] = Number(i.value);
      try {
        const saved = await api('/api/payment-app/policy', { method: 'PUT', body: {
          mode: el.mode.value, paused: el.paused.checked, delayMs: Number(el.delayMs.value), finalDelayMs: Number(el.finalDelayMs.value),
          actcFirst: el.actcFirst.checked, echoInstrId: el.echoInstrId.checked, settlePct: Number(el.settlePct.value),
          rejectPct: Number(el.rejectPct.value), rejectReasons: el.rejectReasons.value.split(/[\s,]+/).filter(Boolean), chaos } });
        renderPolicy(saved);
        toast('Payment App updated');
      } catch (e) { toast(e.message); }
    };
  }

  async function refresh() {
    const [received, sent, dlq] = await Promise.all([api('/api/payment-app/pain001'), api('/api/payment-app/pain002'), api('/api/dead-letters')]);
    $('#pa-pain001', root).innerHTML = received.length ? `<table><thead><tr><th>pain.001</th><th>Read</th><th class="r">Payments</th><th>State</th><th>Answers</th><th></th></tr></thead><tbody>
      ${received.map((e) => `<tr><td class="small">${esc(e.msgId)}</td><td>${time(e.receivedAt)}</td><td class="r">${n(e.payments)}</td>
        <td>${pill(e.state)}</td>
        <td class="small">${e.answers.map((a) => esc(a.what)).join('<br>') || '–'}</td>
        <td style="white-space:nowrap"><button class="btn small" type="button" data-a="settle" data-m="${esc(e.msgId)}">Settle all</button>
          <button class="btn small" type="button" data-a="reject" data-m="${esc(e.msgId)}">Reject all</button>
          <button class="btn small" type="button" data-a="actc" data-m="${esc(e.msgId)}">ACTC</button>
          <button class="btn small" type="button" data-a="silent" data-m="${esc(e.msgId)}">Never answer</button>
          <button class="btn small" type="button" data-write="${esc(e.msgId)}">Write pain.002</button>
          <button class="btn small" type="button" data-view="${esc(e.msgId)}">XML</button></td></tr>`).join('')}</tbody></table>`
      : '<p class="empty">No pain.001 read yet. Run a scenario: the service sends one as soon as it accepts RTPs.</p>';
    $('#pa-pain002', root).innerHTML = sent.length ? `<table><thead><tr><th>pain.002</th><th>For pain.001</th><th>Sent</th><th>What</th><th></th></tr></thead><tbody>
      ${sent.slice(0, 100).map((s, i) => `<tr><td class="small">${esc(s.msgId)}</td><td class="small">${esc(s.orgnlMsgId)}</td><td>${time(s.sentAt)}</td><td class="small">${esc(s.what)}</td>
        <td><button class="btn small" type="button" data-sent="${i}">XML</button></td></tr>`).join('')}</tbody></table>` : '<p class="empty">Nothing sent yet.</p>';
    $('#pa-dlq', root).innerHTML = dlq.length ? `<table><thead><tr><th>Level</th><th>When</th><th>Reason</th><th></th></tr></thead><tbody>
      ${dlq.map((d, i) => `<tr><td>${pill(d.level)}</td><td>${time(d.at)}</td><td class="small">${esc(d.reason)}</td><td><button class="btn small" type="button" data-dlq="${i}">Body</button></td></tr>`).join('')}</tbody></table>`
      : '<p class="empty">No dead letters. Send broken XML from Misbehaviour to see one.</p>';

    for (const b of root.querySelectorAll('[data-a]')) {
      b.onclick = async () => {
        const reason = b.dataset.a === 'reject' ? prompt('Reject reason code', 'AM04') : undefined;
        if (b.dataset.a === 'reject' && !reason) return;
        try {
          await api('/api/payment-app/answer', { method: 'POST', body: { msgId: b.dataset.m, action: b.dataset.a, reason } });
          toast(b.dataset.a === 'silent' ? 'This pain.001 will never be answered' : 'pain.002 sent');
          refresh();
        } catch (e) { toast(e.message); }
      };
    }
    for (const b of root.querySelectorAll('[data-view]')) b.onclick = async () => showXml(`pain.001 ${b.dataset.view}`, (await api(`/api/payment-app/pain001/${encodeURIComponent(b.dataset.view)}`)).xml);
    for (const b of root.querySelectorAll('[data-write]')) {
      b.onclick = async () => {
        const e = await api(`/api/payment-app/pain001/${encodeURIComponent(b.dataset.write)}`);
        const blocks = e.parsed.pmtInfs.map((p) => `<OrgnlPmtInfAndSts><OrgnlPmtInfId>${p.pmtInfId}</OrgnlPmtInfId>`
          + p.payments.map((x) => `\n    <TxInfAndSts><OrgnlInstrId>${x.instrId}</OrgnlInstrId><OrgnlEndToEndId>${x.endToEndId}</OrgnlEndToEndId><TxSts>ACSC</TxSts></TxInfAndSts>`).join('')
          + '\n  </OrgnlPmtInfAndSts>').join('\n  ');
        $('#pa-raw', root).value = `<?xml version="1.0" encoding="UTF-8"?>
<Document xmlns="urn:iso:std:iso:20022:tech:xsd:pain.002.001.03"><CstmrPmtStsRpt>
  <GrpHdr><MsgId>MANUAL-${Date.now().toString(36).toUpperCase()}</MsgId><CreDtTm>${new Date().toISOString().slice(0, 19)}</CreDtTm></GrpHdr>
  <OrgnlGrpInfAndSts><OrgnlMsgId>${e.msgId}</OrgnlMsgId><OrgnlMsgNmId>pain.001.001.03</OrgnlMsgNmId><GrpSts>PART</GrpSts></OrgnlGrpInfAndSts>
  ${blocks}
</CstmrPmtStsRpt></Document>`;
        $('#pa-raw', root).focus();
      };
    }
    for (const b of root.querySelectorAll('[data-sent]')) b.onclick = () => showXml(`pain.002 ${sent[b.dataset.sent].msgId}`, sent[b.dataset.sent].xml);
    for (const b of root.querySelectorAll('[data-dlq]')) b.onclick = () => showXml(`${dlq[b.dataset.dlq].level} dead letter`, dlq[b.dataset.dlq].body);
  }
  return refresh;
}
