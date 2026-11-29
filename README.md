# RTP: debtor-side ISO 20022 Request-to-Pay service

The service receives pain.013 Requests to Pay from creditors over FileAct and decides each one. It sends the accepted ones to the Payment App as pain.001 over MQ, and applies the Payment App's pain.002 Payment Outcomes. It reconciles every file and reports back to the creditor with pain.014 Status Reports.

It comes with a **workbench**, a simulator and dashboard. The workbench generates pain.013 files and plays the Payment App. It shows every step, the database and the metrics, and runs scenarios, performance tests and resilience drills.

| | |
|---|---|
| Service | Java 27, Spring Boot 4.2, Spring Batch 6.1, Flyway, JMS |
| Databases | SQL Server (production target), PostgreSQL, MySQL; H2 for tests and local runs |
| Messaging | IBM MQ in production; an embedded Artemis broker for tests and local runs |
| Workbench | Node.js, no dependencies to install |

## Prerequisites

| What | Version | Needed for |
|---|---|---|
| **JDK 27** | 27 (built with 27.0.1.1) | The service. Set `JAVA_HOME`, or let the workbench find it (see below). |
| **Node.js** | 20 or later (tested with 24) | The workbench and dashboard |
| Internet, first run | | The Maven wrapper downloads Maven and the dependencies once. The dashboard loads fonts and Mermaid from public CDNs, and shows plain text when offline. |
| Memory | about 2 GB free | The service runs with `-Xmx512m`; Maven and the dashboard need the rest |
| Free ports | 8080, 8090, 61613 | Service, dashboard, local broker (STOMP for the simulated Payment App) |

Optional:
- **PostgreSQL** (tested with 18), **MySQL 8** or **SQL Server**, instead of the built-in H2. Create an empty database called `rtp`; the service creates the tables itself.
- **An IBM MQ queue manager** (9.x), instead of the built-in broker.
- **Microsoft Edge or Google Chrome**, only for the screenshot script.

Maven and Docker aren't needed: use the wrapper `./mvnw`, which brings its own Maven.

## Quick start: from the dashboard

```bash
node tools/workbench/server.mjs
```

Open **http://localhost:8090** and click **Start the service** at the top. The first start compiles the service and takes a few minutes; later starts take under a minute. Follow it under *What just happened*. Then open **Scenarios** and press **Run** on *Happy path*.

The workbench needs a JDK 27 to start the service. It uses the first one it finds:
1. `JAVA_HOME`, if it points to a JDK 27;
2. `RTP_JAVA_HOME` in `.env`;
3. a JDK 27 in the usual folders (`C:\JAVA`, `C:\Program Files\Java`, `C:\Program Files\Eclipse Adoptium`, `/usr/lib/jvm`, `/Library/Java/JavaVirtualMachines`, SDKMAN).

If it finds none, the button is disabled and its tooltip says why.

## Quick start: from a terminal

Two terminals, from the project root.

```bash
# 1. the service (H2 database and the built-in broker unless .env says otherwise)
export JAVA_HOME=/path/to/jdk-27          # Windows Git Bash: export JAVA_HOME=/c/JAVA/jdk-27.0.1.1
./mvnw -Plocal spring-boot:run

# 2. the workbench and dashboard
node tools/workbench/server.mjs           # then open http://localhost:8090
```

PowerShell:

```powershell
$env:JAVA_HOME = 'C:\JAVA\jdk-27.0.1.1'
.\mvnw.cmd -Plocal spring-boot:run
node tools\workbench\server.mjs
```

Stop the service with Ctrl+C in its terminal, or from **Control → Connections → Stop the service**.

## Configuration

### `.env`: database, MQ and JDK for local runs

Copy the template and fill it in, or use **Control → Connections** in the dashboard, which writes this file, tests the connection and restarts the service.

```bash
cp .env.example .env
```

| Key | Meaning |
|---|---|
| `RTP_DB_VENDOR` | `h2` (default, nothing to install), `postgresql`, `mysql` or `sqlserver` |
| `RTP_DB_HOST`, `RTP_DB_PORT`, `RTP_DB_NAME` | Where the database is; the port defaults to the vendor's (5432, 3306, 1433) |
| `RTP_DB_USER`, `RTP_DB_PASSWORD` | Credentials |
| `RTP_DB_POOL_SIZE` | Connection pool size (default 10) |
| `RTP_MQ_TRANSPORT` | `embedded` (default) or `ibmmq`. `ibmmq` starts the service with `-Pibmmq`. The simulated Payment App needs the embedded broker. |
| `RTP_MQ_HOST`, `RTP_MQ_PORT`, `RTP_MQ_QUEUE_MANAGER`, `RTP_MQ_CHANNEL` | IBM MQ connection |
| `RTP_MQ_USER`, `RTP_MQ_PASSWORD`, `RTP_MQ_CIPHER_SUITE` | IBM MQ credentials and TLS |
| `RTP_MQ_PAIN001_QUEUE`, `RTP_MQ_PAIN002_QUEUE`, `RTP_MQ_DLQ_L1`, `RTP_MQ_DLQ_L2` | Queue names, for either broker |
| `RTP_JAVA_HOME` | The JDK 27 the dashboard uses to start the service, if `JAVA_HOME` isn't set. Use forward slashes, also on Windows: `C:/JAVA/jdk-27.0.1.1`. |

`.env` holds passwords and is ignored by git; never commit it. Environment variables with the same names override the file.

Example for a local PostgreSQL:

```bash
psql -U postgres -c "CREATE DATABASE rtp"
# .env
RTP_DB_VENDOR=postgresql
RTP_DB_HOST=localhost
RTP_DB_PORT=5432
RTP_DB_NAME=rtp
RTP_DB_USER=postgres
RTP_DB_PASSWORD=...
```

### PostgreSQL and IBM MQ in Docker (optional)

`docker-compose.yml` starts PostgreSQL 18 and IBM MQ 9.4 for developers (queue manager `QM1`). The queues and the `app` user's rights come from `docker/mq/20-rtp.mqsc`. Both read their credentials from `.env`.

```bash
docker compose up -d          # needs RTP_DB_PASSWORD and RTP_MQ_PASSWORD in .env
docker compose down           # stop; add -v to delete their data
```

Then set the following in `.env` and restart the service:
- `RTP_DB_VENDOR=postgresql` and `RTP_DB_PORT=5432`. The container uses host port 5432, so stop a locally installed PostgreSQL first.
- `RTP_MQ_TRANSPORT=ibmmq`, `RTP_MQ_USER=app`, `RTP_MQ_CHANNEL=DEV.APP.SVRCONN`.

The MQ web console is at https://localhost:9443/ibmmq/console (user `admin`). The simulated Payment App only talks to the built-in broker, so with IBM MQ something else has to answer the pain.001. The developer edition of IBM MQ is free for development only.

### Workbench environment variables

All optional; the defaults match the local profile.

| Variable | Default |
|---|---|
| `WORKBENCH_PORT` | `8090` |
| `APP_URL` | `http://localhost:8080` |
| `STOMP_HOST`, `STOMP_PORT` | `127.0.0.1`, `61613` |
| `FILEACT_IN`, `FILEACT_OUT`, `FILEACT_ARCHIVE` | folders under `sim-data/fileact/` |
| `WORKBENCH_RUNS` | `tools/workbench/runs/` (performance and drill history) |
| `JAVA_HOME` | see *Quick start: from the dashboard* |

### Production

Production uses the default profile, not `local`:
- `spring.datasource.*` for SQL Server, PostgreSQL or MySQL. Flyway picks the matching scripts from the JDBC URL (ADR-0013).
- A JMS `ConnectionFactory` for IBM MQ, from the company framework (ADR-0006).
- `rtp.payment.debtor-agent-bic`.
- An `AccountDirectory` implementation.

The inspection and operations APIs the dashboard uses (`rtp.inspect.enabled`, `rtp.ops.*`) are off by default and have no authentication. Keep them off outside local runs. All settings are in `src/main/resources/application.properties`.

## Build and test

```bash
./mvnw verify                         # unit and integration tests, then the 10,000-RTP end-to-end test
./mvnw verify -Pit-real               # against a real database and IBM MQ (variables below)
node --test tools/workbench/test/workbench.test.mjs
```

`-Pit-real` reads these variables:
- `RTP_IT_DB_URL`, `RTP_IT_DB_USER`, `RTP_IT_DB_PASSWORD`;
- `RTP_IT_MQ_HOST`, `RTP_IT_MQ_PORT`, `RTP_IT_MQ_QMGR`, `RTP_IT_MQ_CHANNEL`, `RTP_IT_MQ_USER`, `RTP_IT_MQ_PASSWORD`;
- `RTP_IT_PAIN001_QUEUE`, `RTP_IT_PAIN002_QUEUE`, `RTP_IT_DLQ_L1`, `RTP_IT_DLQ_L2`, `RTP_IT_RTPS`.

Maven profiles:

| Profile | What it adds |
|---|---|
| `local` | H2, the embedded broker with STOMP, the `.env` settings, and the inspection and ops APIs. Builds into `target/local`, so a running local service never shares class files with the tests. |
| `ibmmq` | The IBM MQ client and a connection factory built from `rtp.mq.*`, for local runs against a real queue manager |
| `it-real` | The real-infrastructure tests in `src/it-real` |

## Where things are

| Path | What |
|---|---|
| `src/main/java/com/example/rtp` | The service, one package per stage: ingest, decision, payment, outbox, outcome, reconciliation, reporting, lifecycle, exception |
| `src/main/resources/db/` | Flyway scripts: `migration` (SQL Server and H2), `postgresql`, `mysql` |
| `src/main/resources/xsd/` | ISO 20022 schemas; the Java models are generated from them |
| `tools/workbench/` | Simulator and dashboard ([its README](tools/workbench/README.md)) |
| `docs/plan.md`, `docs/adr/`, `GLOSSARY.md` | The plan, the design decisions, the vocabulary |
| `sim-data/` | Local runs only, ignored by git: database, FileAct folders, logs |

Local logs:
- `sim-data/logs/service.log`, the service;
- `sim-data/logs/app.log`, Maven's output when the dashboard starts the service;
- `sim-data/logs/workbench.log`, if you redirect the workbench there.

To start from empty data, use **Control → Data cleanup** in the dashboard, or stop the service and delete `sim-data/`.

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| **Start the service** is disabled | No JDK 27 found. Set `JAVA_HOME` or `RTP_JAVA_HOME` in `.env`, then restart the workbench. |
| The first start takes minutes | Maven is downloading and compiling. Later starts take under a minute. |
| `Port 8080 was already in use` | A service is already running. Stop it (Control, or its terminal), or set `server.port`. |
| `database "rtp" does not exist` | Create the empty database first. **Control → Connections → Test connection** shows this before you switch. |
| Payments TIMED_OUT after a restart | The local broker doesn't keep messages across a restart (Artemis on Java 27), so in-flight Payments time out after the local 3-minute SLA. IBM MQ keeps them. |
| The dashboard shows "service down" | Start it with the button, or look in `sim-data/logs/service.log` and `app.log`. |
| The machine runs low on memory | Close other Java processes. The service needs about 1 GB, and Maven another 500 MB while it starts. |

## Licence

[MIT](LICENSE). Copyright (c) 2026 Ikhlaq Ahmed. Dependencies keep their own licences. The IBM MQ client is IBM's and is only used by the optional `ibmmq` and `it-real` profiles.
