// Resilience: interrupt the service like a power cut, restart it, and watch it carry on where it stopped.
import { $, api, dateTime, esc, n, pill, time, toast } from './ui.mjs';

let timer = null;
let shown = null; // id of the run in the panel

export async function renderResilience(root, { navigate }) {
  const s = await api('/api/drills');
  root.innerHTML = `
    <div class="section-head"><h2>Resilience</h2></div>
    <p class="lede">Each drill interrupts the service at a bad moment, the way a power cut or a killed process would, restarts it, and checks that it carries on exactly where it stopped: nothing lost, nothing done twice, nothing hidden.</p>
    <p class="small muted" style="margin:-10px 0 20px">
      ${s.servicePid ? `The service runs on this machine as process ${esc(s.servicePid)}.` : 'The service is not running on this machine.'}
      ${s.canRestart ? 'The workbench can restart it.' : '<strong>The workbench cannot restart the service: start it with JAVA_HOME set to use the drills that kill it.</strong>'}
      The drills kill and restart the local service only; never point the workbench at a shared environment.</p>
    <div class="grid-2">
      <div>
        ${s.drills.map((d) => `
          <div class="panel quiet drill">
            <header><h3>${esc(d.title)}</h3>${d.kills ? '<span class="pill bad">kills the service</span>' : '<span class="pill neutral">no restart</span>'}</header>
            <p class="small">${esc(d.what)}</p>
            <p class="small muted" style="margin-top:6px"><strong>Proves:</strong> ${esc(d.proves)}</p>
            <div class="row" style="margin-top:10px">
              <label class="field" style="flex:0 1 140px"><span>RTPs</span><input type="number" min="10" max="100000" value="${d.defaultRtps}" data-rtps="${d.id}"></label>
              <button class="btn primary" type="button" data-drill="${d.id}" ${d.kills && !s.canRestart ? 'disabled' : ''}>Run drill</button>
            </div>
          </div>`).join('')}
      </div>
      <div>
        <div class="panel" id="drill-run"><header><h3>Drill</h3></header><p class="empty">Run a drill to follow it here, step by step.</p></div>
      </div>
    </div>
    <div class="panel quiet"><header><h3>Earlier drills</h3></header><div id="drill-history" class="wrap-table"></div></div>`;

  for (const b of root.querySelectorAll('[data-drill]')) {
    b.onclick = async () => {
      const id = b.dataset.drill;
      const rtps = Number(root.querySelector(`[data-rtps="${id}"]`).value);
      try {
        const run = await api('/api/drills', { method: 'POST', body: { drill: id, rtps } });
        shown = run.id;
        toast(`Drill started: ${run.title}`);
        poll();
      } catch (e) { toast(e.message); }
    };
  }

  async function poll() {
    clearTimeout(timer);
    const summary = await api('/api/drills');
    const busy = summary.current && !summary.current.finishedAt;
    for (const b of root.querySelectorAll('[data-drill]')) {
      const d = summary.drills.find((x) => x.id === b.dataset.drill);
      b.disabled = busy || (d.kills && !summary.canRestart);
    }
    if (summary.current && (!shown || shown === summary.current.id)) show(summary.current);
    else if (shown) show(await api(`/api/drills/${shown}`));
    history(summary.runs);
    if (busy) timer = setTimeout(poll, 1500);
  }

  function show(run) {
    shown = run.id;
    const checks = run.entries.filter((e) => e.kind === 'check');
    const passed = checks.filter((e) => e.ok).length;
    $('#drill-run', root).innerHTML = `<header><h3>${esc(run.title)}</h3>
        ${pill(run.status === 'passed' ? 'pass' : run.status === 'running' ? 'pending' : 'fail', run.status)}
        <span class="muted small">${n(run.rtps)} RTPs, started ${time(run.startedAt)}${run.finishedAt ? `, took ${Math.round((new Date(run.finishedAt) - new Date(run.startedAt)) / 1000)} s` : ''}</span></header>
      ${checks.length ? `<p class="small" style="margin-bottom:12px">${passed} of ${checks.length} checks passed</p>` : ''}
      <ol class="timeline">${run.entries.map((e) => `<li><span class="when">${time(e.at)}</span><br>
        ${e.kind === 'check' ? `${pill(e.ok ? 'pass' : 'fail', e.ok ? 'pass' : 'fail')} ${esc(e.text)}` : e.kind === 'note' ? `<span class="muted">${esc(e.text)}</span>` : esc(e.text)}</li>`).join('')}
        ${run.finishedAt ? '' : '<li><span class="muted">Running…</span></li>'}</ol>
      ${run.finishedAt && run.drill !== 'partial-transfer' ? '<p style="margin-top:10px"><button class="btn small" type="button" id="drill-inspect">Open the file in Inspect</button></p>' : ''}`;
    const go = $('#drill-inspect', root);
    if (go) go.onclick = () => navigate('inspect');
  }

  function history(runs) {
    $('#drill-history', root).innerHTML = runs.length ? `<table><thead><tr><th>When</th><th>Drill</th><th class="r">RTPs</th><th>Result</th><th class="r">Checks</th><th></th></tr></thead><tbody>
      ${runs.map((r) => `<tr><td class="small">${dateTime(r.startedAt)}</td><td>${esc(r.title)}</td><td class="r">${n(r.rtps)}</td>
        <td>${pill(r.status === 'passed' ? 'pass' : 'fail', r.status)}</td><td class="r">${r.checks - r.failures} of ${r.checks}</td>
        <td><button class="btn small" type="button" data-show="${esc(r.id)}">Show</button></td></tr>`).join('')}</tbody></table>`
      : '<p class="empty">No drills run yet.</p>';
    for (const b of root.querySelectorAll('[data-show]')) b.onclick = async () => show(await api(`/api/drills/${b.dataset.show}`));
  }

  await poll();
  return poll;
}
