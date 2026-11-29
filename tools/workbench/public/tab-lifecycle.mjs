// Lifecycle: the whole journey of one RTP in terms of database writes. Each stage shows who does it, where its
// transactions begin and end, every row it inserts or updates, what message it causes, and the critical areas:
// what can go wrong there and what protects it. Pick a real RTP to see its own footprint laid over the journey.
import { $, api, esc, n, pill, time, toast } from './ui.mjs';

/**
 * The stages, in order. ops: INSERT / UPDATE / DELETE / SELECT on a table, or FILE / MQ for what leaves the
 * database. rtp: writes to this RTP's own rtp row in the stage (the row is written about 14 times in its life).
 * Kept in step with the code: IngestService, RtpWriter, DecisionService, PaymentService, OutboxPublisher,
 * OutcomeService, TimeoutSweeper, ReconciliationService, DeltaReporter, OutboxHousekeeping.
 */
const STAGES = [
  {
    id: 'claim', title: 'File picked up', who: 'FileActPoller, DirectoryFileActInbox', when: 'every 2 s (10 s in production)',
    txs: [{ label: 'No database: a file move', ops: [['FILE', 'inbox → archive/PROCESSING', 'atomic rename; the file is now ours']] }],
    critical: [
      ['low', 'A file still being written', 'Only *.xml is read; gateways write *.part first. A truncated file fails the XSD as a whole (partial-transfer drill).'],
      ['medium', 'Crash after the claim', 'A file found in PROCESSING after a restart is our own unfinished work: resumed, or archived if it had completed. Never a false duplicate.'],
    ],
  },
  {
    id: 'register', title: 'Registered and deduplicated', who: 'IngestService.register', when: 'per file',
    txs: [{ label: 'One transaction', ops: [
      ['INSERT', 'inbound_file', 'file_name, sha256, received_at, status = RECEIVED'],
      ['INSERT', 'file_fingerprint', 'sha256 (primary key: the dedupe gate)'],
      ['INSERT', 'exception_case', 'DUPLICATE_FILE, only for a byte-identical resend (file REJECTED_DUPLICATE)'],
    ] }],
    critical: [
      ['medium', 'Two deliveries of the same bytes at once', 'The primary key on file_fingerprint lets only one in; the loser catches DuplicateKeyException and registers as the duplicate.'],
      ['low', 'Duplicates get no Status Report', 'A duplicate opens a case instead (ADR-0008), so the creditor is not told twice.'],
    ],
  },
  {
    id: 'precheck', title: 'Prechecked', who: 'Pain013Precheck', when: 'per file, read only',
    txs: [{ label: 'No database writes', ops: [['SELECT', 'inbound_document', 'sender + MsgId already seen? (duplicate Document)']] }],
    critical: [
      ['high', 'Hostile XML', 'DTDs and external entities are refused (SecureXml), the file is streamed, never loaded whole. Try the hostile scenarios.'],
      ['medium', 'Control totals', 'NbOfTxs and CtrlSum are checked against the transactions before anything is stored.'],
    ],
  },
  {
    id: 'documents', title: 'Documents stored', who: 'IngestService.storeDocuments', when: 'per file',
    txs: [{ label: 'One transaction', ops: [
      ['INSERT', 'inbound_document', 'one per GrpHdr: msg_id, initg_pty_key, nb_of_txs, ctrl_sum; unique (sender, MsgId)'],
      ['UPDATE', 'inbound_file', 'status = REJECTED_CONTROL_TOTALS when any Document is off (group_status RJCT, AM10 / NARR)'],
    ] }],
    critical: [['low', 'A whole file rejected for one Document', 'By design: innocent Documents get a group-level NARR pain.014 so the creditor knows why.']],
  },
  {
    id: 'load', title: 'RTPs loaded', who: 'Spring Batch pain013IngestJob: Pain013Reader → RtpCandidateProcessor → RtpWriter', when: 'chunks of 500',
    status: 'RECEIVED', rtp: 1,
    txs: [
      { label: 'One transaction per chunk of 500', ops: [
        ['INSERT', 'rtp', 'batched: our instr_id, all business fields, current_status = RECEIVED, version 0; unique (document, doc_seq)'],
        ['INSERT', 'status_history', 'batched: null → RECEIVED'],
        ['UPDATE', 'rtp', 'only for field-rule failures: → VALIDATION_FAILED (StatusChanger), report_due = 1'],
        ['UPDATE', 'BATCH_STEP_EXECUTION(_CONTEXT)', 'read/write/commit counts and the reader position: the restart point'],
      ] },
      { label: 'Then, one transaction', ops: [['UPDATE', 'inbound_file', 'status = ACCEPTED; InboundFileLoaded event starts Decisions']] },
    ],
    critical: [
      ['high', 'Killed mid-file', 'The chunk in flight rolls back; the restart resumes from the last committed chunk. unique (document, doc_seq) makes a double insert impossible. Kill-ingest drill.'],
      ['medium', 'Paused mid-file', 'Pause stops only after a commit (PauseAtChunkBoundary); the poller leaves the file alone until resumed. Pause-resume drill.'],
      ['low', 'Not visible to Decisions yet', 'Only RTPs of an ACCEPTED file are decided, so a half-loaded file never moves on.'],
    ],
  },
  {
    id: 'decide', title: 'Decided', who: 'DecisionService (rules in DecisionConfig order)', when: 'pages of 500, right after loading',
    status: 'RTP_ACCEPTED or RTP_REJECTED', rtp: 1,
    txs: [{ label: 'One transaction per page of 500', ops: [
      ['SELECT', 'rtp', 'RECEIVED RTPs of the file, in file order; one query for active duplicates of the whole page (AM05)'],
      ['UPDATE', 'rtp', 'batched (StatusChanger.changeAll): current_status, status_deadline, report_due = 1, version + 1, exctn_dt or status_reason_code/text'],
      ['INSERT', 'status_history', 'batched: RECEIVED → RTP_ACCEPTED / RTP_REJECTED'],
    ] }],
    critical: [
      ['medium', 'Optimistic version', 'Every write is WHERE version = :read. If any RTP moved on meanwhile, the whole page rolls back and is retried; nothing is half decided.'],
      ['medium', 'Single instance', 'Decisions are serialised by a JVM lock so AM05 sees every earlier Decision; two instances would need a database lock.'],
      ['low', 'Killed during Decisions', 'Undecided RTPs stay RECEIVED and the sweeper decides them after 2 minutes (kill-decisions drill).'],
    ],
  },
  {
    id: 'pain001', title: 'Built into a pain.001', who: 'PaymentService (Pain001Planner, Pain001Writer)', when: 'after Decisions and every 5 s',
    status: 'IN_PAIN001', rtp: 2,
    txs: [
      { label: 'Before the transaction', ops: [['FILE', 'pain.001 XML', 'written and validated against the XSD first: an invalid file fails before anything is committed']] },
      { label: 'One transaction per pain.001 (up to 1,000 Payments)', ops: [
        ['INSERT', 'outbound_pain001', 'msg_id, nb_of_txs, ctrl_sum'],
        ['INSERT', 'outbound_pmt_inf', 'one per debtor account + date + service level'],
        ['UPDATE', 'rtp', 'pain001_msg_id, pmt_inf_id WHERE pain001_msg_id IS NULL'],
        ['UPDATE', 'rtp', '→ IN_PAIN001 (StatusChanger), new SLA deadline, report_due = 1'],
        ['INSERT', 'status_history', 'RTP_ACCEPTED → IN_PAIN001'],
        ['INSERT', 'outbox', 'PAIN001 for RTP.PAIN001.OUT, with the XML (OutboxWriter, rule 5)'],
      ] },
    ],
    critical: [
      ['high', 'Status and message must commit together', 'The outbox row is in the same transaction as the status change: a crash leaves both or neither, never a status without its message (outbox pattern).'],
      ['medium', 'One bad Payment', 'A Payment that fails the pain.001 XSD on its own is held (rtp.payment_hold) with a case, so it no longer blocks the rest.'],
      ['medium', 'Each RTP written twice here', 'The link and the status change are two UPDATEs of the same row; a candidate for merging, like the Decisions.'],
    ],
  },
  {
    id: 'publish001', title: 'pain.001 sent', who: 'OutboxPublisher', when: 'every second (5 s in production)',
    txs: [{ label: 'Per message', ops: [
      ['MQ', 'RTP.PAIN001.OUT', 'send, with traceparent and message ids as properties'],
      ['UPDATE', 'outbox', 'published_at (or attempts, next_attempt_at; after the last retry failed_at + a TERMINAL_ERROR case)'],
    ] }],
    critical: [
      ['high', 'At least once', 'A crash between the send and the UPDATE sends the message again (ADR-0009). The Payment App must dedupe on MsgId: to be confirmed with that team.'],
      ['medium', 'Lost after sending', 'If the broker loses a sent message, nothing resends it; the Payments time out (kill-in-flight drill). IBM MQ persists messages.'],
    ],
  },
  {
    id: 'pain002', title: 'Payment Outcome received', who: 'Pain002Listener → OutcomeService.receive', when: 'per pain.002, inside the JMS session',
    status: 'PAYMENT_ACCEPTED_TECH, SETTLED or PAYMENT_REJECTED', rtp: 2,
    txs: [
      { label: 'One transaction per pain.002 (with the JMS session)', ops: [
        ['INSERT', 'inbound_pain002', 'msg_id (primary key: dedupe), orgnl_msg_id, payload'],
        ['SELECT', 'rtp', 'the Payments of that pain.001; status inherited group → PmtInf → transaction (ADR-0010)'],
        ['INSERT', 'payment_outcome', 'one per Payment spoken about: level, status, reason, result'],
        ['UPDATE', 'rtp', 'ACTC → PAYMENT_ACCEPTED_TECH, then ACSC → SETTLED or RJCT → PAYMENT_REJECTED (StatusChanger), report_due = 1'],
        ['INSERT', 'status_history', 'one per change'],
        ['UPDATE', 'exception_case', 'a late outcome closes the RTP’s TIMED_OUT case; unmatched or conflicting ones open a case'],
        ['UPDATE', 'inbound_pain002', 'result = APPLIED / SUPERSEDED / CONFLICT / UNMATCHED / NO_CHANGE'],
      ] },
      { label: 'After commit, its own transaction', ops: [['UPDATE', 'file_reconciliation', 'the files of that pain.001 are reconciled again']] },
    ],
    critical: [
      ['medium', 'Lock order with the other writers', 'Up to 1,000 RTPs updated in one transaction while the reporter and the pain.001 builder may update the same rows. All of them update in instr_id order, so they wait for each other instead of deadlocking (LockOrderTest). If the database still killed one, the pain.002 would roll back and be redelivered.'],
      ['medium', 'Transient or terminal', 'A database error rolls the JMS session back (redelivery, then L1 dead letter after 5 tries); an impossible transition is consumed with a case and an L2 copy (ADR-0012).'],
      ['medium', 'Stale and conflicting outcomes', 'ACTC after ACSC is ignored as stale; a contradiction (RJCT after ACSC) is kept with a CONFLICT case, never applied (ADR-0004).'],
    ],
  },
  {
    id: 'timeout', title: 'Timed out (only if late)', who: 'TimeoutSweeper', when: 'every 10 s (1 min in production)',
    status: 'TIMED_OUT (not final)', rtp: 1, optional: true,
    txs: [{ label: 'One transaction per RTP', ops: [
      ['SELECT', 'rtp', 'status IN (RTP_ACCEPTED, IN_PAIN001, PAYMENT_ACCEPTED_TECH) AND status_deadline < now (index ix_rtp_status_deadline)'],
      ['UPDATE', 'rtp', '→ TIMED_OUT, timed_out_from (StatusChanger.timeOutIfOverdue), report_due = 1'],
      ['INSERT', 'status_history', '… → TIMED_OUT, source SLA'],
      ['INSERT', 'exception_case', 'TIMED_OUT'],
    ] }],
    critical: [
      ['low', 'Racing a late outcome', 'Sweeper and pain.002 change the same row: the optimistic version lets one win; the other is retried or skipped. A late outcome still applies (ADR-0002) and closes the case.'],
    ],
  },
  {
    id: 'reconcile', title: 'File reconciled', who: 'ReconciliationService', when: 'after outcomes, every 15 s, or by hand',
    txs: [{ label: 'One transaction per file', ops: [
      ['SELECT', 'rtp', 'count and sum per final bucket for the file'],
      ['INSERT/UPDATE', 'file_reconciliation', 'the snapshot; complete = 1 takes the file off the list'],
      ['INSERT/UPDATE', 'exception_case', 'RECONCILIATION_BREAK opened when unbalanced, closed when it balances again'],
    ] }],
    critical: [['medium', 'Readers block writers on SQL Server', 'Counting a large file under locking READ COMMITTED can block pain.002 updates: turn on READ_COMMITTED_SNAPSHOT.']],
  },
  {
    id: 'report', title: 'Reported to the creditor', who: 'DeltaReporter', when: 'every 5 s (1 min in production), per Document',
    rtp: 2,
    txs: [{ label: 'One transaction per Document page', ops: [
      ['SELECT', 'rtp', 'report_due = 1 for the Document (index ix_rtp_report_due)'],
      ['INSERT', 'outbound_pain014', 'one Status Report per Document per run'],
      ['INSERT', 'status_report_item', 'one per RTP whose reported code changed (ACCP, then ACSC / RJCT)'],
      ['UPDATE', 'rtp', 'last_reported_status, report_due = CASE WHEN version = :read THEN 0 ELSE 1 END'],
      ['INSERT', 'outbox', 'PAIN014 for fileact:pain014'],
    ] }],
    critical: [
      ['high', 'Lock escalation on large reports', 'One 10,000-item report updates 10,000 rtp rows in one transaction: SQL Server escalates to a table lock. Keep rtp.reporting.max-items-per-report below 5,000 there.'],
      ['medium', 'A change during the report', 'report_due is cleared only if the version is unchanged, so a status change while reporting is reported next run, never lost (ADR-0001).'],
      ['medium', 'The busiest writer', 'Each report clears report_due on every RTP it covers: about one rtp UPDATE per status change.'],
    ],
  },
  {
    id: 'publish014', title: 'pain.014 delivered', who: 'OutboxPublisher → FileActOutbox', when: 'every second',
    txs: [{ label: 'Per message', ops: [
      ['FILE', 'fileact/out/pain014', 'written to the FileAct drop'],
      ['UPDATE', 'outbox', 'published_at'],
    ] }],
    critical: [['medium', 'At least once, again', 'A crash between writing and marking writes the file again; the creditor must dedupe on the pain.014 MsgId.']],
  },
  {
    id: 'afterlife', title: 'Afterwards', who: 'StateGauges / FinishedTally, OutboxHousekeeping', when: 'every 30 s; daily 02:30 UTC',
    txs: [
      { label: 'Metrics refresh', ops: [['UPDATE', 'rtp_tally', 'adds the status_history rows written since the last run (final statuses only)']] },
      { label: 'Housekeeping, batches of 1,000', ops: [
        ['INSERT', 'outbox_archive', 'sent messages older than 30 days'],
        ['DELETE', 'outbox', 'the same rows; unsent and failed rows stay'],
      ] },
    ],
    critical: [['medium', 'What is never deleted', 'rtp, status_history, status_report_item and payment_outcome only grow (millions of rows a day at volume): retention and partitioning are still to decide.']],
  },
];

/** Stages with nothing per RTP to show (file-level or background work): never shown as not reached. */
const UNTRACED = new Set(['claim', 'precheck', 'afterlife']);
const OP_KIND = { INSERT: 'ins', UPDATE: 'upd', DELETE: 'del', SELECT: 'sel', FILE: 'io', MQ: 'io', 'INSERT/UPDATE': 'upd' };
const LEVEL = { high: ['fail', 'high risk'], medium: ['wait', 'medium risk'], low: ['neutral', 'low risk'] };

let followed = null;

export async function renderLifecycle(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Lifecycle</h2></div>
    <p class="lede">The journey of one RTP, written as database work: who does each stage, where each transaction begins and ends,
      every row it inserts or updates, the message it causes, and the critical areas, with what protects them.
      Follow a real RTP to see its own timestamps and values at every stage.</p>
    <div class="row" style="margin-bottom:12px">
      <label class="field" style="flex:1 1 340px"><span>Follow an RTP (our InstrId)</span><input id="lc-id" placeholder="paste an InstrId from Inspect" spellcheck="false"></label>
      <div class="actions" style="align-self:flex-end">
        <button class="btn primary" type="button" id="lc-follow">Follow</button>
        <button class="btn" type="button" id="lc-newest">Follow the newest settled RTP</button>
        <label class="check" style="margin:0 0 0 8px"><input type="checkbox" id="lc-critical"> Critical areas only</label></div>
    </div>
    <div class="stats" id="lc-stats"></div>
    <div id="lc-rtp"></div>
    <ol class="lc" id="lc-stages"></ol>
    <div class="panel"><header><h3>Every table, every stage</h3><span class="muted small">I insert · U update · D delete · S read</span></header>
      <div id="lc-matrix" class="wrap-table"></div></div>`;

  const draw = (fp) => {
    const criticalOnly = $('#lc-critical', root).checked;
    let rtpSoFar = 0;
    $('#lc-stages', root).innerHTML = STAGES.map((s, i) => {
      rtpSoFar += s.rtp ?? 0;
      const mine = fp?.[s.id];
      return `<li class="lc-stage${s.optional ? ' optional' : ''}${fp && !mine && !s.optional && !UNTRACED.has(s.id) ? ' unreached' : ''}">
        <div class="lc-head"><span class="lc-num">${i + 1}</span><div><h3>${esc(s.title)}</h3>
          <p class="small muted">${esc(s.who)} · ${esc(s.when)}</p></div>
          <div class="lc-side">${s.status ? `<span class="small">status → <strong>${esc(s.status)}</strong></span><br>` : ''}
            ${s.rtp ? `<span class="small muted">rtp row writes here: ${s.rtp}, so far: ${rtpSoFar}</span>` : ''}</div></div>
        ${mine ? `<div class="lc-mine">${mine}</div>` : ''}
        ${criticalOnly ? '' : s.txs.map((t) => `<div class="lc-tx"><span class="lc-tx-label">${esc(t.label)}</span>
          ${t.ops.map(([op, table, what]) => `<div class="lc-op"><span class="op ${OP_KIND[op] ?? 'io'}">${esc(op)}</span><code>${esc(table)}</code><span class="small">${esc(what)}</span></div>`).join('')}</div>`).join('')}
        <div class="lc-crit">${s.critical.map(([lvl, title, text]) => `<div class="issue ${lvl === 'high' ? 'high' : lvl}">
          <h4>${esc(title)} ${pill(...LEVEL[lvl])}</h4><p class="small">${esc(text)}</p></div>`).join('')}</div></li>`;
    }).join('');
  };

  // summary: what one RTP costs the database end to end
  const allOps = STAGES.flatMap((s) => s.txs.flatMap((t) => t.ops));
  const tables = new Set(allOps.filter(([op]) => !['FILE', 'MQ'].includes(op)).map(([, t]) => t.split(' ')[0]));
  $('#lc-stats', root).innerHTML = [
    [STAGES.length, 'stages'],
    [tables.size, 'tables written or read'],
    [STAGES.reduce((t, s) => t + (s.rtp ?? 0), 0) + '+', 'writes to the rtp row on the happy path (14 measured, with reports)'],
    [STAGES.reduce((t, s) => t + s.critical.filter((c) => c[0] === 'high').length, 0), 'high-risk areas'],
  ].map(([v, l]) => `<div class="stat"><strong>${v}</strong><span>${l}</span></div>`).join('');

  // the matrix: rows = tables, columns = stages
  const rows = [...tables].sort();
  const cell = (s, table) => {
    const ops = s.txs.flatMap((t) => t.ops).filter(([op, t]) => t.split(' ')[0] === table).map(([op]) => op);
    const letters = [...new Set(ops.flatMap((o) => o === 'INSERT/UPDATE' ? ['I', 'U'] : [o[0]]))];
    return letters.map((l) => `<span class="op ${{ I: 'ins', U: 'upd', D: 'del', S: 'sel' }[l]}">${l}</span>`).join('');
  };
  $('#lc-matrix', root).innerHTML = `<table class="lc-matrix"><thead><tr><th>Table</th>${STAGES.map((s, i) => `<th title="${esc(s.title)}">${i + 1}</th>`).join('')}</tr></thead><tbody>
    ${rows.map((t) => `<tr><td><code>${esc(t)}</code></td>${STAGES.map((s) => `<td>${cell(s, t)}</td>`).join('')}</tr>`).join('')}</tbody></table>
    <p class="small muted">Columns are the stages above: ${STAGES.map((s, i) => `${i + 1} ${esc(s.title.toLowerCase())}`).join(', ')}.</p>`;

  const follow = async (id) => {
    if (!id) return;
    try {
      const fp = await footprint(id);
      followed = id;
      $('#lc-id', root).value = id;
      draw(fp.byStage);
      $('#lc-rtp', root).innerHTML = fp.summary;
    } catch (e) { toast(e.message); }
  };
  $('#lc-follow', root).onclick = () => follow($('#lc-id', root).value.trim());
  $('#lc-id', root).onkeydown = (e) => { if (e.key === 'Enter') follow($('#lc-id', root).value.trim()); };
  $('#lc-newest', root).onclick = async () => {
    const files = await api('/app/api/files?limit=20');
    for (const f of files.filter((x) => x.status === 'ACCEPTED')) {
      const [r] = await api(`/app/api/files/${f.id}/rtps?status=SETTLED&limit=1`);
      if (r) return follow(r.instrId);
    }
    toast('No settled RTP yet: run a scenario first');
  };
  $('#lc-critical', root).onchange = () => (followed ? follow(followed) : draw(null));
  draw(null);
  if (followed) await follow(followed); else await $('#lc-newest', root).onclick().catch(() => {});
  return () => (followed ? follow(followed) : undefined);
}

/** A real RTP's trace: what it did at each stage, with times. */
async function footprint(instrId) {
  const r = await api(`/app/api/rtps/${encodeURIComponent(instrId)}`);
  const file = await api(`/app/api/files/${r.inboundFileId}`);
  const at = (iso) => (iso ? new Date(iso) : null);
  const t0 = at(r.history?.[0]?.changedAt ?? r.createdAt);
  const since = (iso) => (iso && t0 ? `+${((at(iso) - t0) / 1000).toFixed(1)} s` : '');
  const stamp = (iso, text) => `<span class="lc-t">${time(iso)} <span class="muted">${since(iso)}</span></span> ${text}`;
  const to = (status) => r.history.find((h) => h.toStatus === status);
  const by = {};

  by.register = stamp(file.receivedAt, `inbound_file ${file.id} (<code>${esc(file.fileName)}</code>), status now ${esc(file.status)}`);
  by.documents = `inbound_document <code>${esc(r.documentMsgId)}</code>, this RTP is number ${n(r.docSeq + 1)} in it`;
  const rec = to('RECEIVED');
  if (rec) by.load = stamp(rec.changedAt, `rtp row inserted as RECEIVED, ${file.ingestRuns?.length ?? 1} batch run(s): ${(file.ingestRuns ?? []).map((x) => esc(x.status.toLowerCase())).join(' then ')}`);
  const dec = r.history.find((h) => ['RTP_ACCEPTED', 'RTP_REJECTED', 'VALIDATION_FAILED'].includes(h.toStatus));
  if (dec) by.decide = stamp(dec.changedAt, `→ ${esc(dec.toStatus)}${r.statusReasonCode && dec.toStatus !== 'RTP_ACCEPTED' ? ` (${esc(r.statusReasonCode)})` : ''}${r.exctnDt ? `, execution date ${esc(r.exctnDt)}` : ''}`);
  const inp = to('IN_PAIN001');
  if (inp) by.pain001 = stamp(inp.changedAt, `in pain.001 <code>${esc(r.pain001MsgId ?? '')}</code>, PmtInf <code>${esc(r.pmtInfId ?? '')}</code>`);
  const p1 = (file.pain001s ?? []).find((p) => p.msgId === r.pain001MsgId);
  if (p1?.publishedAt) by.publish001 = stamp(p1.publishedAt, `outbox row published after ${n(p1.attempts)} attempt(s)`);
  const outs = r.paymentOutcomes ?? [];
  if (outs.length) {
    by.pain002 = outs.map((o) => stamp(o.receivedAt, `pain.002 <code>${esc(o.pain002MsgId)}</code>: ${esc(o.statusCode ?? '')} at ${esc(o.statusLevel.toLowerCase())} level, ${esc(o.result.toLowerCase())}`)).join('<br>');
  }
  const tout = to('TIMED_OUT');
  if (tout) by.timeout = stamp(tout.changedAt, `→ TIMED_OUT from ${esc(r.timedOutFrom ?? tout.fromStatus)}`);
  if (file.reconciliation) by.reconcile = `file ${file.reconciliation.complete ? 'complete' : 'not complete yet'}: counts ${esc(String(file.reconciliation.countCheck).toLowerCase())}, amounts ${esc(String(file.reconciliation.amountCheck).toLowerCase().replace('_', ' '))}`;
  const items = r.statusReportItems ?? [];
  if (items.length) by.report = items.map((i) => stamp(i.createdAt, `reported <strong>${esc(i.reportedCode ?? i.reportedStatus)}</strong> in pain.014 <code>${esc(i.pain014MsgId)}</code>`)).join('<br>');
  const sent = items.map((i) => (file.statusReports ?? []).find((s) => s.msgId === i.pain014MsgId)).filter((s) => s?.publishedAt);
  if (sent.length) by.publish014 = sent.map((s) => stamp(s.publishedAt, `pain.014 <code>${esc(s.msgId)}</code> delivered (${n(s.nbOfItems)} items)`)).join('<br>');

  const summary = `<div class="panel lc-follow"><header><h3>RTP <code>${esc(r.instrId)}</code></h3>${pill(r.currentStatus)}
      <span class="muted small">EndToEndId ${esc(r.endToEndId ?? '–')}, ${esc(r.amount ?? '')} ${esc(r.currency ?? '')}</span></header>
    <div class="stats">
      <div class="stat"><strong>${n(r.version)}</strong><span>optimistic writes (row version)</span></div>
      <div class="stat"><strong>${n(r.history.length)}</strong><span>status_history rows</span></div>
      <div class="stat"><strong>${n(outs.length)}</strong><span>payment_outcome rows</span></div>
      <div class="stat"><strong>${n(items.length)}</strong><span>status_report_item rows</span></div>
      <div class="stat"><strong>${r.history.length > 1 ? since(r.history.at(-1).changedAt).slice(1) : '–'}</strong><span>from loaded to last change</span></div>
    </div>
    <p class="small muted">Last reported ${esc(r.lastReportedStatus ?? 'nothing yet')}; report_due ${r.reportDue ? 'set (a change waits for the next Status Report)' : 'clear'}.
      Its times are laid over the stages below.</p></div>`;
  return { byStage: by, summary };
}
