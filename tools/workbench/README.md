# RTP workbench

A simulator and dashboard for the RTP service. It generates pain.013 files and drops them in FileAct, plays the Payment App (reads pain.001 from MQ and answers with pain.002 under rules you set), and reads the creditor's pain.014. The dashboard shows and explains every step. No dependencies beyond Node 20 or later.

## Run it

1. Start the workbench from the project root: `node tools/workbench/server.mjs`.
2. Open http://localhost:8090 and click **Start the service** at the top (or run `./mvnw -Plocal spring-boot:run` yourself). The workbench finds a JDK 27 through `JAVA_HOME`, `RTP_JAVA_HOME` in `.env`, or the usual install folders.

Prerequisites, `.env` settings and troubleshooting are in the [project README](../../README.md).

## Tabs

- **Scenarios:** ready-made runs, each tied to a requirement, plus buttons to run a service job now.
- **Generate pain.013:** choose the file's shape and how many RTPs should trip each rule, then drop the file. *Check* compares what each RTP was meant to get with what the service did.
- **Payment App:** how the simulator answers (auto or held for you, delays, settle/reject mix, misbehaviour), manual answers, a free-form pain.002 editor and the dead letters.
- **Live:** one file followed through every stage as it happens, once a second, with a button that drops a file and follows it.
- **Inspect:** files, the reconciliation equation, each RTP's timeline with the message behind every step, exception cases, received pain.002 and the creditor's inbox.
- **Lifecycle:** the journey of one RTP as database work, stage by stage: who runs it, where each transaction begins and ends, every row inserted, updated or deleted, the message it causes, and the critical areas with what protects them. Follows a real RTP (the newest settled one, or any InstrId) and lays its timestamps and values over the stages; a table × stage matrix shows every write at a glance.
- **Reconciliation:** every accepted file with its last saved result (complete, open, unbalanced, open break cases). Pick a file to see its equation, counts and amounts per bucket against what the file declared, with bars, live next to the last saved result. *Reconcile now* reconciles one file and saves it; *Reconcile all open files now* runs the scheduled job.
- **Metrics:** the service's Prometheus metrics over time (RTPs by state, messages per second, connections, contention, heap, CPU, work waiting, open cases), sampled every 5 s by the workbench. No Prometheus server needed.
- **Live** and **Database** also have *Pause loading* / *Resume loading* for a file Spring Batch is still loading.
- **Database:** the live schema as an ER diagram, table sizes and indexes, statements by cost, the connection pool, contention counters, where this design can deadlock, a contention test, and Spring Batch runs.
- **Performance:** end-to-end runs (file drop to the last final pain.014), with charts per stage and the service's heap.
- **Resilience** and **Control:** see below.
- **Architecture:** Mermaid diagrams of the system, one RTP start to finish, the state machine and how a file is loaded. Mermaid comes from a CDN (pinned version); offline, the diagram source is shown.
- **How it works:** the flow, the functional and non-functional requirements with a *Try it* button, and the known issues.

The service's inspection and ops APIs (`/api/**`) are enabled only in the `local` profile. They have no authentication.

## Checks

- **Unit tests:** `node --test tools/workbench/test/workbench.test.mjs`. Name the file: passing the directory does not work on Windows.
- **Screenshots:** `node tools/workbench/scripts/screenshot.mjs sim-data/shots scenarios inspect perf`. Add `--dark`, or `--width=390` for a phone. It uses headless Edge or Chrome through the DevTools protocol.

## Measured locally (H2, embedded broker, one laptop)

| RTPs | Loaded | Decided | Settled | Final pain.014 at creditor |
|---|---|---|---|---|
| 1,000 | 3 s | 3 s | 4 s | 7.5 s |
| 10,000 | 6 s | 19 s | 32 s | 35.5 s |

On the local PostgreSQL 18 instead of H2, 10,000 RTPs took 55 s end to end (loaded 9 s, decided 30 s, settled 50 s): every statement crosses a socket instead of staying in the JVM. After batching the Decisions, the Decision stage took 10.6 s instead of 21 s, and 7.8 s with nothing else running (about 1,300 per second).

Decisions are the slowest step. These are lower bounds for comparing changes, not production capacity.

## Settings

Environment variables: `APP_URL`, `STOMP_HOST`, `STOMP_PORT`, `FILEACT_IN`, `FILEACT_OUT`, `WORKBENCH_PORT`, `WORKBENCH_RUNS`. The defaults match the `local` profile.

Note that the dead-letter panel *consumes* messages from `RTP.PAIN002.DLQ.L1` and `RTP.PAIN002.DLQ.L2` in order to show them. That is fine on the local broker. Never point the workbench at a shared broker.

## Resilience drills

Run them from the **Resilience** tab (http://localhost:8090/#resilience): each drill shows its steps and checks live and is kept in a history. Files a drill interrupted are marked "resumed after interruption" in Inspect, where the file shows its loading runs. Start the workbench with `JAVA_HOME` set, so it can restart the service it kills. From a terminal: `node tools/workbench/scripts/crash-drill.mjs <drill> [--rtps=N]` interrupts the running service and checks that it continues from where it stopped. The kill is a hard stop with no shutdown hooks. The script then restarts the service with the local profile, so `JAVA_HOME` must be set.

| Drill | What it does | Passes when |
|---|---|---|
| `partial-transfer` | Writes half a file as `.part`, then renames the truncated file to `.xml`, then delivers the complete file | The `.part` file is ignored, the truncated file is REJECTED_SCHEMA with no RTPs, and the full file is ACCEPTED (not a duplicate) |
| `pause-resume` | Presses Pause while a large file loads, waits through five polls, presses Resume | The job stops at a chunk boundary (a multiple of 500) as STOPPED, nothing moves while paused, the same job instance finishes from there: every RTP exactly once, runs STOPPED then COMPLETED |
| `kill-ingest` | Kills the service while a large file is half loaded | After restart the file finishes with every RTP exactly once, one registration, no DUPLICATE_FILE case |
| `kill-decisions` | Kills the service right after loading, while Decisions run | The Decision sweeper decides the rest within about 2 minutes |
| `kill-in-flight` | Kills the service while pain.001 and pain.002 are on the queues | Nothing is stuck before the Payment App, and every RTP is in a status. The local broker isn't persistent, so lost messages show up as TIMED_OUT, never vanish |

Results from the last runs: `pause-resume` (30,000 RTPs, PostgreSQL) stopped at 3,000, held through five polls, and finished the remaining 27,000 in the same job instance. `partial-transfer` passed. `kill-ingest` resumed killed loads at 4,000 of 30,000 and 4,000 of 20,000. `kill-in-flight` with 3,000 RTPs ended with 2,500 SETTLED and 500 TIMED_OUT (their pain.001 died with the broker), none lost. `kill-decisions` killed the service with all 10,000 RTPs undecided; the sweeper decided every one within about 2 minutes after the restart.

## Control

The **Control** tab (http://localhost:8090/#control) has four panels:
- **Connections:** which database (H2, PostgreSQL, MySQL, SQL Server) and which broker (embedded or IBM MQ) the service uses, with the queue names. *Test connection* has the service try the settings before you switch (wrong port, missing database, bad password are each explained). *Save* writes `.env`; passwords are written but never shown again. *Restart the service with the saved settings* stops it and starts it again; IBM MQ adds `-Pibmmq`. The simulated Payment App talks STOMP to the embedded broker only, so with IBM MQ something else has to answer the pain.001.
- **Scheduled jobs:** every `@Scheduled` job in the service, with its interval, state, last run, outcome and next run. Each has *Pause*/*Resume* and *Run now*.
- **Steps that run straight away:** two switches, "decide as soon as a file is loaded" and "build pain.001 right after Decisions". Switched off, that work waits for the sweeper or the schedule instead.
- **Data cleanup:** *Delete all data* empties the service's database (schema and Flyway history stay) and the FileAct folders, and clears what the workbench generated, received and sent. Performance and drill history can be kept.

Pausing and switching last until the service restarts. The reset pauses every job while it deletes, in batches of 5,000 (about 65,000 rows in 4 s), then restores them as they were. The service allows it only with `rtp.ops.reset-enabled=true`, which only the local profile sets.
