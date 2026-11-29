// Database: the live schema as an ER diagram, table sizes, the slowest statements, the connection pool, lock
// contention (with the deadlock scenarios this design can meet and a test that provokes them), and Spring Batch.
import { $, api, esc, n, pill, time, toast } from './ui.mjs';
import { renderDiagram } from './mermaid.mjs';

let timer = null;

/** Where this design can deadlock or contend, what protects it, and how it shows up. */
const SCENARIOS = [
  { level: 'low', title: 'pain.002, the pain.001 builder and the Status Report writer on the same RTPs',
    where: 'OutcomeService (up to 1,000 RTPs per pain.002), PaymentService (up to 1,000 per pain.001) and DeltaReporter (a Document’s RTPs) update overlapping rows in one transaction each.',
    risk: 'Taking row locks in different orders would deadlock (it did before: PmtInf order against doc_seq order).',
    guard: 'Fixed: every multi-row writer of rtp now updates in instr_id order, so one waits briefly for the other and none can deadlock. The messages keep their own order. If a deadlock still happened, the database kills one: the pain.002 is redelivered, the report deferred; nothing is lost. Test: LockOrderTest; 0 deadlocks in the contention test on PostgreSQL.',
    see: 'deadlock counter stays at 0' },
  { level: 'low', title: 'Decisions and the Status Report writer',
    where: 'DecisionService changes 500 RTPs per transaction while the reporter clears report_due on the same rows.',
    risk: 'Same lock-order question as above; both now write in instr_id order (StatusChanger.changeAll sorts).',
    guard: 'The reporter clears report_due only if the RTP version is unchanged, and backs off on any database error; the Decision page is retried by the sweeper.',
    see: 'deadlock, report_conflict counters' },
  { level: 'low', title: 'A Payment Outcome racing the SLA sweeper',
    where: 'OutcomeService and TimeoutSweeper both change one RTP.',
    risk: 'Lost update, not a deadlock: one row, one lock.',
    guard: 'Optimistic version check in StatusChanger: the loser gets ConcurrentStatusChangeException. The pain.002 is redelivered; the sweeper skips the RTP.',
    see: 'optimistic counter' },
  { level: 'medium', title: 'Readers blocking writers on SQL Server',
    where: 'Reconciliation and the inspection API count and sum large parts of rtp while pain.002 and Decisions write.',
    risk: 'Under SQL Server’s default READ COMMITTED (locking), long reads take shared locks that block writers and can escalate.',
    guard: 'None in the code. Turn on READ_COMMITTED_SNAPSHOT for the database (PostgreSQL and MySQL InnoDB read from snapshots already).',
    see: 'lock_timeout counter; pool waiting in the pool panel' },
  { level: 'medium', title: 'Lock escalation on a large Status Report',
    where: 'One pain.014 for a 10,000-change Document updates 10,000 rtp rows in one transaction.',
    risk: 'SQL Server escalates past about 5,000 row locks to a table lock, which then blocks ingest and pain.002 on every file.',
    guard: 'rtp.reporting.max-items-per-report splits large reports; set it below 5,000 on SQL Server.',
    see: 'pool waiting; slow UPDATE rtp SET last_reported_status in the statement list' },
  { level: 'low', title: 'Insert hot spot on status_history',
    where: 'Every status change appends a row with an increasing identity key.',
    risk: 'Under heavy parallel load, all inserts hit the last index page (SQL Server PAGELATCH contention).',
    guard: 'Load is mostly serial per job today. If it grows: OPTIMIZE_FOR_SEQUENTIAL_KEY on SQL Server, or a non-sequential key.',
    see: 'avg time of INSERT INTO status_history' },
  { level: 'low', title: 'Two service instances',
    where: 'Scheduled jobs coordinate inside one JVM only.',
    risk: 'Two publishers send the same outbox row twice; two reporters race on report_due.',
    guard: 'Reporter updates are guarded (no double report); sends are at-least-once by design (ADR-0009). Active/active needs row claiming.',
    see: 'report_conflict counter' },
  { level: 'low', title: 'Data reset while jobs run',
    where: 'Control → Delete all data.',
    risk: 'Jobs writing rows while tables are emptied.',
    guard: 'The reset pauses every scheduled job, deletes in batches, then restores them.',
    see: 'jobs return to running in Control' },
];

const KINDS = { deadlock: 'Deadlocks', lock_timeout: 'Lock timeouts', optimistic: 'Optimistic conflicts', report_conflict: 'Reporter conflicts', transient: 'Deferred on DB error' };

export async function renderDatabase(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Database</h2><span class="muted small" id="db-product"></span></div>
    <p class="lede">What the database holds and what it costs: the live schema, table sizes, the statements that take the most time, the connection pool, and lock contention, with the deadlock scenarios this design can meet.</p>
    <div class="grid-2">
      <div class="panel"><header><h3>Connection pool</h3><span class="muted small">live</span></header><div class="stats" id="db-pool"></div></div>
      <div class="panel"><header><h3>Contention since the service started</h3></header><div class="stats" id="db-contention"></div></div>
    </div>
    <div class="panel"><header><h3>Schema</h3>
        <div class="actions"><label class="check" style="margin:0"><input type="checkbox" id="db-all-cols"> All columns</label>
        <label class="check" style="margin:0"><input type="checkbox" id="db-batch"> Spring Batch tables</label></div></header>
      <div id="db-er"></div>
      <details style="margin-top:10px"><summary class="small muted">Tables, sizes and indexes</summary><div id="db-tables" class="wrap-table"></div></details></div>
    <div class="panel"><header><h3>Statements by cost</h3><span class="muted small" id="db-q-since"></span>
        <div class="actions"><select id="db-q-sort"><option value="total">Total time</option><option value="avg">Average time</option><option value="max">Slowest single run</option><option value="count">Most frequent</option></select>
        <button class="btn small" type="button" id="db-q-reset">Start counting again</button></div></header>
      <div id="db-queries" class="wrap-table"></div></div>
    <div class="panel"><header><h3>Deadlocks and contention: where they can happen</h3></header>
      <div id="db-scenarios"></div>
      <div class="panel quiet" style="margin-top:18px"><header><h3>Contention test</h3><span class="muted small">Several files at once, an instant Payment App, and every job fired in parallel, so the same rows are fought over.</span></header>
        <div class="row">
          <label class="field" style="flex:0 1 110px"><span>Files</span><input type="number" id="ct-files" min="1" max="10" value="4"></label>
          <label class="field" style="flex:0 1 140px"><span>RTPs per file</span><input type="number" id="ct-rtps" min="100" max="20000" value="2500"></label>
          <label class="field" style="flex:0 1 120px"><span>Seconds</span><input type="number" id="ct-secs" min="10" max="600" value="60"></label>
          <label class="field" style="flex:0 1 150px"><span>Jobs in parallel</span><input type="number" id="ct-par" min="1" max="16" value="4"></label>
          <button class="btn primary" type="button" id="ct-run">Run contention test</button>
        </div>
        <div id="ct-result"></div></div></div>
    <div class="panel"><header><h3>Spring Batch</h3><span class="muted small">pain013IngestJob runs, newest first; times are the service’s local time. Pause a running load; it stops at the next chunk and resumes from there.</span></header>
      <div id="db-batch-runs" class="wrap-table"></div></div>`;

  $('#db-scenarios', root).innerHTML = SCENARIOS.map((s) => `<div class="issue ${s.level}">
      <h4>${esc(s.title)} <span class="pill ${s.level === 'medium' ? 'wait' : 'neutral'}">${s.level} risk</span></h4>
      <p><strong>Where:</strong> ${esc(s.where)}</p><p><strong>What can happen:</strong> ${esc(s.risk)}</p>
      <p><strong>What protects it:</strong> ${esc(s.guard)}</p><p class="faint small">Shows up as: ${esc(s.see)}</p></div>`).join('');

  const schemaView = async () => {
    try {
      const s = await api('/app/api/db/schema');
      $('#db-product', root).textContent = `${s.database}, schema ${s.schema}`;
      const withBatch = $('#db-batch', root).checked;
      const all = $('#db-all-cols', root).checked;
      const tables = s.tables.filter((t) => withBatch || !t.name.toUpperCase().startsWith('BATCH_'));
      await renderDiagram($('#db-er', root), erSource(tables, all));
      $('#db-tables', root).innerHTML = `<table><thead><tr><th>Table</th><th class="r">Rows</th><th class="r">Columns</th><th>Primary key</th><th>Indexes</th></tr></thead><tbody>
        ${s.tables.map((t) => `<tr><td>${esc(t.name)}</td><td class="r">${n(t.rows)}</td><td class="r">${t.columns.length}</td><td class="small">${esc(t.primaryKey.join(', '))}</td>
          <td class="small">${t.indexes.map((i) => `${esc(i.name)} (${esc(i.columns.join(', '))})${i.unique ? ' unique' : ''}`).join('<br>')}</td></tr>`).join('')}</tbody></table>`;
    } catch (e) {
      $('#db-er', root).innerHTML = `<p class="empty">${esc(e.message)}</p>`;
    }
  };
  $('#db-batch', root).onchange = schemaView;
  $('#db-all-cols', root).onchange = schemaView;

  const queries = async () => {
    const q = await api(`/app/api/db/queries?sort=${$('#db-q-sort', root).value}&limit=40`);
    $('#db-q-since', root).textContent = `since ${time(new Date(q.since).toISOString())}`;
    $('#db-queries', root).innerHTML = q.queries.length ? `<table><thead><tr><th>Statement</th><th class="r">Runs</th><th class="r">Total ms</th><th class="r">Avg ms</th><th class="r">Max ms</th><th class="r">Rows</th><th class="r">Errors</th></tr></thead><tbody>
      ${q.queries.map((r) => `<tr><td><code class="clamp" title="Click to show all">${esc(r.sql)}</code></td><td class="r">${n(r.count)}</td><td class="r">${n(r.totalMs)}</td>
        <td class="r">${r.avgMs}</td><td class="r">${r.maxMs}</td><td class="r">${n(r.rows)}</td><td class="r">${r.errors ? pill('bad', String(r.errors)) : '0'}</td></tr>`).join('')}</tbody></table>`
      : '<p class="empty">No statements recorded yet.</p>';
    for (const c of root.querySelectorAll('#db-queries .clamp')) c.onclick = () => c.classList.toggle('open');
  };
  $('#db-q-sort', root).onchange = queries;
  $('#db-q-reset', root).onclick = async () => { await api('/app/api/db/queries', { method: 'DELETE' }); queries(); };

  const live = async () => {
    try {
      const [p, c] = await Promise.all([api('/app/api/db/pool'), api('/app/api/db/contention')]);
      $('#db-pool', root).innerHTML = [['In use', p.active], ['Idle', p.idle], ['Waiting for a connection', p.waiting], ['Pool size', p.max]]
        .map(([l, v]) => `<div class="stat"><strong>${n(v)}</strong><span>${l}</span></div>`).join('');
      $('#db-contention', root).innerHTML = Object.entries(KINDS).map(([k, l]) => `<div class="stat"><strong>${n(c[k])}</strong><span>${l}</span></div>`).join('');
    } catch { /* service restarting */ }
  };

  const batch = async () => {
    const runs = await api('/app/api/db/batch?limit=25');
    const latest = new Map();   // the newest run of each file is the one Pause / Resume act on
    for (const r of runs) if (r.fileId && !latest.has(r.fileId)) latest.set(r.fileId, r.executionId);
    $('#db-batch-runs', root).innerHTML = runs.length ? `<table><thead><tr><th>Run</th><th>File</th><th>Status</th><th>Started</th><th class="r">Took</th><th class="r">Read</th><th class="r">Written</th><th class="r">Chunks</th><th class="r">Rollbacks</th><th>Progress</th><th></th></tr></thead><tbody>
      ${runs.map((r) => {
        const took = r.startedLocal && (r.endedLocal ?? r.updatedLocal) ? (new Date((r.endedLocal ?? r.updatedLocal).replace(' ', 'T')) - new Date(r.startedLocal.replace(' ', 'T'))) / 1000 : null;
        const kind = r.status === 'COMPLETED' ? 'pass' : r.status === 'FAILED' ? 'fail' : 'pending';
        return `<tr><td>${r.executionId}</td><td>${esc(r.fileId ?? '–')}</td><td>${pill(kind, r.status.toLowerCase())}</td><td class="small">${esc((r.startedLocal ?? '').slice(11, 19))}</td>
          <td class="r">${took == null ? '–' : took.toFixed(1) + ' s'}</td><td class="r">${n(r.readCount)}</td><td class="r">${n(r.writeCount)}</td><td class="r">${n(r.commitCount)}</td>
          <td class="r">${r.rollbackCount ? pill('bad', String(r.rollbackCount)) : '0'}</td>
          <td style="min-width:120px"><div class="bar" title="${n(r.commitCount)} chunks of 500 committed"><span style="width:${Math.min(100, (r.commitCount ?? 0) / Math.max(1, Math.ceil((r.readCount ?? 0) / 500)) * 100)}%"></span></div></td>
          <td>${r.fileId && r.fileStatus === 'RECEIVED' && latest.get(r.fileId) === r.executionId
            ? (r.paused ? `${pill('wait', 'paused')} <button class="btn small" type="button" data-ingest="resume" data-file="${r.fileId}">Resume</button>`
              : ['STARTED', 'STARTING'].includes(r.status) ? `<button class="btn small" type="button" data-ingest="pause" data-file="${r.fileId}">Pause</button>` : '')
            : ''}</td></tr>`;
      }).join('')}</tbody></table>` : '<p class="empty">No batch runs yet.</p>';
  };

  $('#db-batch-runs', root).addEventListener('click', async (e) => {
    const b = e.target.closest('[data-ingest]');
    if (!b) return;
    b.disabled = true;
    try {
      await api(`/app/api/ops/ingest/${b.dataset.file}/${b.dataset.ingest}`, { method: 'POST' });
      toast(b.dataset.ingest === 'pause' ? 'Pausing: the job stops at its next chunk boundary' : 'Resumed: the poller restarts the job from its last committed chunk');
    } catch (err) { toast(err.message); }
    batch();
  });

  $('#ct-run', root).onclick = async () => {
    try {
      await api('/api/contention', { method: 'POST', body: { files: +$('#ct-files', root).value, rtpsPerFile: +$('#ct-rtps', root).value,
        seconds: +$('#ct-secs', root).value, parallel: +$('#ct-par', root).value } });
      toast('Contention test started');
      contentionPoll();
    } catch (e) { toast(e.message); }
  };
  const contentionPoll = async () => {
    const { current } = await api('/api/contention');
    if (!current) return;
    const d = current.delta ?? {};
    $('#ct-result', root).innerHTML = `<p style="margin-top:10px">${pill(current.status === 'completed' ? 'pass' : current.status === 'running' ? 'pending' : 'fail', current.status)}
      ${n(current.jobCalls)} job calls (${n(current.jobErrors)} failed), pool waiting peak ${n(current.poolWaitMax)}, connections in use peak ${n(current.poolActiveMax)}.</p>
      ${current.delta ? `<div class="stats" style="margin-top:8px">${Object.entries(KINDS).map(([k, l]) => `<div class="stat"><strong>${n(d[k])}</strong><span>${l} during the test</span></div>`).join('')}</div>
        <p class="small muted">Every one of these was absorbed: a rolled-back pain.002 is redelivered, a deferred report is retried next run, a skipped timeout is swept later. Check Inspect: no RTP is lost or reported twice.</p>` : ''}
      ${current.error ? `<p class="empty">${esc(current.error)}</p>` : ''}`;
    if (!current.finishedAt) setTimeout(contentionPoll, 2000);
  };

  clearInterval(timer);
  timer = setInterval(() => { if (!root.hidden) { live(); batch(); } }, 2000);
  await Promise.all([live(), schemaView(), queries(), batch(), contentionPoll()]);
  return async () => { live(); queries(); batch(); };
}

/** Mermaid erDiagram from the live schema; by default only key and indexed columns, so it stays readable. */
function erSource(tables, allColumns) {
  const names = new Set(tables.map((t) => t.name.toLowerCase()));
  const lines = ['erDiagram'];
  for (const t of tables) {
    const fkCols = new Set(t.foreignKeys.map((f) => f.column.toLowerCase()));
    const pk = new Set(t.primaryKey.map((c) => c.toLowerCase()));
    const indexed = new Set(t.indexes.flatMap((i) => i.columns.map((c) => c.toLowerCase())));
    const cols = t.columns.filter((c) => allColumns || pk.has(c.name.toLowerCase()) || fkCols.has(c.name.toLowerCase()) || indexed.has(c.name.toLowerCase()));
    lines.push(`  ${ident(t.name)} {`);
    for (const c of cols) {
      const k = c.name.toLowerCase();
      const keys = [pk.has(k) && 'PK', fkCols.has(k) && 'FK'].filter(Boolean).join(',');
      lines.push(`    ${ident(c.type.toLowerCase())} ${ident(c.name)}${keys ? ' ' + keys : ''}`);
    }
    lines.push('  }');
  }
  for (const t of tables) {
    for (const f of t.foreignKeys) {
      if (!names.has(f.refTable.toLowerCase())) continue;
      lines.push(`  ${ident(f.refTable)} ||--o{ ${ident(t.name)} : "${f.column.toLowerCase()}"`);
    }
  }
  return lines.join('\n');
}

const ident = (s) => String(s).replace(/[^A-Za-z0-9_]/g, '_');
