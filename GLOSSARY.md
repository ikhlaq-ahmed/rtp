# Request-to-Pay (Debtor Side)

We are the debtor's bank. We receive payment requests from creditors, decide on each one, turn the accepted ones into payments through the Payment App, and report every status change back to the creditor.

## Language

### Inbound

**Inbound File**:
One FileAct file received from a creditor's side, holding one or more pain.013 Documents.
_Avoid_: batch, upload, "the file" (ambiguous with outbound pain.001 files)

**Document**:
One pain.013 message inside an Inbound File: a group header (MsgId, NbOfTxs, CtrlSum, initiating party) and its RTPs. A MsgId is unique per initiating party, not globally.
_Avoid_: message, batch, group

**RTP**:
One request from a creditor to be paid, carried as one pain.013 credit transfer transaction and identified by our InstrId.
_Avoid_: transaction, request, payment request

**Creditor**:
The party asking to be paid; the originator of an RTP.
_Avoid_: payee, merchant

**Debtor**:
Our customer, the party the RTP asks to pay.
_Avoid_: payer, account holder

### Deciding

**Decision**:
Our accept or reject of a single RTP, made automatically by bank rules.
_Avoid_: approval, acceptance, "accepted" on its own

**Validation Failure**:
An RTP that is malformed or breaks a field rule, so no Decision is made on it.
_Avoid_: rejection (reserved for a Decision or a Payment Outcome)

### Paying

**Payment**:
The single pain.001 credit transfer we generate for an accepted RTP, with the same amount; an RTP has at most one Payment.
_Avoid_: transaction, instruction

**Payment App**:
The separate system, owned by another team, that executes Payments with the clearing system and reports back.
_Avoid_: payment engine, CSM (the CSM is behind the Payment App)

**Payment Outcome**:
What a pain.002 tells us about a Payment (technically accepted, settled, or rejected); our only evidence of whether money moved.
_Avoid_: payment status, confirmation

**Stale Outcome**:
A Payment Outcome that ranks at or below the Payment's current status (a late ACTC, a repeated ACSC), so it changes nothing.
_Avoid_: duplicate (reserved for the same pain.002 MsgId received twice)

**Conflicting Outcome**:
A Payment Outcome that contradicts a final status already recorded, such as RJCT after ACSC; it needs a human to resolve.
_Avoid_: error, invalid status

### Reporting

**Status Report**:
One pain.014 we send to the creditor, carrying status changes for RTPs since the last report.
_Avoid_: response, delta report, acknowledgement

### Identifiers

**InstrId**:
The identifier we generate for each RTP; unique, and our primary matching key across all messages.
_Avoid_: transaction id, reference

**EndToEndId**:
The creditor's own reference for an RTP, passed through unchanged; not unique.
_Avoid_: using it as a key
