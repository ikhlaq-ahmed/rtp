// What the dashboard explains: the steps of the flow, the requirements, and the known issues.
// Kept in one place so the route map, the "How it works" tab and the scenarios stay consistent.

export const STEPS = [
  {
    id: 'inbox', short: 'FileAct in', who: 'creditor', name: 'Inbound file',
    text: 'A creditor sends a FileAct file of up to about 10,000 pain.013 requests, in one or more Documents. The service fingerprints it (SHA-256) so a byte-identical resend is caught, and every Document MsgId is checked per sender so a repeated Document is caught too. Duplicates get an exception case and no Status Report (ADR-0008).',
    watch: 'Files received, and how many were rejected as duplicates or schema-invalid.',
  },
  {
    id: 'ingest', short: 'Ingest', who: 'service', name: 'Validate and load',
    text: 'Two passes (ADR-0007). A read-only precheck streams the file once: XSD validation per Document, control totals (NbOfTxs, CtrlSum). A mismatch rejects the whole file. Then a Spring Batch job loads RTPs 500 at a time, restartable after a crash. A transaction that fails its own field rules becomes VALIDATION_FAILED without affecting the others. Each RTP gets our own InstrId; the creditor’s EndToEndId passes through unchanged.',
    watch: 'RTPs loaded; Validation Failures with FF01 / AM03 / AM12.',
  },
  {
    id: 'decision', short: 'Decision', who: 'service', name: 'Accept or reject',
    text: 'Pluggable rules in a fixed order; the first rejection wins: expiry (AEXR), execution date and cut-off (DT01), debtor account (AC01 / AC04 / AC06), creditor account (AC03), amount limit (AM02), creditor blocklist (MS03), duplicate active RTP (AM05). The Decision only changes the status; reporting happens later, in one place (ADR-0001).',
    watch: 'RTP_ACCEPTED against RTP_REJECTED, and the reason codes.',
  },
  {
    id: 'pain001', short: 'pain.001 out', who: 'service', name: 'Payments to the Payment App',
    text: 'Accepted RTPs are grouped by debtor account, execution date, service level and local instrument, at most 1,000 per file, never two identical EndToEndIds in one PmtInf (ADR-0003). In one database transaction: the pain.001 rows, the links, IN_PAIN001 and the outbox row. The outbox publisher then sends it to MQ at least once (ADR-0009). A Payment the pain.001 XSD refuses is held so it cannot block the others.',
    watch: 'pain.001 files, outbox backlog, held Payments.',
  },
  {
    id: 'payapp', short: 'Payment App', who: 'simulated here', name: 'Execution, outside the service',
    text: 'Another team’s system executes the Payments and answers with pain.002, our only evidence of a Payment Outcome. Here it is simulated: you choose how it answers, how fast, whether it misbehaves, or whether it goes silent.',
    watch: 'pain.001 waiting for an answer in the simulator.',
  },
  {
    id: 'pain002', short: 'pain.002 in', who: 'Payment App', name: 'Payment Outcomes',
    text: 'Statuses at group, PmtInf and transaction level; the nearest level wins and PART passes nothing down (ADR-0010). Matched on our InstrId, or on PmtInfId + EndToEndId. Deduped on MsgId. A late or repeated answer is stale (SUPERSEDED), a contradiction of a final status is a conflict with an exception case (ADR-0004). A Payment without an answer times out after its SLA, and still recovers if the answer comes late (ADR-0002). Messages that keep failing go to the L1 dead-letter queue, messages that can never work to L2 (ADR-0012).',
    watch: 'SETTLED, PAYMENT_REJECTED, TIMED_OUT; pain.002 results; dead letters.',
  },
  {
    id: 'reconcile', short: 'Reconcile', who: 'service', name: 'Per-file reconciliation',
    text: 'For every file: received = validation failed + rejected + settled + payment rejected + pending, in counts and in amounts against CtrlSum. Runs after every pain.002 and on a schedule. A file that does not balance gets one RECONCILIATION_BREAK case, closed automatically when it balances again.',
    watch: 'Files fully reconciled; files that do not balance.',
  },
  {
    id: 'pain014', short: 'Status Report', who: 'to the creditor', name: 'pain.014 back over FileAct',
    text: 'Every minute (5 s locally) the delta reporter sends, per Document, one pain.014 with every RTP whose reportable status changed since the last report: ACCP or RJCT for our Decision, ACSC or RJCT for the Payment Outcome (ADR-0011). New MsgId and StsId every time, the creditor’s references unchanged, our InstrId as AcctSvcrRef.',
    watch: 'Status Reports written; changes waiting to be reported.',
  },
];

export const FUNCTIONAL = [
  ['Our own InstrId is the key; EndToEndId passes through unchanged', 'Inspect an RTP: InstrId, EndToEndId, and the pain.001, pain.002 and pain.014 that carry them.', 'happy-path'],
  ['Every Decision rule rejects with its ISO reason; first rejection wins', 'Generated files carry the expected outcome per RTP; the check compares it with the service.', 'decision-rules'],
  ['A bad transaction fails alone; a bad control total rejects the whole file', 'VALIDATION_FAILED per RTP; REJECTED_CONTROL_TOTALS with group-level reports.', 'control-totals'],
  ['Duplicate files and Document MsgIds are refused without a Status Report', 'Resend a generated file, or reuse its MsgId.', 'duplicate-file'],
  ['pain.001 split by debtor, date, service level and instrument; at most 1,000 per file', 'Open a pain.001: PmtInf blocks; INST never mixed with SCT.', 'inst-mix'],
  ['pain.002 inheritance across group, PmtInf and transaction; PART passes nothing down', 'Answer by hand with a mixed outcome, then inspect each RTP.', 'manual'],
  ['A final status is never overwritten; contradictions open an exception case', 'RJCT after ACSC stays SETTLED with a CONFLICTING_OUTCOME case.', 'conflict'],
  ['Timeouts are visible and recoverable', 'Pause the Payment App, wait for TIMED_OUT, resume, watch the late recovery.', 'pause-recover'],
  ['Status Reports are deltas: only what changed, never twice', 'Two pain.014 per Document in the happy path: ACCP, then ACSC; never a repeat.', 'happy-path'],
  ['Every file reconciles in counts and amounts', 'Inspect a file: the equation, live.', 'payment-rejections'],
];

export const NON_FUNCTIONAL = [
  ['Idempotency everywhere', 'File SHA-256, Document MsgId per sender, pain.002 MsgId, guarded report updates. Try the late-and-duplicate scenario.', 'late-and-duplicate'],
  ['Atomicity (outbox pattern)', 'A status change and the message it causes commit together or not at all. Proven by PaymentAtomicityTest; observable as zero outbox rows without a status change.', null],
  ['At-least-once delivery', 'A crash between send and mark sends again; receivers must dedupe on MsgId (ADR-0009).', null],
  ['Bounded memory on 10k files', 'StAX + JAXB fragments, never a whole file in memory. Run 10,000 RTPs in Performance and watch heap.', null],
  ['Pause and resume a load', 'Pause stops Spring Batch at the next chunk boundary and the poller leaves the file alone, even across restarts; Resume restarts the same job instance from its last committed chunk. Try the pause-resume drill in Resilience, or Pause loading on the Live tab.', null],
  ['Crash safety', 'A killed service carries on where it stopped: loads resume from the last committed chunk, undecided RTPs are swept up, unsent messages go out. Run the drills in the Resilience tab; files that were resumed are marked in Inspect with their loading runs.', null],
  ['No silent drops', 'Every refusal ends as a status with a reason, an exception case, or a dead letter.', 'poison'],
  ['Security of XML input', 'No DTDs, no external entities, no entity expansion. Try the hostile files.', 'hostile-xxe'],
  ['Observability', 'Trace id on every log line and MQ message; metrics per state at /actuator/prometheus; this dashboard.', null],
  ['Throughput', 'Measured end to end in Performance: file drop to the last ACSC in the creditor’s inbox.', null],
  ['Database portability', 'Runs on SQL Server, PostgreSQL and MySQL (ADR-0013): one migration folder per database, Java SQL in one dialect, MySQL rewritten on the fly. Switch the local service between them in Control → Connections; the Database tab shows what it is on.', null],
  ['Contention is absorbed, not fatal', 'Deadlocks, lock timeouts and optimistic conflicts end in a retry (redelivery, the next run, the sweeper), never in a lost or doubled RTP. The Database tab lists where they can happen and runs a contention test.', null],
];

/** Defects the workbench exposed in the service, already fixed and covered by a test. */
export const FOUND = [
  { title: 'Three writers could deadlock on the same RTPs', text: 'A pain.002 updated its Payments in PmtInf order, the Status Report writer the same Document in file order, the pain.001 builder in PmtInf order: different lock orders on overlapping rows, a classic deadlock. All multi-row writers of rtp now update in instr_id order (the sort costs well under a millisecond against about 1 ms per row update); the messages keep their own order. Test: LockOrderTest; contention test on PostgreSQL: 0 deadlocks.' },
  { title: 'Pausing a load in the middle of a chunk failed the job', text: 'Spring Batch 6 turns a stop that arrives while a chunk is being processed into "Unable to process chunk": the run ended FAILED instead of STOPPED (the restart was still correct, but a pause must not look like a failure). A pause now only marks the file; a chunk listener stops the job right after the next commit. Found with the pause-resume drill. Test: IngestPauseResumeTest.' },
  { title: 'Counting every RTP every few seconds', text: 'The per-status metrics and the dashboard overview counted the whole rtp table every 2 to 30 seconds: fine at 100,000 RTPs, impossible at 7 million a day. In-progress statuses are now counted with an index seek, final ones kept as running totals fed from status_history (FinishedTally). Tests: FinishedTallyTest.' },
  { title: 'Decisions cost five database round trips per RTP', text: 'Duplicate check, status read, status write, history insert and the Decision details, one RTP at a time. Now per page of 500: one duplicate query, one read, one batched write with status and details together, one batched history insert. 10,000 Decisions: 21 s to 10.6 s in the end-to-end run on PostgreSQL, 7.8 s on their own. Tests: StatusChangerTest, DecisionServiceTest.' },
  { title: 'MySQL paging returned nothing', text: 'MySQL has no OFFSET … FETCH, so statements are rewritten for it. The first rewrite, LIMIT m OFFSET n, swapped the two bound ? values: LIMIT got the offset (0) and every paged list came back empty. Now LIMIT n, m, which keeps their order. Found by running the end-to-end test on the MySQL schema. Tests: SqlDialectTest, MysqlSchemaTest.' },
  { title: 'A file killed mid-ingest never resumed', text: 'A hard kill (kill -9, power loss) leaves the Spring Batch execution marked STARTED, and Spring Batch refuses to restart a running job: the file was retried every poll and never finished. The ingest now recovers the dead execution and resumes from the last committed chunk. Proven by killing the service at 4,000 of 30,000 RTPs: after restart exactly 30,000, none twice. Test: IngestKillRecoveryTest; drill: crash-drill.mjs kill-ingest.' },
  { title: 'A crash after a file was accepted made it a duplicate of itself', text: 'The inbox archived a file only after Decisions and pain.001 building, so a crash in between left it in the inbox; on restart it was ingested again and rejected as a duplicate with a DUPLICATE_FILE case. Files are now claimed into archive/PROCESSING before ingest; a claimed file found after a restart is the service’s own unfinished work and is resumed or simply archived. Tests: DirectoryFileActInboxTest, IngestServiceTest.' },
  { title: 'File details took over 100 seconds with 100,000 RTPs stored', text: 'Two inspection queries used IN (subquery) and OR patterns that became nested scans. Rewritten as joins: 0.5 to 7 seconds. Found when the crash drill’s requests timed out.' },
  { title: 'A dead-letter copy that failed redelivered the message forever', text: 'A pain.002 sent by a non-JMS client (STOMP) carries a destination-type property. Copying it to the L2 queue threw, the JMS session rolled back, and every redelivery opened another TERMINAL_ERROR case: 10 cases for one broken message. Now only valid property names are copied, and a failed L2 copy is logged without redelivery. Tests: DeadLettersTest, Pain002ListenerTest.' },
  { title: 'A missing FileAct inbox failed every poll', text: 'If the inbox directory did not exist yet, the poller threw every 2 seconds. It now creates the directory. Test: DirectoryFileActInboxTest.' },
];

export const ISSUES = [
  { level: 'high', title: 'The migrations have never run on SQL Server', text: 'Tests use H2 in MSSQL mode. The it-real profile exists but has not run against a real server; MSSQL-specific behaviour (locking, OFFSET/FETCH plans, BIT handling) is unverified. PostgreSQL 18 has run end to end locally.' },
  { level: 'medium', title: 'MySQL has not run against a real server', text: 'The MySQL schema and the rewritten SQL pass the end-to-end test on H2 in MySQL mode, which is more forgiving than MySQL 8 (types, strict mode, CHECK constraints). Run it once against a real MySQL before relying on it.' },
  { level: 'medium', title: 'Every migration is written three times', text: 'db/migration (SQL Server), db/postgresql and db/mysql must move together, each with its own next version number (ADR-0013). Forgetting one fails only on that database; the PostgreSQL and MySQL schema tests catch a missing column the code uses.' },
  { level: 'high', title: 'The inspection and ops APIs have no authentication', text: 'They are off by default and on only in the local profile. They expose payment data and run jobs: they need the company’s security before being enabled anywhere real. Same for /exceptions and /files/{id}/reconciliation.' },
  { level: 'high', title: 'One instance only for the scheduled jobs', text: 'Jobs coordinate inside one JVM. Correctness holds with two (optimistic versions, guarded updates), but the outbox can send a message twice and reconciliation can race. Active/active needs row claiming or a lock.' },
  { level: 'medium', title: 'A pain.001 lost on the way is never sent again', text: 'If a message disappears after the outbox marked it published (a broker that loses it), its Payments only time out, and nothing re-sends the pain.001. IBM MQ persists messages, so this needs a broker failure, but there is no automatic resend or replay tool yet. The kill-in-flight drill shows it with the non-persistent local broker.' },
  { level: 'medium', title: 'The local broker cannot be persistent on Java 27', text: 'Artemis 2.57 fails to reload its journal on Java 27 (Netty: “Cannot clean arbitrary ByteBuffer instances”), so the local profile runs it in memory. Production uses IBM MQ; tests are unaffected. Revisit with a newer Artemis or Netty.' },
  { level: 'low', title: 'File details still take 6 to 7 seconds for 30,000-RTP files', text: 'After the query fix, the largest files remain slow on a cold call (status counts and reconciliation over all their RTPs). Fine for support, too slow for a live screen at volume.' },
  { level: 'medium', title: 'Every RTP is updated about 14 times', text: 'Measured on PostgreSQL: 470,000 updates for 34,000 RTPs, only 22% in place. Status changes, the pain.001 link and each Status Report all rewrite the rtp row and most of its 9 indexes. At 7 million RTPs a day that is about 100 million row updates. Decisions now write once per RTP (status and details together); the reporter and the pain.001 builder are next.' },
  { level: 'medium', title: 'Does the Payment App dedupe pain.001 on MsgId?', text: 'Delivery is at least once. If the Payment App does not dedupe, a crash at the wrong moment pays twice. To be confirmed with the Payment App team.' },
  { level: 'medium', title: 'Unlisted Payments under PART are left alone', text: 'They time out instead of being treated as accepted. If the Payment App means “not listed = accepted”, outcomes are lost until someone looks. Try the silence scenario.' },
  { level: 'medium', title: 'ACCP for an accepted RTP, and no ACCP if it settles first', text: 'Is ACCP what SRTP expects for the payer’s acceptance? An RTP that settles before the first report only ever gets ACSC.' },
  { level: 'medium', title: 'Past execution dates depend on the time of day', text: 'Before 15:00 Brussels a past date is moved to today and accepted; after it, DT01. Results of the same file differ by the hour.' },
  { level: 'medium', title: 'TARGET2 calendar for SCT Inst', text: 'The PAYMENT_ACCEPTED_TECH deadline uses business days; SCT Inst runs 24/7 and probably needs a fixed timeout.' },
  { level: 'low', title: 'A schema-invalid EndToEndId comes back truncated', text: 'An EndToEndId longer than 35 characters is stored clipped and reported clipped in pain.014, so the creditor sees a reference it did not send. Visible in the field-validation scenario.' },
  { level: 'low', title: 'Turning Payment Outcome reporting on later reports only new changes', text: 'RTPs settled before the switch are never reported as ACSC unless backfilled.' },
  { level: 'medium', title: 'How long to keep sent messages is not decided', text: 'The outbox now keeps sent messages for 30 days (a placeholder), then moves them to outbox_archive once a day, where nothing deletes them yet. Compliance has to set both periods; status_history, inbound pain.002 payloads and payment_outcome also only grow. Run it now from Control → Scheduled jobs → Tidy the outbox.' },
  { level: 'low', title: 'Held Payments need a database update to release', text: 'There is no API to clear rtp.payment_hold yet.' },
  { level: 'low', title: 'Heap climbs to about 750 MB during a 10,000-RTP run', text: 'It falls back after garbage collection, so nothing is retained, but the JVM needs that headroom at peak (local run, no heap limit set). Set -Xmx explicitly in production and repeat the run with it.' },
  { level: 'low', title: 'One pain.014 per Document can be very large', text: 'A 10,000-change Document produces one 10,000-item report unless rtp.reporting.max-items-per-report is lowered.' },
];
