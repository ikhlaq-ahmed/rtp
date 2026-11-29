# pain.002 statuses inherit from the nearest level; PART passes nothing down; matching never guesses

A pain.002 can report status at group, PmtInf and transaction level. Each Payment takes its status from the nearest level that carries one: TxSts, then PmtInfSts, then GrpSts. PART at any level means "see below", so it passes nothing down. A Payment under a PART level that isn't listed keeps its current status, and the SLA sweeper eventually times it out. We don't read "not listed under PART" as an implicit acceptance: the Payment App only says that in prose, and pain.002 is our only evidence of money moving.

A transaction entry is matched to a Payment by OrgnlInstrId, which is our InstrId. If that is absent, we match on OrgnlPmtInfId plus OrgnlEndToEndId, which is unique within a PmtInf (ADR-0003). An entry is unmatched if any reference it carries disagrees with what we sent in that pain.001:
- an unknown InstrId;
- an InstrId sent in a different PmtInf;
- an InstrId with someone else's EndToEndId.

Unmatched entries are stored and summarised in one UNMATCHED_PAIN002 exception case per message. The rest of the message is still applied. Guessing a match would risk settling the wrong RTP.

ISO codes map onto the lifecycle as follows. RCVD and PDNG are recorded as NO_CHANGE.

| ISO codes | Status |
|---|---|
| ACTC, ACCP, ACSP, ACWC | PAYMENT_ACCEPTED_TECH |
| ACSC | SETTLED |
| RJCT | PAYMENT_REJECTED |
