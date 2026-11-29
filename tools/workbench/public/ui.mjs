// Shared helpers: fetch, escaping, formatting, status pills, the XML viewer, toasts.
export const $ = (sel, root = document) => root.querySelector(sel);
export const $$ = (sel, root = document) => [...root.querySelectorAll(sel)];

export const esc = (s) => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

export async function api(path, { method = 'GET', body } = {}) {
  const r = await fetch(path, { method, headers: body ? { 'content-type': 'application/json' } : {}, body: body ? JSON.stringify(body) : undefined });
  const type = r.headers.get('content-type') ?? '';
  const data = type.includes('json') ? await r.json() : await r.text();
  if (!r.ok) throw new Error((data && data.error) || (data && data.detail) || (typeof data === 'string' && data) || `HTTP ${r.status}`);
  return data;
}

export function toast(text) {
  const t = document.createElement('div');
  t.className = 'toast';
  t.setAttribute('role', 'status');
  t.textContent = text;
  document.body.append(t);
  setTimeout(() => t.remove(), 3200);
}

export const n = (v) => (v ?? 0).toLocaleString('en-GB');
export const time = (iso) => (iso ? new Date(iso.endsWith('Z') ? iso : iso + 'Z').toLocaleTimeString('en-GB') : '');
export const dateTime = (iso) => (iso ? new Date(iso.endsWith('Z') ? iso : iso + 'Z').toLocaleString('en-GB') : '');

const STATUS_KIND = {
  SETTLED: 'good', VALIDATION_FAILED: 'bad', RTP_REJECTED: 'bad', PAYMENT_REJECTED: 'bad', TIMED_OUT: 'late',
  RECEIVED: 'neutral', RTP_ACCEPTED: 'neutral', IN_PAIN001: 'neutral', PAYMENT_ACCEPTED_TECH: 'neutral',
  ACCEPTED: 'good', REJECTED_DUPLICATE: 'bad', REJECTED_CONTROL_TOTALS: 'bad', REJECTED_SCHEMA: 'bad',
  APPLIED: 'good', SUPERSEDED: 'neutral', NO_CHANGE: 'neutral', CONFLICT: 'bad', UNMATCHED: 'bad', FAILED: 'bad', DUPLICATE: 'neutral',
  pass: 'good', 'pass (before cut-off)': 'good', fail: 'bad', pending: 'wait',
  ACSC: 'good', ACCP: 'neutral', RJCT: 'bad', ACTC: 'neutral', PART: 'wait',
  good: 'good', bad: 'bad', wait: 'wait', late: 'late', neutral: 'neutral',
  held: 'wait', ignored: 'bad', answered: 'good', 'partly answered': 'wait', processing: 'neutral', L1: 'wait', L2: 'bad',
};
export const pill = (s, label) => `<span class="pill ${STATUS_KIND[s] ?? 'neutral'}">${esc(label ?? s)}</span>`;
export const lamp = (kind, label) => `<span class="lamp ${kind}">${esc(label)}</span>`;

/** Indents XML and colours tags; marks every occurrence of `mark`. Display only. */
export function prettyXml(xml, mark) {
  const tokens = String(xml).replace(/>\s*</g, '><').split(/(<[^>]+>)/).filter((t) => t !== '');
  let depth = 0;
  const lines = [];
  let line = '';
  for (const t of tokens) {
    if (t.startsWith('</')) {
      depth = Math.max(0, depth - 1);
      if (line) { lines.push(line + t); line = ''; } else lines.push('  '.repeat(depth) + t);
    } else if (t.startsWith('<?') || t.startsWith('<!') || t.endsWith('/>')) {
      if (line) { lines.push(line); line = ''; }
      lines.push('  '.repeat(depth) + t);
    } else if (t.startsWith('<')) {
      if (line) lines.push(line);
      line = '  '.repeat(depth) + t;
      depth++;
    } else {
      line += t;
    }
  }
  if (line) lines.push(line);
  let html = esc(lines.join('\n'))
    .replace(/(&lt;\/?)([\w:.-]+)/g, '$1<span class="t">$2</span>')
    .replace(/([\w:-]+)=(&quot;[^&]*&quot;)/g, '<span class="a">$1</span>=$2');
  if (mark) {
    const m = esc(mark).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    html = html.replace(new RegExp(`(${m})(?![^<]*>)`, 'g'), '<mark>$1</mark>');
  }
  return html;
}

export function showXml(title, xml, mark) {
  const dlg = $('#viewer');
  $('#viewer-title').textContent = title;
  $('#viewer-body').innerHTML = xml ? prettyXml(xml, mark) : '<span class="faint">Empty.</span>';
  $('#viewer-copy').onclick = () => navigator.clipboard.writeText(xml).then(() => toast('XML copied'));
  dlg.showModal();
  const first = $('#viewer-body mark');
  if (first) first.scrollIntoView({ block: 'center' });
}

export function wireViewer() {
  $('#viewer-close').onclick = () => $('#viewer').close();
}
