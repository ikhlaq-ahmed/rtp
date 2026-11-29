// How it works: the flow, the requirements and how to see each one, and the known issues.
import { esc } from './ui.mjs';
import { STEPS, FUNCTIONAL, NON_FUNCTIONAL, ISSUES, FOUND } from './explain.mjs';

export function renderExplain(root, { runScenario }) {
  const req = ([title, how, scenario]) => `<div class="req"><h4>${esc(title)}</h4>
    ${scenario ? `<button class="btn small" type="button" data-try="${scenario}">Try it</button>` : '<span></span>'}
    <p>${esc(how)}</p></div>`;
  root.innerHTML = `
    <div class="section-head"><h2>How it works</h2></div>
    <div class="prose" style="margin-bottom:28px">
      <p>We are the debtor’s bank. Creditors send us requests to pay (pain.013) in FileAct files. We decide on each one, turn the accepted ones into payments for the Payment App (pain.001), learn the outcome only from its status reports (pain.002), reconcile every file, and report every change back to the creditor (pain.014).</p>
      <p>Everything the dashboard shows comes from the running service through a read-only inspection API, from MQ, and from the FileAct directories. Nothing is mocked inside the service: the simulator plays the two parties outside it, the creditor and the Payment App.</p>
    </div>

    <div class="panel"><header><h3>The flow</h3></header>
      <ol class="timeline">${STEPS.map((s) => `<li><h4>${esc(s.name)} <span class="faint small">${esc(s.who)}</span></h4><p class="prose" style="font-size:15px">${esc(s.text)}</p></li>`).join('')}</ol>
    </div>

    <div class="grid-2">
      <div class="panel"><header><h3>Functional requirements</h3><span class="muted small">and how to see each one</span></header>${FUNCTIONAL.map(req).join('')}</div>
      <div class="panel"><header><h3>Non-functional requirements</h3></header>${NON_FUNCTIONAL.map(req).join('')}</div>
    </div>

    <div class="panel"><header><h3>Known issues and open questions</h3><span class="muted small">Ordered by risk. The red ones need an answer before production.</span></header>
      ${ISSUES.map((i) => `<div class="issue ${i.level}"><h4>${esc(i.title)} <span class="pill ${i.level === 'high' ? 'bad' : i.level === 'medium' ? 'wait' : 'neutral'}">${esc(i.level)}</span></h4><p>${esc(i.text)}</p></div>`).join('')}
    </div>

    <div class="panel quiet"><header><h3>Found with the workbench, and fixed</h3></header>
      ${FOUND.map((i) => `<div class="issue low"><h4>${esc(i.title)} <span class="pill good">fixed</span></h4><p>${esc(i.text)}</p></div>`).join('')}
    </div>

    <div class="panel quiet"><header><h3>Running it</h3></header>
      <div class="prose" style="font-size:15px">
        <p>Service: <code>./mvnw -Plocal spring-boot:run</code> from the project root (H2 and an embedded broker; data under <code>sim-data/</code>). Workbench: <code>node tools/workbench/server.mjs</code>, then open <code>http://localhost:8090</code>.</p>
        <p>Start empty: stop the service, delete <code>sim-data/</code>, start again. Local SLAs are short on purpose (2 minutes to reach a pain.001, 3 minutes for a first pain.002) so timeouts can be watched.</p>
      </div>
    </div>`;
  for (const b of root.querySelectorAll('[data-try]')) b.onclick = () => runScenario(b.dataset.try);
}
