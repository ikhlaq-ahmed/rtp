// Control: which database and MQ the service uses, the service's scheduled jobs (pause, resume, run now), the event-driven switches, and data cleanup.
import { $, api, esc, n, pill, time, toast } from './ui.mjs';
import { renderConnections } from './connections.mjs';

/** What each scheduled job does, in the user's words, and the ops job that runs it now. */
const JOBS = {
  'FileActPoller.poll': ['Pick up FileAct files', 'Looks in the inbox for new pain.013 files and loads them.', null],
  'DecisionTriggers.sweep': ['Decision sweeper', 'Decides RTPs that have waited longer than 2 minutes (left over from a restart or a switched-off trigger).', 'decide'],
  'PaymentTriggers.scheduled': ['Build pain.001', 'Turns accepted RTPs into pain.001 files for the Payment App.', 'build-payments'],
  'OutboxPublisher.scheduled': ['Send the outbox', 'Sends queued pain.001 to MQ and pain.014 to FileAct; retries failures with backoff.', 'publish-outbox'],
  'DeltaReporter.scheduled': ['Write Status Reports', 'Sends a pain.014 per Document for every RTP whose reported status changed.', 'report'],
  'TimeoutSweeper.scheduled': ['Time out overdue RTPs', 'Moves RTPs past their SLA deadline to TIMED_OUT and opens a case.', 'sweep-timeouts'],
  'ReconciliationTriggers.scheduled': ['Reconcile open files', 'Re-checks every file that is not complete yet.', 'reconcile'],
  'StateGauges.scheduled': ['Refresh metrics', 'Recounts the per-status gauges shown at /actuator/prometheus.', 'refresh-metrics'],
  'OutboxHousekeeping.scheduled': ['Tidy the outbox', 'Once a day (02:30 UTC): moves messages sent more than 30 days ago to outbox_archive. Unsent and failed messages stay.', 'housekeep-outbox'],
};
const SWITCHES = {
  'decide-on-load': ['Decide as soon as a file is loaded', 'Off: RTPs stay RECEIVED until the Decision sweeper takes them, after 2 minutes.'],
  'build-after-decisions': ['Build pain.001 right after Decisions', 'Off: accepted RTPs wait for the next scheduled build.'],
};

const every = (iso) => {
  const m = /^PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?$/.exec(iso ?? '');
  if (!m) return iso ?? '';
  const [, h, mi, s] = m;
  return [h && `${h} h`, mi && `${mi} min`, s && `${Number(s)} s`].filter(Boolean).join(' ');
};

/** "0 30 2 * * *" (UTC) as "daily 02:30 UTC"; anything else as written. */
const daily = (cron) => {
  const m = /^0 (\d+) (\d+) \* \* \*$/.exec(cron ?? '');
  return m ? `daily ${m[2].padStart(2, '0')}:${m[1].padStart(2, '0')} UTC` : cron;
};

export async function renderControl(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Control</h2></div>
    <p class="lede">Pause and resume what the service does on its own, run any job now, and clear everything out to start again. Changes to jobs and switches last until the service restarts.</p>
    <div id="ctl-connections"></div>
    <div class="panel"><header><h3>Scheduled jobs</h3><div class="actions"><button class="btn small" type="button" id="ctl-refresh">Refresh</button></div></header>
      <div id="ctl-jobs" class="wrap-table"></div></div>
    <div class="panel"><header><h3>Steps that run straight away</h3><span class="muted small">Triggered by an event rather than a schedule.</span></header>
      <div id="ctl-switches"></div></div>
    <div class="panel danger"><header><h3>Data cleanup</h3></header>
      <p class="small" style="max-width:75ch">Deletes every file, RTP, message, Status Report, exception case and batch run in the service’s database, empties the FileAct folders, and clears what the workbench generated and received. The schema, the configuration and the Payment App settings stay. Local service only.</p>
      <label class="check" style="margin-top:12px"><input type="checkbox" id="ctl-keep" checked> Keep performance runs and drill history</label>
      <button class="btn danger-solid" type="button" id="ctl-clean">Delete all data</button>
      <div id="ctl-clean-result" class="small" style="margin-top:10px"></div></div>`;

  $('#ctl-refresh', root).onclick = refresh;
  $('#ctl-clean', root).onclick = async () => {
    const keep = $('#ctl-keep', root).checked;
    if (!confirm(`Delete all data in the local service and the workbench${keep ? '' : ', including the run history'}? This cannot be undone.`)) return;
    const b = $('#ctl-clean', root);
    b.disabled = true;
    b.textContent = 'Deleting…';
    try {
      const r = await api('/api/cleanup', { method: 'POST', body: { keepHistory: keep } });
      $('#ctl-clean-result', root).innerHTML = `${pill('pass', 'done')} Deleted ${n(r.rows)} database rows in ${n(r.millis)} ms and ${n(r.files)} files${keep ? '' : `, and ${n(r.runs)} saved runs`}.
        <span class="faint">${Object.entries(r.deleted).filter(([, c]) => c).map(([t, c]) => `${esc(t)} ${n(c)}`).join(', ') || 'The database was already empty.'}</span>`;
      toast('All data deleted');
    } catch (e) {
      $('#ctl-clean-result', root).innerHTML = `${pill('fail', 'failed')} ${esc(e.message)}`;
    } finally {
      b.disabled = false;
      b.textContent = 'Delete all data';
    }
  };

  async function refresh() {
    let s;
    try {
      s = await api('/app/api/ops/schedules');
    } catch (e) {
      $('#ctl-jobs', root).innerHTML = `<p class="empty">${esc(e.message)}</p>`;
      return;
    }
    $('#ctl-jobs', root).innerHTML = s.jobs.length ? `<table><thead><tr><th>Job</th><th>Every</th><th>State</th><th>Last run</th><th>Next run</th><th></th></tr></thead><tbody>
      ${s.jobs.map((j) => {
        const [name, what, runNow] = JOBS[j.id] ?? [j.id, '', null];
        return `<tr><td><strong>${esc(name)}</strong><br><span class="small muted">${esc(what)}</span><br><span class="faint small">${esc(j.id)}</span></td>
          <td>${esc(j.cron ? daily(j.cron) : every(j.interval))}</td>
          <td>${j.enabled ? pill('good', 'running') : pill('wait', 'paused')}</td>
          <td class="small">${j.lastRun ? `${time(j.lastRun)} ${pill(j.lastStatus === 'SUCCESS' ? 'good' : j.lastStatus === 'ERROR' ? 'bad' : 'neutral', (j.lastStatus ?? '').toLowerCase())}` : '–'}
            ${j.lastError ? `<br><span class="clamp faint" title="${esc(j.lastError)}">${esc(j.lastError)}</span>` : ''}</td>
          <td class="small">${j.nextRun ? time(j.nextRun) : '–'}</td>
          <td style="white-space:nowrap"><button class="btn small" type="button" data-toggle="${esc(j.id)}" data-on="${j.enabled}" aria-pressed="${j.enabled}">${j.enabled ? 'Pause' : 'Resume'}</button>
            ${runNow ? `<button class="btn small" type="button" data-run="${runNow}">Run now</button>` : ''}</td></tr>`;
      }).join('')}</tbody></table>`
      : '<p class="empty">No scheduled jobs: the service runs with rtp.scheduling.enabled=false.</p>';
    $('#ctl-switches', root).innerHTML = Object.entries(SWITCHES).map(([id, [name, off]]) => {
      const on = s.switches[id] !== false;
      return `<div class="req"><h4>${esc(name)}</h4>
        <button class="btn small" type="button" data-switch="${id}" data-on="${on}" aria-pressed="${on}">${on ? 'Switch off' : 'Switch on'}</button>
        <p>${on ? pill('good', 'on') : pill('wait', 'off')} ${esc(off)}</p></div>`;
    }).join('');

    for (const b of root.querySelectorAll('[data-toggle]')) {
      b.onclick = async () => {
        try {
          await api(`/app/api/ops/schedules/${encodeURIComponent(b.dataset.toggle)}`, { method: 'PUT', body: { enabled: b.dataset.on !== 'true' } });
          toast(`${JOBS[b.dataset.toggle]?.[0] ?? b.dataset.toggle} ${b.dataset.on === 'true' ? 'paused' : 'resumed'}`);
          refresh();
        } catch (e) { toast(e.message); }
      };
    }
    for (const b of root.querySelectorAll('[data-switch]')) {
      b.onclick = async () => {
        try {
          await api(`/app/api/ops/switches/${b.dataset.switch}`, { method: 'PUT', body: { enabled: b.dataset.on !== 'true' } });
          toast(`${SWITCHES[b.dataset.switch][0]}: ${b.dataset.on === 'true' ? 'off' : 'on'}`);
          refresh();
        } catch (e) { toast(e.message); }
      };
    }
    for (const b of root.querySelectorAll('[data-run]')) {
      b.onclick = async () => {
        try {
          const r = await api(`/app/api/ops/${b.dataset.run}`, { method: 'POST' });
          toast(`Done: result ${r.result} in ${r.millis} ms`);
          refresh();
        } catch (e) { toast(e.message); }
      };
    }
    for (const c of root.querySelectorAll('.clamp')) c.onclick = () => c.classList.toggle('open');
  }

  await refresh();
  renderConnections($('#ctl-connections', root)).catch((e) => { $('#ctl-connections', root).innerHTML = `<p class="empty">${esc(e.message)}</p>`; });
  return refresh;
}
