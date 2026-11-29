// Architecture: the system, one RTP's journey, the state machine and the ingest job, as Mermaid diagrams.
import { renderDiagram } from './mermaid.mjs';

const SYSTEM = `flowchart TB
  subgraph Creditor["Creditor side"]
    C1["pain.013 files"]
    C2["pain.014 Status Reports"]
  end
  subgraph FileAct["FileAct directory drop"]
    IN[("inbox")]
    PROC[("archive/PROCESSING")]
    OUT[("outbox/pain014")]
  end
  subgraph Service["RTP service (Spring Boot)"]
    POLL["FileActPoller"]
    ING["IngestService<br/>precheck + Spring Batch job"]
    DEC["DecisionService<br/>rules in order"]
    PAY["PaymentService<br/>Pain001Planner / Writer"]
    OBX["OutboxPublisher<br/>at least once"]
    LIS["Pain002Listener<br/>L1 / L2 dead letters"]
    OUTC["OutcomeService<br/>resolver + classifier"]
    SC["StatusChanger<br/>TransitionTable, SLA deadline"]
    REC["ReconciliationService"]
    REP["DeltaReporter"]
    SWP["TimeoutSweeper"]
  end
  DB[("Database<br/>rtp, status_history, outbox,<br/>payment_outcome, batch tables")]
  subgraph MQ["MQ (IBM MQ / local broker)"]
    Q1[["RTP.PAIN001.OUT"]]
    Q2[["RTP.PAIN002.IN"]]
    DLQ[["DLQ.L1 / DLQ.L2"]]
  end
  PA["Payment App<br/>(another team; simulated here)"]

  C1 --> IN --> POLL -->|claim| PROC
  POLL --> ING --> SC
  ING -->|file loaded| DEC --> SC
  DEC -->|RTPs decided| PAY --> SC
  PAY -->|same transaction| DB
  OBX -->|pain.001| Q1 --> PA
  PA -->|pain.002| Q2 --> LIS --> OUTC --> SC
  LIS -.-> DLQ
  OUTC -->|applied| REC
  SWP --> SC
  REP -->|pain.014 via outbox| OBX
  OBX -->|pain.014| OUT --> C2
  SC --> DB
  REC --> DB
  REP --> DB`;

const SEQUENCE = `sequenceDiagram
  autonumber
  participant Cr as Creditor
  participant FA as FileAct inbox
  participant Svc as RTP service
  participant DB as Database
  participant MQ as MQ
  participant PA as Payment App
  Cr->>FA: pain.013 file (up to 10,000 RTPs)
  FA->>Svc: poller claims the file
  Svc->>Svc: precheck: XSD, control totals, duplicates
  Svc->>DB: load RTPs in chunks of 500 (RECEIVED)
  Svc->>DB: Decision: RTP_ACCEPTED or RTP_REJECTED
  Svc->>DB: pain.001 rows + IN_PAIN001 + outbox row (one transaction)
  Svc->>MQ: outbox publisher sends pain.001
  MQ->>PA: pain.001
  PA->>MQ: pain.002 ACTC
  MQ->>Svc: listener applies it (PAYMENT_ACCEPTED_TECH)
  PA->>MQ: pain.002 ACSC or RJCT
  MQ->>Svc: listener applies it (SETTLED / PAYMENT_REJECTED)
  Svc->>DB: reconcile the file
  Svc->>DB: delta reporter: pain.014 + last_reported_status + outbox
  Svc->>FA: pain.014 Status Report
  FA->>Cr: ACCP, then ACSC / RJCT`;

const STATES = `stateDiagram-v2
  [*] --> RECEIVED: loaded
  RECEIVED --> VALIDATION_FAILED: field rules
  RECEIVED --> RTP_ACCEPTED: Decision
  RECEIVED --> RTP_REJECTED: Decision
  RTP_ACCEPTED --> IN_PAIN001: pain.001 built
  IN_PAIN001 --> PAYMENT_ACCEPTED_TECH: ACTC
  IN_PAIN001 --> SETTLED: ACSC
  IN_PAIN001 --> PAYMENT_REJECTED: RJCT
  PAYMENT_ACCEPTED_TECH --> SETTLED: ACSC
  PAYMENT_ACCEPTED_TECH --> PAYMENT_REJECTED: RJCT
  RTP_ACCEPTED --> TIMED_OUT: SLA
  IN_PAIN001 --> TIMED_OUT: SLA
  PAYMENT_ACCEPTED_TECH --> TIMED_OUT: SLA
  TIMED_OUT --> IN_PAIN001: late pain.001 build
  TIMED_OUT --> PAYMENT_ACCEPTED_TECH: late ACTC
  TIMED_OUT --> SETTLED: late ACSC
  TIMED_OUT --> PAYMENT_REJECTED: late RJCT
  VALIDATION_FAILED --> [*]
  RTP_REJECTED --> [*]
  SETTLED --> [*]
  PAYMENT_REJECTED --> [*]`;

const BATCH = `flowchart TB
  A["IngestService.ingest(file)"] --> B{"fingerprint known?"}
  B -- "complete" --> D1["REJECTED_DUPLICATE<br/>(or archived if recovered)"]
  B -- "incomplete" --> R["resume: recover a dead execution"]
  B -- "new" --> P["Pain013Precheck<br/>streaming XSD + control totals"]
  R --> J
  P -- "fatal" --> D2["REJECTED_SCHEMA"]
  P -- "totals wrong" --> D3["REJECTED_CONTROL_TOTALS<br/>group-level pain.014"]
  P -- "ok" --> J["Spring Batch: pain013IngestJob"]
  subgraph Step["loadRtpsStep, chunks of 500, one transaction each"]
    RD["Pain013Reader<br/>StAX + JAXB fragments, restartable"] --> PR["RtpCandidateProcessor<br/>field rules, our InstrId"] --> WR["RtpWriter<br/>batch insert + history"]
  end
  J --> Step --> OK["ACCEPTED, InboundFileLoaded event"] --> DEC["Decisions"]`;

export async function renderArchitecture(root) {
  root.innerHTML = `
    <div class="section-head"><h2>Architecture</h2></div>
    <p class="lede">How the pieces fit: the system, the life of one RTP, the state machine every status change goes through, and the batch job that loads files.</p>
    <div class="panel"><header><h3>The system</h3></header><div id="arch-system"></div></div>
    <div class="panel"><header><h3>One RTP, start to finish</h3></header><div id="arch-seq"></div></div>
      <div class="panel"><header><h3>The state machine</h3><span class="muted small">TransitionTable: anything not drawn here is refused</span></header><div id="arch-states"></div></div>
    <div class="panel"><header><h3>Loading a file</h3><span class="muted small">IngestService and the Spring Batch job (ADR-0007)</span></header><div id="arch-batch"></div></div>`;
  await Promise.all([
    renderDiagram(root.querySelector('#arch-system'), SYSTEM),
    renderDiagram(root.querySelector('#arch-seq'), SEQUENCE),
    renderDiagram(root.querySelector('#arch-states'), STATES),
    renderDiagram(root.querySelector('#arch-batch'), BATCH),
  ]);
}
