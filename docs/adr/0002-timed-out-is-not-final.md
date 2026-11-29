# TIMED_OUT is not a final state

An RTP that sits in a non-final state past its SLA moves to TIMED_OUT and an exception case is opened. TIMED_OUT is still not final: pain.002 is our only evidence of a Payment Outcome, so a late pain.002 can still move the RTP to SETTLED or PAYMENT_REJECTED. Making TIMED_OUT final would mean discarding real evidence that money moved. Reconciliation counts TIMED_OUT RTPs as pending.

**How it works (Phase 6).** `StatusChanger` stores each status's SLA deadline (`SlaPolicy`) in the same write as the status itself. `TimeoutSweeper` times out RTPs past their deadline, one transaction each, and opens a TIMED_OUT exception case for each one. Recovery works in two ways:
- An RTP that timed out from RTP_ACCEPTED is still picked up by the pain.001 builder.
- A Payment that timed out later in its lifecycle still accepts a late pain.002.

Either way, leaving TIMED_OUT closes the case in the same transaction, with the resolution recorded.
