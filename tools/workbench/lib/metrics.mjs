// Samples the service's /actuator/prometheus every few seconds and keeps the last two hours, so the dashboard can
// draw metrics over time without a Prometheus server. Counters are kept raw; the dashboard turns them into rates.

/** "name{a="b"} 1.0" lines into { 'name{a="b"}': 1 }. */
export function parseAll(text) {
  const out = {};
  for (const line of text.split('\n')) {
    if (!line || line.startsWith('#')) continue;
    const sp = line.lastIndexOf(' ');
    const v = Number(line.slice(sp + 1));
    if (!Number.isNaN(v)) out[line.slice(0, sp)] = v;
  }
  return out;
}

const sum = (all, prefix, filter = () => true) => {
  let s = 0;
  let found = false;
  for (const [k, v] of Object.entries(all)) {
    if ((k === prefix || k.startsWith(prefix + '{')) && filter(k)) {
      s += v;
      found = true;
    }
  }
  return found ? s : null;
};
const label = (k, name) => new RegExp(`${name}="([^"]*)"`).exec(k)?.[1];

/** The handful of series the Metrics tab draws. */
export function select(all) {
  const byStatus = {};
  for (const [k, v] of Object.entries(all)) if (k.startsWith('rtp_rtps{')) byStatus[label(k, 'status')] = v;
  const contention = {};
  for (const [k, v] of Object.entries(all)) if (k.startsWith('rtp_db_contention_total{')) contention[label(k, 'kind')] = v;
  const openCases = {};
  for (const [k, v] of Object.entries(all)) if (k.startsWith('rtp_exception_cases_open{')) openCases[label(k, 'type')] = v;
  return {
    byStatus, contention, openCases,
    pain002: sum(all, 'rtp_pain002_received_total'),
    pain001Sent: sum(all, 'rtp_outbox_published_total', (k) => k.includes('type="PAIN001"')),
    pain014Sent: sum(all, 'rtp_outbox_published_total', (k) => k.includes('type="PAIN014"')),
    reports: sum(all, 'rtp_status_reports_written_total'),
    files: sum(all, 'rtp_files_ingested_total'),
    timeouts: sum(all, 'rtp_sla_timeouts_total'),
    dlq: sum(all, 'rtp_dlq_forwarded_total'),
    outboxPending: sum(all, 'rtp_outbox_pending'),
    reportsDue: sum(all, 'rtp_reports_due'),
    heapMb: (sum(all, 'jvm_memory_used_bytes', (k) => k.includes('area="heap"')) ?? 0) / 1048576,
    heapMaxMb: (sum(all, 'jvm_memory_max_bytes', (k) => k.includes('area="heap"') && !k.endsWith('-1')) ?? 0) / 1048576,
    cpu: sum(all, 'process_cpu_usage'),
    threads: sum(all, 'jvm_threads_live_threads'),
    poolActive: sum(all, 'hikaricp_connections_active'),
    poolIdle: sum(all, 'hikaricp_connections_idle'),
    poolPending: sum(all, 'hikaricp_connections_pending'),
    poolMax: sum(all, 'hikaricp_connections_max'),
    poolAcquireSeconds: sum(all, 'hikaricp_connections_acquire_seconds_sum'),
    poolAcquireCount: sum(all, 'hikaricp_connections_acquire_seconds_count'),
  };
}

export class MetricsSampler {
  constructor(app, { intervalMs = 5000, keepMs = 2 * 3600 * 1000 } = {}) {
    Object.assign(this, { app, intervalMs, keepMs });
    this.samples = [];
    this.lastError = null;
  }

  start() {
    const tick = async () => {
      try {
        const text = await this.app.text('/actuator/prometheus');
        this.samples.push({ t: Date.now(), ...select(parseAll(text)) });
        const cutoff = Date.now() - this.keepMs;
        while (this.samples.length && this.samples[0].t < cutoff) this.samples.shift();
        this.lastError = null;
      } catch (e) {
        this.lastError = e.message;
      }
    };
    tick();
    this.timer = setInterval(tick, this.intervalMs);
    return this;
  }

  since(minutes) {
    const from = Date.now() - minutes * 60000;
    return { intervalMs: this.intervalMs, error: this.lastError, samples: this.samples.filter((s) => s.t >= from) };
  }
}
