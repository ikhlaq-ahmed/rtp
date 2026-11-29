// The route map: the eight steps of the flow as stations on one line, with live counts.
import { $, esc, n, lamp } from './ui.mjs';
import { STEPS } from './explain.mjs';

let selected = null;
let last = { overview: null, state: null };

const sum = (obj, ...keys) => keys.reduce((t, k) => t + (obj?.[k] ?? 0), 0);

function values({ overview: o, state: s }) {
  const r = o?.rtpsByStatus ?? {};
  const f = o?.filesByStatus ?? {};
  const ex = o?.openExceptionsByType ?? {};
  const pa = s?.paymentApp ?? {};
  const total = Object.values(r).reduce((a, b) => a + b, 0);
  return {
    inbox: { big: sum(f, 'ACCEPTED', 'RECEIVED', 'REJECTED_DUPLICATE', 'REJECTED_SCHEMA', 'REJECTED_CONTROL_TOTALS'), unit: 'files',
      subs: [['good', `${n(f.ACCEPTED)} accepted`], ['bad', `${n(sum(f, 'REJECTED_DUPLICATE', 'REJECTED_SCHEMA', 'REJECTED_CONTROL_TOTALS'))} rejected`]],
      alert: (ex.DUPLICATE_FILE ?? 0) > 0 },
    ingest: { big: total, unit: 'RTPs', subs: [['bad', `${n(r.VALIDATION_FAILED)} failed validation`], ['', `${n(r.RECEIVED)} awaiting Decision`]] },
    decision: { big: total - sum(r, 'RECEIVED', 'VALIDATION_FAILED', 'RTP_REJECTED'), unit: 'accepted',
      subs: [['bad', `${n(r.RTP_REJECTED)} rejected`]] },
    pain001: { big: o?.pain001Files ?? 0, unit: 'pain.001 files',
      subs: [['', `${n(o?.outbox?.pending)} waiting in outbox`], ['wait', `${n(o?.paymentsHeld)} Payments held`]],
      alert: (o?.paymentsHeld ?? 0) > 0 || (o?.outbox?.failed ?? 0) > 0 },
    payapp: { big: pa.received ?? 0, unit: 'pain.001 read',
      subs: [[pa.policy?.paused ? 'bad' : 'good', pa.policy?.paused ? 'paused' : `answering: ${pa.policy?.mode ?? '–'}`], ['wait', `${n(pa.states?.held)} held for you`]] },
    pain002: { big: r.SETTLED ?? 0, unit: 'settled',
      subs: [['bad', `${n(r.PAYMENT_REJECTED)} rejected`], ['late', `${n(r.TIMED_OUT)} timed out`], ['', `${n(sum(r, 'IN_PAIN001', 'PAYMENT_ACCEPTED_TECH'))} in flight`]],
      alert: sum(ex, 'CONFLICTING_OUTCOME', 'UNMATCHED_PAIN002', 'TERMINAL_ERROR') > 0 || (s?.deadLetters ?? 0) > 0 },
    reconcile: { big: o?.filesReconciled ?? 0, unit: 'files complete',
      subs: [['bad', `${n(o?.filesUnbalanced)} unbalanced`]], alert: (o?.filesUnbalanced ?? 0) > 0 },
    pain014: { big: o?.statusReports ?? 0, unit: 'Status Reports',
      subs: [['', `${n(o?.reportsDue)} changes to report`], ['good', `${n(s?.creditorReports)} in creditor inbox`]] },
  };
}

export function renderRoute(data, onNavigate) {
  last = data;
  const v = values(data);
  const ol = $('#stations');
  ol.innerHTML = STEPS.map((st, i) => {
    const x = v[st.id];
    const cls = ['station', selected === st.id ? 'selected' : '', x.alert ? 'alert' : ''].join(' ');
    return `<li class="${cls}"><button type="button" data-station="${st.id}" aria-expanded="${selected === st.id}">
      <span class="dot">${i + 1}</span>
      <span class="name">${esc(st.short)}</span>
      <span class="who">${esc(st.who)}</span>
      <span class="big">${n(x.big)}</span>
      <span class="faint small">${esc(x.unit)}</span>
      <span class="sub">${x.subs.map(([k, t]) => (k ? lamp(k, t) : `<span>${esc(t)}</span>`)).join('')}</span>
    </button></li>`;
  }).join('');
  for (const b of ol.querySelectorAll('button')) {
    b.onclick = () => {
      selected = selected === b.dataset.station ? null : b.dataset.station;
      renderRoute(last, onNavigate);
      renderDetail(onNavigate);
    };
  }
}

const TARGET = { inbox: 'generate', ingest: 'inspect', decision: 'inspect', pain001: 'inspect', payapp: 'payapp', pain002: 'payapp', reconcile: 'inspect', pain014: 'inspect' };

function renderDetail(onNavigate) {
  const box = $('#station-detail');
  const st = STEPS.find((s) => s.id === selected);
  if (!st) {
    box.hidden = true;
    return;
  }
  box.hidden = false;
  box.innerHTML = `<div><h3>${esc(st.name)}</h3><p class="prose">${esc(st.text)}</p></div>
    <div><h4>Watch here</h4><p class="muted small">${esc(st.watch)}</p>
    <p style="margin-top:12px"><button class="btn small" type="button" id="station-go">Open ${esc(TARGET[st.id] === 'payapp' ? 'Payment App' : TARGET[st.id] === 'generate' ? 'Generate pain.013' : 'Inspect')}</button></p></div>`;
  $('#station-go').onclick = () => onNavigate(TARGET[st.id]);
}
