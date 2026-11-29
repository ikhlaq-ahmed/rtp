// Generate pain.013: shape a file, choose how many RTPs should trip each rule, preview or drop it, then check
// what the service did against what each RTP was meant to do.
import { $, api, esc, n, pill, showXml, toast, time } from './ui.mjs';

const HOSTILE = [
  ['xxe', 'XXE attempt'], ['billion-laughs', 'Entity expansion bomb'], ['not-xml', 'Not XML'], ['wrong-message', 'Wrong message type'],
];

export async function renderGenerate(root) {
  const { defaults, scenarios } = await api('/api/generator');
  const mixRows = Object.entries(scenarios).filter(([k]) => k !== 'valid');
  root.innerHTML = `
    <div class="section-head"><h2>Generate pain.013</h2></div>
    <p class="lede">Every generated RTP knows the outcome the service should give it. After the service has processed a file, check it to compare, RTP by RTP.</p>
    <div class="grid-2">
      <form class="panel" id="gen-form" autocomplete="off">
        <header><h3>File shape</h3></header>
        <div class="row">
          <label class="field"><span>Files</span><input type="number" name="files" min="1" max="50" value="${defaults.files}"></label>
          <label class="field"><span>Documents per file</span><input type="number" name="documentsPerFile" min="1" max="20" value="${defaults.documentsPerFile}"></label>
          <label class="field"><span>RTPs per Document</span><input type="number" name="rtpsPerDocument" min="1" max="20000" value="${defaults.rtpsPerDocument}"></label>
        </div>
        <div class="row">
          <label class="field"><span>Amount from (EUR)</span><input type="number" name="amountMin" min="0.01" step="0.01" value="${defaults.amountMin}"></label>
          <label class="field"><span>to</span><input type="number" name="amountMax" min="0.01" step="0.01" value="${defaults.amountMax}"></label>
          <label class="field"><span>SCT Inst share (%)</span><input type="number" name="instShare" min="0" max="100" value="${defaults.instShare}"></label>
        </div>
        <div class="row">
          <label class="field"><span>Execution date (days from today)</span><input type="number" name="executionOffsetDays" min="0" max="60" value="${defaults.executionOffsetDays}"></label>
          <label class="field"><span>Expiry (days from today)</span><input type="number" name="expiryOffsetDays" min="1" max="90" value="${defaults.expiryOffsetDays}"></label>
        </div>
        <div class="row">
          <label class="field"><span>Remittance information</span>
            <select name="remittance"><option value="ustrd">Unstructured text</option><option value="scor">Structured creditor reference</option><option value="none">None</option></select></label>
          <label class="field"><span>Control totals of the first Document</span>
            <select name="controlTotals"><option value="ok">Correct</option><option value="ctrlsum">Wrong CtrlSum (AM10)</option><option value="nboftxs">Wrong NbOfTxs (AM18)</option></select>
            <small>A wrong total rejects the whole file.</small></label>
        </div>
        <label class="check"><input type="checkbox" name="creditorInstrId" checked> Creditor sends its own InstrId</label>

        <h3 style="margin:18px 0 8px">How many RTPs should trip each rule</h3>
        <div class="mix">
          <span class="small faint">Percent of RTPs</span><span></span><span class="small faint">Expected</span>
          ${mixRows.map(([k, s]) => `<label for="mix-${k}">${esc(s.label)}</label><input id="mix-${k}" type="number" min="0" max="100" value="0" data-mix="${k}"><span class="code-col">${esc(s.expected)}</span>`).join('')}
        </div>
        <div class="row" style="margin-top:18px">
          <button class="btn" type="button" id="gen-preview">Preview</button>
          <button class="btn primary" type="button" id="gen-drop">Drop in FileAct inbox</button>
        </div>
      </form>
      <div>
        <div class="panel" id="gen-result"><header><h3>Preview</h3></header><p class="empty">Preview a file to see its Documents and the expected outcomes before dropping it.</p></div>
        <div class="panel quiet">
          <header><h3>Hostile files</h3><span class="muted small">The service must refuse each one as a whole, without reading anything outside the file.</span></header>
          <div class="row">${HOSTILE.map(([k, l]) => `<button class="btn" type="button" data-hostile="${k}">${esc(l)}</button>`).join('')}</div>
        </div>
      </div>
    </div>
    <div class="panel">
      <header><h3>Generated files</h3><div class="actions"><button class="btn small" type="button" id="gen-refresh">Refresh</button></div></header>
      <div id="gen-list" class="wrap-table"></div>
    </div>
    <div id="gen-check"></div>`;

  const options = () => {
    const f = $('#gen-form', root);
    const v = (name) => f.elements[name].value;
    const mix = {};
    for (const i of root.querySelectorAll('[data-mix]')) if (Number(i.value) > 0) mix[i.dataset.mix] = Number(i.value);
    return {
      files: Number(v('files')), documentsPerFile: Number(v('documentsPerFile')), rtpsPerDocument: Number(v('rtpsPerDocument')),
      amountMin: Number(v('amountMin')), amountMax: Number(v('amountMax')), instShare: Number(v('instShare')),
      executionOffsetDays: Number(v('executionOffsetDays')), expiryOffsetDays: Number(v('expiryOffsetDays')),
      remittance: v('remittance'), controlTotals: v('controlTotals'), creditorInstrId: f.elements.creditorInstrId.checked, mix,
    };
  };
  const show = (files) => {
    $('#gen-result', root).innerHTML = `<header><h3>${files[0].dropped ? 'Dropped' : 'Preview'}</h3></header>` + files.map((f, i) => `
      <div style="margin-bottom:14px">
        <h4>${esc(f.name)} <span class="faint small">${n(f.bytes)} bytes</span></h4>
        <p class="small muted">${f.documents.map((d) => `${esc(d.msgId)}: ${n(d.rtps)} RTPs${d.expectedGroup ? ' (' + esc(d.expectedGroup) + ')' : ''}`).join('<br>')}</p>
        <table style="margin-top:6px"><tbody>${f.expected.map(([e, c]) => `<tr><td>${esc(e)}</td><td class="r">${n(c)}</td></tr>`).join('')}</tbody></table>
        <button class="btn small" type="button" data-xml="${i}" style="margin-top:6px">View XML</button>
      </div>`).join('');
    for (const b of root.querySelectorAll('[data-xml]')) b.onclick = () => showXml(files[b.dataset.xml].name, files[b.dataset.xml].xml);
  };
  $('#gen-preview', root).onclick = async () => {
    try { show(await api('/api/generate', { method: 'POST', body: { options: options() } })); } catch (e) { toast(e.message); }
  };
  $('#gen-drop', root).onclick = async () => {
    try {
      const files = await api('/api/generate', { method: 'POST', body: { options: options(), drop: true } });
      show(files);
      toast(`Dropped ${files.length} file(s)`);
      refresh();
    } catch (e) { toast(e.message); }
  };
  for (const b of root.querySelectorAll('[data-hostile]')) {
    b.onclick = async () => {
      try {
        const h = await api('/api/generate/hostile', { method: 'POST', body: { kind: b.dataset.hostile } });
        toast(`Dropped ${h.name}. Expected: ${h.expected}`);
        refresh();
      } catch (e) { toast(e.message); }
    };
  }
  $('#gen-refresh', root).onclick = refresh;

  async function refresh() {
    const list = await api('/api/generated');
    $('#gen-list', root).innerHTML = list.length ? `<table><thead><tr><th>File</th><th>Kind</th><th class="r">RTPs</th><th>Dropped</th><th></th></tr></thead><tbody>
      ${list.map((g) => `<tr><td>${esc(g.name)}${g.expected ? `<br><span class="faint small">Expected: ${esc(g.expected)}</span>` : ''}</td><td>${esc(g.kind)}</td>
        <td class="r">${n(g.rtps)}</td><td>${time(g.droppedAt)}</td>
        <td><button class="btn small" type="button" data-check="${esc(g.name)}">Check</button>
          <button class="btn small" type="button" data-see="${esc(g.name)}">XML</button>
          ${g.kind === 'generated' ? `<button class="btn small" type="button" data-resend="${esc(g.name)}">Resend identical</button>
          <button class="btn small" type="button" data-samemsg="${esc(g.name)}">Resend with same MsgId</button>` : ''}</td></tr>`).join('')}
      </tbody></table>` : '<p class="empty">Nothing generated yet. Run a scenario or drop a file.</p>';
    for (const b of root.querySelectorAll('[data-check]')) b.onclick = () => check(b.dataset.check);
    for (const b of root.querySelectorAll('[data-see]')) b.onclick = async () => showXml(b.dataset.see, await api(`/api/generated/${encodeURIComponent(b.dataset.see)}/xml`));
    for (const [attr, same] of [['resend', false], ['samemsg', true]]) {
      for (const b of root.querySelectorAll(`[data-${attr}]`)) {
        b.onclick = async () => {
          try {
            const r = await api('/api/generate/resend', { method: 'POST', body: { name: b.dataset[attr], sameMsgId: same } });
            toast(`Dropped ${r.name}`);
            refresh();
          } catch (e) { toast(e.message); }
        };
      }
    }
  }

  async function check(name) {
    const box = $('#gen-check', root);
    box.innerHTML = '<p class="empty">Checking…</p>';
    try {
      const c = await api(`/api/check/${encodeURIComponent(name)}`);
      const s = c.summary ?? {};
      box.innerHTML = `<div class="panel"><header><h3>Expected against actual: ${esc(name)}</h3>
          <span>${c.fileStatus ? pill(c.fileStatus) : esc(c.status)}</span>
          <div class="actions"><button class="btn small" type="button" id="check-again">Check again</button></div></header>
        ${c.expected ? `<p class="small muted">File-level expectation: ${esc(c.expected)}</p>` : ''}
        <div class="stats">${Object.entries(s).map(([k, v]) => `<div class="stat"><strong>${n(v)}</strong><span>${pill(k)}</span></div>`).join('')}</div>
        ${c.rows.length ? `<div class="wrap-table"><table><thead><tr><th>EndToEndId</th><th>Scenario</th><th>Expected</th><th>Actual</th><th>Reported to creditor</th><th>Verdict</th></tr></thead><tbody>
          ${c.rows.sort((a, b) => (a.verdict === 'fail' ? -1 : 0) - (b.verdict === 'fail' ? -1 : 0)).slice(0, 300).map((r) => `<tr>
            <td class="small">${esc(r.endToEndId)}</td><td class="small">${esc(r.scenario)}</td><td class="small">${esc(r.expected)}</td>
            <td class="small">${esc(r.actual ?? '–')}</td><td class="small">${r.reported.map((x) => pill(x.split(' ')[0], x)).join(' ') || '–'}</td><td>${pill(r.verdict)}</td></tr>`).join('')}
          </tbody></table></div>${c.rows.length > 300 ? `<p class="small faint">First 300 of ${n(c.rows.length)} rows, failures first.</p>` : ''}` : ''}</div>`;
      $('#check-again', root).onclick = () => check(name);
    } catch (e) {
      box.innerHTML = `<p class="empty">${esc(e.message)}</p>`;
    }
  }
  refresh();
}
