# Phase 0 Plan: Debtor-side Request-to-Pay service

Vocabulary is defined in `GLOSSARY.md`. Key decisions are recorded in `docs/adr/`.

## Settled scope

- **Stack:** Java 27 with Spring Boot 4.2 (changed from 21/3.5 at the start of Phase 1, see ADR-0006), Maven Wrapper, single Maven module, MSSQL with Flyway, IBM MQ over JMS, Spring Batch for ingest.
- **Messages:** pain.013.001.07 in, pain.014.001.07 out, pain.001.001.03 out, pain.002.001.03 in. JAXB classes are generated from the XSDs and never hand-written.
- **Scheme:** EPC SRTP, EUR only.
- **Decision:** automatic, through pluggable rules. The starter rules are:
  - the debtor account exists, is open and is on our book;
  - the amount is within the per-RTP limit;
  - the creditor isn't on a blocklist;
  - there's no duplicate active RTP with the same creditor, EndToEndId and amount.
- **Out of scope for v1:** creditor cancellation (camt.055 / pain.013 cancel), debtor amendment, partial payment, returns and recalls (pacs.004).
- **Transport:** FileAct is a directory drop in and out, behind `FileActInbox` / `FileActOutbox`. The MQ, logging, tracing and config libraries sit behind thin interfaces until the company framework artifacts are known.

## Package structure (`<basepackage>.rtp`)

```
rtp/
├── shared/          ids (InstrId, MsgId, StsId generators), Money, clock, MDC helpers
├── iso/             generated JAXB packages + StAX fragment reader + XML writers
├── lifecycle/       RtpStatus, TransitionTable, StatusChanger (writes status_history)
├── ingest/          FileActInbox, Spring Batch job, file/document dedupe, control totals, validation
├── decision/        DecisionRule SPI, starter rules, DecisionService
├── payment/         pain.001 builder (grouping, split, EndToEndId-per-PmtInf rule), publisher
├── outcome/         pain.002 listener, status-level resolution + inheritance, stale/conflict classifier
├── reporting/       delta reporter → pain.014 → outbox (ADR-0001)
├── reconciliation/  per-file reconciliation, scheduled + post-pain.002 trigger, REST API
├── outbox/          outbox table, publisher (MQ / FileAct), retry, L1/L2 DLQ routing
├── exception/       exception_case, SLA/timeout sweeper
└── infra/           MessageSender, FileActOutbox, TraceContext adapters (company framework later)
```

Packages depend only in the direction of the main flow:

```
ingest → decision → payment → outcome
            ↘          ↘        ↘
             lifecycle ← reporting, reconciliation
```

Only `lifecycle` changes `current_status`.

## State machine (explicit transition table)

| From | Allowed to |
|---|---|
| RECEIVED | VALIDATION_FAILED, RTP_ACCEPTED, RTP_REJECTED |
| RTP_ACCEPTED | IN_PAIN001, TIMED_OUT |
| IN_PAIN001 | PAYMENT_ACCEPTED_TECH, SETTLED, PAYMENT_REJECTED, TIMED_OUT |
| PAYMENT_ACCEPTED_TECH | SETTLED, PAYMENT_REJECTED, TIMED_OUT |
| TIMED_OUT | whatever `timed_out_from` allows, except TIMED_OUT itself (ADR-0002) |
| VALIDATION_FAILED, RTP_REJECTED, SETTLED, PAYMENT_REJECTED | none (final) |

Two notes on the table:
- **IN_PAIN001 → SETTLED or PAYMENT_REJECTED directly** is allowed because a pain.002 with ACSC or RJCT can arrive without an ACTC first.
- **Payment Outcomes pass a classifier first** (ADR-0004). A Stale Outcome is recorded with no transition attempted. A Conflicting Outcome is rejected by the table and opens an exception case. Any other invalid transition throws.

SLA defaults (all configurable):

| Stuck in | Times out after |
|---|---|
| RTP_ACCEPTED | 15 min |
| IN_PAIN001 | 2 h |
| PAYMENT_ACCEPTED_TECH | end of the business day after the execution date |

## Data model (changes from the brief are marked ✚)

| Table | Key points |
|---|---|
| `inbound_file` | sha256 UNIQUE, filename, received_at, status (ACCEPTED / REJECTED_DUPLICATE / REJECTED_CONTROL_TOTALS / REJECTED_SCHEMA), reason |
| ✚ `inbound_document` | one row per pain.013 Document in a file: GrpHdr/MsgId UNIQUE, NbOfTxs, CtrlSum. Dedupe and Orgnl* references live at this level, because one file can hold several Documents |
| `rtp` (was `rtp_transaction`) | instr_id PK; document FK; orgnl PmtInfId and EndToEndId; amount, currency, debtor and creditor fields; ReqdExctnDt, XpryDt; current_status, last_reported_status, ✚ timed_out_from, ✚ status_deadline, ✚ version (optimistic locking); ✚ pain001_msg_id and pmt_inf_id once it's in a Payment |
| `outbound_pain001` | msg_id PK, nb_of_txs, ctrl_sum, created_at |
| ✚ `outbound_pmt_inf` | pmt_inf_id PK, pain001 FK, debtor account, execution date, service level |
| `inbound_pain002` | msg_id UNIQUE (dedupe), orgnl_msg_id, received_at, ✚ result (APPLIED / SUPERSEDED / CONFLICT / UNMATCHED) |
| `outbound_pain014` | msg_id PK, orgnl document FK, created_at |
| ✚ `status_report_item` | pain014 FK, instr_id, sts_id UNIQUE, reported_status, reason code |
| `status_history` | instr_id, from_status, to_status, source_msg_id, at |
| `outbox` | id, destination (MQ queue / FileAct dir), payload, headers (trace context), created_at, published_at, attempts, next_attempt_at |
| `exception_case` | id, instr_id or file_id, type (TIMED_OUT / CONFLICTING_OUTCOME / UNMATCHED_PAIN002 / TERMINAL_ERROR), opened_at, closed_at, detail |

## Reconciliation

For each Inbound File, both counts and amounts must satisfy:

```
received = validation_failed + rtp_rejected + settled + payment_rejected + pending
```

- **Pending** means any non-final state, including TIMED_OUT.
- The amount check uses CtrlSum on the left-hand side and also reports Σ settled separately.
- Rejected files are reported as their own count and don't enter the equation.
- Reconciliation runs on a schedule and after every pain.002 is applied.
- **REST API:**
  - `GET /files/{id}/reconciliation`
  - `GET /exceptions?type=` lists unmatched and timed-out RTPs.

## Phases (stop for review after each one)

| # | Delivers | Tests written first |
|---|---|---|
| 1 | `git init`, Maven Wrapper, JAXB generation, Flyway V1 schema, `lifecycle` (transition table + StatusChanger + history), CLAUDE.md conventions | every allowed and forbidden transition, TIMED_OUT exits, history rows |
| 2 | StAX + JAXB fragment reader (one Document or many), Spring Batch chunk 500, file/document dedupe, control totals, field validation | CtrlSum mismatch, duplicate file, duplicate MsgId, both file layouts |
| 3 | DecisionRule SPI + starter rules + DecisionService (status only, no pain.014) | each rule, expired and past-dated RTPs |
| 4 | pain.001 builder (group by debtor account + date + service level, ≤1000 per file, EndToEndId unique per PmtInf), outbox + MQ publisher | grouping, splitting, duplicate EndToEndId split, outbox atomicity |
| 5 | pain.002 listener: group, PmtInf and transaction levels, inheritance, MsgId dedupe, stale/conflict classifier | group-level RJCT, partial PmtInf reject, duplicate pain.002, ACSC before ACTC, RJCT after ACSC |
| 6 | Reconciliation job + REST API + exception cases + SLA sweeper | reconciliation arithmetic (counts and amounts), timeout and late recovery |
| 7 | Delta reporter (1 min): new MsgId per report, new StsId per item, Orgnl* references preserved, Payment Outcomes behind a configuration flag | only changed rows reported, no double report, configuration flag on and off |
| 8 | Retry → L1 DLQ, terminal → L2 DLQ + exception case, metrics per state, MQ trace headers, `it-real` profile, 10k-RTP load test | end-to-end run with a generated 10k file |

Every phase ends with `./mvnw verify` green, a summary of what changed, and the open questions.

## Open questions (none of them blocks Phase 1)

1. **JDK 21 path:** tell me once it's installed. Phase 1 can't build until then.
2. **XSDs:** do you have the exact SRTP and Payment App XSDs? If not, I'll start from the generic iso20022.org versions (ADR: swap them later).
3. **Base package and groupId:** `com.example.rtp` unless you give me the company's.
4. **To confirm with the scheme:**
   - Does SRTP let Status Reports carry Payment Outcomes?
   - Is RJCT allowed after an accept?
   - Is there a deadline for the first response?

   Both outcome behaviours default to on, behind a configuration flag.
5. **To confirm with the Payment App team:**
   - Do they echo InstrId?
   - Do they accept a future-dated pain.001?
6. **Company framework artifacts:** needed for the adapters in `infra/`, not before Phase 4.
