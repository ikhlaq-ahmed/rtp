// Scenarios: ready-made runs, each tied to a requirement. Jobs and schedules are in the Control tab.
import { $, api, esc, toast } from './ui.mjs';

export async function renderScenarios(root, { onRan }) {
  const scenarios = await api('/api/scenarios');
  const groups = [...new Set(scenarios.map((s) => s.group))];
  root.innerHTML = `
    <div class="section-head"><h2>Scenarios</h2></div>
    <p class="lede">Each scenario sets up the simulated Payment App, generates the pain.013 it needs, drops it in the FileAct inbox, and tells you what to look for. Follow it on the route above and in Inspect.</p>
    <div id="scenario-running"></div>
    <div class="scenarios">
      ${groups.map((g) => `<h3 class="group-title">${esc(g)}</h3>` + scenarios.filter((s) => s.group === g).map((s) => `
        <div class="scenario">
          <h4>${esc(s.title)}</h4>
          <button class="btn small primary" type="button" data-run="${s.id}">Run</button>
          <p>${esc(s.requirement)}</p>
          <p class="look">Look for: ${esc(s.lookFor)}</p>
        </div>`).join('')).join('')}
    </div>
    <p class="small muted" style="margin-top:28px">To run a job now, pause what the service does on its own, or start again from empty data, use <a href="#control">Control</a>.</p>`;

  for (const b of root.querySelectorAll('[data-run]')) {
    b.onclick = async () => {
      const s = scenarios.find((x) => x.id === b.dataset.run);
      b.disabled = true;
      try {
        const r = await api(`/api/scenarios/${s.id}`, { method: 'POST' });
        $('#scenario-running').innerHTML = `<div class="panel"><header><h3>Running: ${esc(s.title)}</h3></header>
          <p>${esc(s.lookFor)}</p><p class="muted small" style="margin-top:6px">Dropped ${r.dropped.map(esc).join(', ')}. Check it in Generate pain.013 once the service has processed it.</p></div>`;
        toast(`Started ${s.title}`);
        onRan?.();
      } catch (e) {
        toast(e.message);
      } finally {
        b.disabled = false;
      }
    };
  }
}
