# rtp: debtor-side ISO 20022 Request-to-Pay service

The plan and phase checklist are in `docs/plan.md`. Use the vocabulary in `GLOSSARY.md`: RTP, Payment, Decision, Payment Outcome, Status Report. Don't use "transaction" or a bare "accepted". The decisions behind the design are in `docs/adr/`.

## Build

- JDK: `C:\JAVA\jdk-27.0.1.1`. Set `JAVA_HOME` before you build. In Git Bash: `export JAVA_HOME=/c/JAVA/jdk-27.0.1.1`.
- Build with `./mvnw verify`. Maven isn't installed, so use the wrapper.
- Every phase ends with `./mvnw verify` green.

## Conventions

- **Packages** are split by stage under `com.example.rtp`; the layout and allowed dependencies are in `docs/plan.md`. Only `lifecycle.StatusChanger` writes `rtp.current_status`.
- **State machine:** `lifecycle.TransitionTable` is the only definition of legal transitions. `TransitionTableTest` spells out the expected table separately on purpose, so a change has to be made in both places.
- **Transactions:** `StatusChanger.change` requires an existing transaction (`MANDATORY`). The caller opens the transaction and writes its outbox row in that same transaction.
  - **Lock order:** a transaction that updates many `rtp` rows updates them in `instr_id` order, so writers wait for each other instead of deadlocking. That covers pain.002, the reporter, the pain.001 builder and `changeAll`. Messages keep their own order. `LockOrderTest` checks this.
- **ISO 20022 models** are generated from `src/main/resources/xsd/` into `com.example.rtp.iso.pain0xx` and never hand-written. The XSDs are the generic iso20022.org versions for now; swap in the scheme or Payment App versions when they arrive.
- **SQL:** Flyway migrations in `src/main/resources/db/migration/` must be MSSQL syntax that H2 `MODE=MSSQLServer` also accepts (ADR-0005).
  - No named `DEFAULT` constraints.
  - No filtered indexes.
  - No MSSQL-only hints.
- **Other databases (ADR-0013):** PostgreSQL and MySQL have their own folders, `db/postgresql` and `db/mysql`. `SqlDialect` picks the folder from the JDBC URL.
  - Every new migration is written three times, once per folder, each with the next version number in its own folder. `PostgresqlSchemaTest` and `MysqlSchemaTest` run them on H2 in those modes.
  - Java SQL uses one dialect: `OFFSET … FETCH`, `CAST(… AS VARCHAR(n))`, no `TOP`. `ObservedDataSource` rewrites it for MySQL.
  - Flags are 0/1 integers: compare with `= 1` and bind ints, never booleans.
  - Generated keys always name their column.
- **Database insight:** `shared.ObservedDataSource` wraps the pool. It times every statement (`QueryStats`) and counts deadlocks and lock timeouts (`rtp.db.contention`).
  - Optimistic-lock and reporter conflicts are counted where they happen.
  - `inspect.DbInsightController` (`/api/db/*`) serves the schema, statements, pool, contention and Spring Batch runs.
- **Time:** all `DATETIME2` columns hold UTC. Get the time from the injected `java.time.Clock`, never from `now()` calls.
- **RTP creation:** inserting an `rtp` row sets RECEIVED and must be followed by `StatusChanger.recordCreated`, which writes the null → RECEIVED history row. Every later change goes through `StatusChanger.change`, or `changeAll` for a bulk step (one read, one batched optimistic write, one batched history insert; all or nothing).
- **Inbound XML:** parse it only with `shared.SecureXml`, which disables DTDs and external entities. Never DOM-load a file. Stream with StAX, and use JAXB only for fragments (ADR-0007).
- **Ingest** has two passes: `Pain013Precheck` (read-only), then the `pain013IngestJob` batch job. `IngestService` is the only entry point; ADR-0007 and ADR-0008 explain why.
  - **Pause and resume:** `ingest.IngestControl` sets and clears `inbound_file.paused_at` (`POST /api/ops/ingest/{id}/pause|resume`). The poller leaves a paused file in PROCESSING, and resuming restarts the same job instance from its last committed chunk.
  - Stop the job only from `PauseAtChunkBoundary`, after a chunk commits, never with `JobOperator.stop` from another thread: Spring Batch 6 fails a step stopped mid-chunk.
  - `ChunkListener<RtpCandidate, NewRtp>` beans are added to the step automatically.
- **Decision rules** implement `decision.DecisionRule` and are listed in evaluation order in `DecisionConfig`; the first rejection wins. Every reject reason is an ISO external status reason code: AEXR, DT01, AC01/AC04/AC06, AC03, AM02, MS03, AM05.
  - Decisions run a page of 500 at a time. A rule that needs the database or another system loads it for the whole page in `prepare`, never per RTP. `accepted` makes earlier RTPs of the page visible, and `pageDone` clears the page.
- **The app won't start without an `AccountDirectory`.** That's deliberate. Tests and local runs use `rtp.decision.account-directory=stub`.
- **Outbound messages** are sent only via `outbox.OutboxWriter.enqueue`, inside the transaction that changes the status they report, and never directly to MQ (rule 5). `OutboxPublisher` sends them at least once (ADR-0009).
- **pain.001 files** are planned by `payment.Pain001Planner` (pure, unit-tested) and written by `Pain001Writer`. The writer validates against the XSD, so an invalid file fails before anything is committed.
- **Payment Outcomes** come in only through `outcome.OutcomeService.receive`, which `Pain002Listener` calls from the JMS listener.
  - Each pain.002 is applied in a single transaction, deduped on MsgId.
  - Every Payment Outcome passes `OutcomeClassifier` (ADR-0004) before `StatusChanger`.
  - Status inheritance and matching follow `OutcomeResolver` (ADR-0010). It is pure and unit-tested.
  - **Terminal errors** (not a pain.002, an impossible transition) are consumed and get an exception case.
  - **Transient errors** propagate, so the JMS session rolls back and the message is redelivered.
- **SLA deadlines** are written only by `StatusChanger`, together with the status (`SlaPolicy`; business days from `shared.BusinessCalendar`). `exception.TimeoutSweeper` acts on them through `StatusChanger.timeOutIfOverdue`, never through a plain `change`.
- **Exception cases** are opened and closed automatically by the code that knows the cause. Leaving TIMED_OUT closes the RTP's TIMED_OUT case through the `RtpRecoveredFromTimeout` event. A reconciliation that balances again closes its RECONCILIATION_BREAK case. People close cases through `POST /exceptions/{id}/close`.
- **Reconciliation:** the arithmetic is `reconciliation.ReconciliationCalculator` (pure, tested first). `GET /files/{id}/reconciliation` computes live. The job saves a snapshot in `file_reconciliation` and stops looking at a file once it is complete.
- **Status Reports (pain.014)** are written only by `reporting.DeltaReporter` (ADR-0001). What each status is reported as is defined once, in `ReportedStatus` (ADR-0011). Never write `last_reported_status` or `report_due` anywhere else; `StatusChanger` sets `report_due` on every change.
- **Outbox housekeeping:** `outbox.OutboxHousekeeping` runs daily at 02:30 UTC. It moves published rows older than `rtp.housekeeping.outbox-retention` (30 days, a placeholder until compliance decides) to `outbox_archive`, in batches.
  - Unsent rows stay, and so do failed rows, which are the outbound dead letters.
  - Reads of sent messages go through the `outbox_all` view, so archived messages stay visible.
  - Nothing deletes from `outbox_archive` yet. Its retention is still to be decided.
- **Outbox destinations:** `fileact:<channel>` goes to the FileAct directory drop (`rtp.fileact.outbox-dir`); anything else is an MQ queue name (`infra.RoutingMessageSender`).
- **Dead letters** (ADR-0012): `infra.DeadLetters` moves inbound messages to L1 (retries exhausted, replayable) or L2 (terminal, with an exception case). A Payment that fails the pain.001 XSD on its own is held (`rtp.payment_hold`), not retried.
- **Tracing:** entry points open a `shared.Trace` scope. That covers each ingested file, each pain.002 (continued from its `traceparent` property) and each scheduled run (through the scheduler's task decorator). `OutboxWriter` copies the current `traceparent` into every outbound message. Log lines carry traceId, fileId, msgId and instrId (`logging.pattern.correlation`).
- **Metrics:** `observability.StateGauges` publishes per-state gauges, refreshed from the database every 30 s.
  - Never count the whole `rtp` table, which grows by millions a day. In-progress statuses are counted with a status-index seek.
  - Final statuses come from `FinishedTally` (`rtp_tally`), which adds new `status_history` rows after a 2-minute lag. `POST /api/ops/recount-tally` rebuilds it.
  - The inspection overview reads the gauges. Event counters live where the event happens. Keep tag values low-cardinality: statuses, types, levels, never ids.
- **Test suites:**
  - `./mvnw verify` runs the unit and integration tests (Surefire), then `*IT` tests such as the 10k end-to-end run (Failsafe).
  - `./mvnw verify -Pit-real` runs only the tests tagged `it-real` (`src/it-real/java`) against a real MSSQL and IBM MQ, configured through `RTP_IT_*` environment variables.
- **Local runs and the workbench:**
  - `./mvnw -Plocal spring-boot:run` runs the service with an embedded broker. `src/local/` adds a STOMP port (61613), and data lives under `sim-data/`.
  - The database and MQ come from `.env` (gitignored; template `.env.example`), read by `local.LocalDatabase` only when the `local` profile is active. H2 is the default.
  - The workbench's Control tab writes `.env`, tests connections through `inspect.ConnectionController` (`rtp.ops.connection-test-enabled`), and restarts the service.
  - Never read or print the passwords in `.env`.
  - `-Pibmmq` (added by the workbench when `RTP_MQ_TRANSPORT=ibmmq`) brings in the IBM MQ client and `src/ibmmq/` (`IbmMqConfig`, built from `rtp.mq.*`). Production gets its ConnectionFactory from the company framework instead (ADR-0006).
  - `-Plocal` builds into `target/local`, so a running local service and the test suite never share class files.
  - `node tools/workbench/server.mjs` starts the simulator and dashboard on port 8090. It reads the service only through `inspect.InspectController` (`rtp.inspect.enabled`) and runs jobs through `inspect.OpsController` (`rtp.ops.enabled`). Both are off by default and on in the local profile.
  - When a change affects what a step does, update `tools/workbench/public/explain.mjs` too.
  - **Runtime control:** `shared.ScheduleControl` pauses and resumes `@Scheduled` jobs without touching job code. `shared.RuntimeSwitches` gates the event-driven steps: check it next to the `auto` property in any new trigger. `inspect.DataReset` empties the database only when `rtp.ops.reset-enabled=true` (the local profile). New tables must be added to `DataReset.TARGETS`, children before parents.
- **SQL aliases** must not be H2 reserved words: `unknown`, `value`, `year` and the like.
- **Required beans:** a JMS `ConnectionFactory` (IBM MQ in production, embedded Artemis in tests) and `rtp.payment.debtor-agent-bic`. The app doesn't start without both.
- **Scheduling:** every `@Scheduled` job is switched on by `rtp.scheduling.enabled`, and tests turn it off. A test that needs an RTP left undecided sets `rtp.decision.auto=false`. A test that needs one still RTP_ACCEPTED sets `rtp.payment.auto=false`.
- **Tests that depend on the date** pin the `Clock` with `@TestBean`, never the wall clock. Generated EndToEndIds are unique per Document, so the duplicate rule doesn't link unrelated tests.
- **Test properties** go in `src/test/resources/config/application.properties`. That file layers on top of the main `application.properties`; a test `application.properties` would replace it completely.
- **Tests come first** for the state machine, the pain.002 status inheritance and the reconciliation arithmetic.
  - DB tests use `@JdbcTest` with `@AutoConfigureTestDatabase(replace = NONE)`, so they run the real Flyway schema on H2.
  - Build rows with `testsupport.RtpFixtures`.

## Agent skills

### Issue tracker

Issues are tracked as local markdown files under `.scratch/<feature>/`. See `docs/agents/issue-tracker.md`.

### Triage labels

Default vocabulary: needs-triage, needs-info, ready-for-agent, ready-for-human, wontfix. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: one root `GLOSSARY.md` plus `docs/adr/`. See `docs/agents/domain.md`.
