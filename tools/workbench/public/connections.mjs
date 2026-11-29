// Control → Connections: which database and which MQ the local service uses. Settings live in the project's .env;
// they are tested against the service before saving, and take effect when the service restarts.
import { $, api, esc, pill, toast } from './ui.mjs';

const DB_PORTS = { postgresql: 5432, mysql: 3306, sqlserver: 1433 };
const DB_NAMES = { h2: 'H2 (built in, nothing to install)', postgresql: 'PostgreSQL', mysql: 'MySQL 8', sqlserver: 'SQL Server' };

const field = (id, label, value, { type = 'text', placeholder = '', width = '180px', hint = '' } = {}) =>
  `<label class="field" style="flex:1 1 ${width}"><span>${label}</span>
    <input id="${id}" type="${type}" value="${esc(value ?? '')}" placeholder="${esc(placeholder)}" autocomplete="off" spellcheck="false">
    ${hint ? `<small class="faint">${hint}</small>` : ''}</label>`;

const result = (r) => r.ok
  ? `<p class="small">${pill('pass', 'connected')} ${esc(r.product ?? r.provider ?? '')} ${esc(r.note ?? '')}
      ${r.queues ? Object.entries(r.queues).map(([q, s]) => `<br>${esc(q)}: ${s === 'ok' ? 'opened' : esc(s)}`).join('') : ''}</p>`
  : `<p class="small">${pill('fail', 'not connected')} ${esc(r.error ?? '')}
      ${r.queues ? Object.entries(r.queues).map(([q, s]) => `<br>${esc(q)}: ${s === 'ok' ? 'opened' : esc(s)}`).join('') : ''}</p>`;

export async function renderConnections(host) {
  const s = await api('/api/settings');
  const cur = s.current;
  host.innerHTML = `
    <div class="panel"><header><h3>Connections</h3>
        <span class="muted small">Saved in <code>.env</code> (never committed). Applied when the service restarts.</span></header>
      <div class="stats" style="margin-bottom:14px">
        <div class="stat"><strong style="font-size:18px">${esc(cur?.database?.product ?? 'service not answering')}</strong><span>database in use${cur ? `, schema version ${esc(cur.database.schemaVersion ?? '–')}` : ''}</span></div>
        <div class="stat"><strong style="font-size:18px">${esc(cur?.messaging?.transport ?? '–')}</strong><span>messaging in use</span></div>
      </div>

      <h4>Database</h4>
      <div class="row">
        <label class="field" style="flex:1 1 220px"><span>Database</span><select id="db-vendor">
          ${Object.entries(DB_NAMES).map(([k, v]) => `<option value="${k}" ${s.db.vendor === k ? 'selected' : ''}>${v}</option>`).join('')}</select></label>
        ${field('db-host', 'Host', s.db.host, { placeholder: 'localhost' })}
        ${field('db-port', 'Port', s.db.port, { width: '90px' })}
        ${field('db-name', 'Database name', s.db.name, { placeholder: 'rtp' })}
      </div>
      <div class="row">
        ${field('db-user', 'User', s.db.user)}
        ${field('db-password', 'Password', '', { type: 'password', placeholder: s.db.passwordSet ? 'saved (leave empty to keep)' : 'not set' })}
        ${field('db-pool', 'Connection pool size', s.db.poolSize, { width: '120px', placeholder: '10' })}
      </div>
      <p class="small muted" id="db-help"></p>
      <div class="actions" style="margin:8px 0 4px">
        <button class="btn" type="button" id="db-test">Test connection</button>
        <button class="btn primary" type="button" id="db-save">Save</button>
      </div>
      <div id="db-result"></div>

      <h4 style="margin-top:22px">Messaging</h4>
      <div class="row">
        <label class="field" style="flex:1 1 220px"><span>Broker</span><select id="mq-transport">
          <option value="embedded" ${s.mq.transport !== 'ibmmq' ? 'selected' : ''}>Embedded broker (built in)</option>
          <option value="ibmmq" ${s.mq.transport === 'ibmmq' ? 'selected' : ''}>IBM MQ</option></select></label>
        ${field('mq-host', 'Host', s.mq.host, { placeholder: 'localhost' })}
        ${field('mq-port', 'Port', s.mq.port, { width: '90px', placeholder: '1414' })}
        ${field('mq-qmgr', 'Queue manager', s.mq.queueManager, { placeholder: 'QM1' })}
        ${field('mq-channel', 'Channel', s.mq.channel, { placeholder: 'DEV.APP.SVRCONN' })}
      </div>
      <div class="row ibm">
        ${field('mq-user', 'User', s.mq.user, { placeholder: 'app' })}
        ${field('mq-password', 'Password', '', { type: 'password', placeholder: s.mq.passwordSet ? 'saved (leave empty to keep)' : 'not set' })}
        ${field('mq-cipher', 'TLS cipher suite', s.mq.cipherSuite, { width: '240px', placeholder: 'none (plain TCP)' })}
      </div>
      <div class="row">
        ${field('mq-q1', 'pain.001 queue (to the Payment App)', s.mq.pain001Queue, { placeholder: 'RTP.PAIN001.OUT', width: '220px' })}
        ${field('mq-q2', 'pain.002 queue (from the Payment App)', s.mq.pain002Queue, { placeholder: 'RTP.PAIN002.IN', width: '220px' })}
        ${field('mq-dlq1', 'Dead letters, replayable', s.mq.dlqL1, { placeholder: 'RTP.PAIN002.DLQ.L1', width: '200px' })}
        ${field('mq-dlq2', 'Dead letters, terminal', s.mq.dlqL2, { placeholder: 'RTP.PAIN002.DLQ.L2', width: '200px' })}
      </div>
      <p class="small muted" id="mq-help"></p>
      <div class="actions" style="margin:8px 0 4px">
        <button class="btn" type="button" id="mq-test">Test connection</button>
        <button class="btn primary" type="button" id="mq-save">Save</button>
      </div>
      <div id="mq-result"></div>

      <div class="panel quiet" style="margin-top:20px"><header><h3>Apply</h3></header>
        <p class="small" style="max-width:75ch">Restarts the service so it uses the saved settings. Work in flight is safe: files resume where they stopped,
          the outbox resends, and Payment Outcomes are redelivered. ${s.canRestart ? '' : '<strong>No JDK 27 found: set JAVA_HOME (or RTP_JAVA_HOME in .env) and restart the workbench.</strong>'}</p>
        <div class="actions"><button class="btn primary" type="button" id="conn-restart" ${s.canRestart ? '' : 'disabled'}>Restart the service with the saved settings</button>
          <button class="btn" type="button" id="conn-stop">Stop the service</button></div>
        <div id="conn-restart-result" class="small" style="margin-top:8px"></div></div>
    </div>`;

  const v = (id) => $(`#${id}`, host).value.trim();
  const dbForm = () => ({ vendor: v('db-vendor'), host: v('db-host'), port: v('db-port'), name: v('db-name'), user: v('db-user'),
    password: $('#db-password', host).value, poolSize: v('db-pool') });
  const mqForm = () => ({ transport: v('mq-transport'), host: v('mq-host'), port: v('mq-port'), queueManager: v('mq-qmgr'),
    channel: v('mq-channel'), user: v('mq-user'), password: $('#mq-password', host).value, cipherSuite: v('mq-cipher'),
    pain001Queue: v('mq-q1'), pain002Queue: v('mq-q2'), dlqL1: v('mq-dlq1'), dlqL2: v('mq-dlq2') });

  const dbShape = () => {
    const vendor = v('db-vendor');
    for (const id of ['db-host', 'db-port', 'db-name', 'db-user', 'db-password', 'db-pool']) $(`#${id}`, host).disabled = vendor === 'h2';
    if (vendor !== 'h2' && !v('db-port')) $('#db-port', host).placeholder = String(DB_PORTS[vendor]);
    $('#db-help', host).textContent = {
      h2: 'H2 keeps the data in sim-data/db. Nothing to install; good for trying things out.',
      postgresql: 'The database must exist (CREATE DATABASE rtp;). Flyway creates the tables from db/postgresql on the first start.',
      mysql: 'MySQL 8 or later. The database must exist (CREATE DATABASE rtp CHARACTER SET utf8mb4;). Flyway creates the tables from db/mysql.',
      sqlserver: 'The database must exist. Flyway creates the tables from db/migration. Turn on READ_COMMITTED_SNAPSHOT (see the Database tab).',
    }[vendor];
  };
  const mqShape = () => {
    const ibm = v('mq-transport') === 'ibmmq';
    for (const id of ['mq-host', 'mq-port', 'mq-qmgr', 'mq-channel', 'mq-user', 'mq-password', 'mq-cipher']) $(`#${id}`, host).disabled = !ibm;
    $('#mq-help', host).textContent = ibm
      ? 'The restart adds the IBM MQ client (-Pibmmq). Create the four queues on the queue manager first. The simulated Payment App only speaks to the embedded broker, so with IBM MQ something else has to answer the pain.001.'
      : 'The broker inside the service, with a STOMP port for the simulated Payment App. Queue names apply to both brokers.';
  };
  $('#db-vendor', host).onchange = dbShape;
  $('#mq-transport', host).onchange = mqShape;
  dbShape();
  mqShape();

  const run = async (btn, out, fn) => {
    const b = $(btn, host);
    b.disabled = true;
    $(out, host).innerHTML = '<p class="small muted">Working…</p>';
    try { $(out, host).innerHTML = await fn(); } catch (e) { $(out, host).innerHTML = result({ ok: false, error: e.message }); }
    b.disabled = false;
  };
  $('#db-test', host).onclick = () => run('#db-test', '#db-result', async () => result(await api('/api/settings/db/test', { method: 'POST', body: dbForm() })));
  $('#mq-test', host).onclick = () => run('#mq-test', '#mq-result', async () => result(await api('/api/settings/mq/test', { method: 'POST', body: mqForm() })));
  $('#db-save', host).onclick = () => run('#db-save', '#db-result', async () => {
    await api('/api/settings/db', { method: 'PUT', body: dbForm() });
    $('#db-password', host).value = '';
    toast('Database settings saved');
    return '<p class="small">Saved to .env. Restart the service below to use them.</p>';
  });
  $('#mq-save', host).onclick = () => run('#mq-save', '#mq-result', async () => {
    await api('/api/settings/mq', { method: 'PUT', body: mqForm() });
    $('#mq-password', host).value = '';
    toast('Messaging settings saved');
    return '<p class="small">Saved to .env. Restart the service below to use them.</p>';
  });
  $('#conn-stop', host).onclick = () => run('#conn-stop', '#conn-restart-result', async () => {
    await api('/api/service/stop', { method: 'POST' });
    toast('Stopping the service: start it again from the button at the top');
    return '<p class="small">Stopping. The header shows “Start the service” once it is down.</p>';
  });
  $('#conn-restart', host).onclick = () => run('#conn-restart', '#conn-restart-result', async () => {
    await api('/api/settings/restart', { method: 'POST' });
    toast('Restarting the service: follow it in “What just happened”');
    const started = Date.now();
    while (Date.now() - started < 240000) {
      await new Promise((r) => setTimeout(r, 3000));
      const now = await api('/api/settings').catch(() => null);
      if (now && !now.restarting) {
        renderConnections(host);
        return now.current ? `<p class="small">${pill('pass', 'back')} on ${esc(now.current.database.product)} and ${esc(now.current.messaging.transport)}.</p>`
          : `<p class="small">${pill('fail', 'not back')} See sim-data/logs/service.log.</p>`;
      }
    }
    return `<p class="small">${pill('fail', 'still starting')} See sim-data/logs/service.log.</p>`;
  });
}
