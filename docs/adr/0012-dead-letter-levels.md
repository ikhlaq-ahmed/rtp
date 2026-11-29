# Two dead-letter levels: L1 for exhausted retries, L2 for terminal messages

Plan rule 10 says retry, then L1 DLQ; terminal, then L2 DLQ plus an exception case; no silent drops. Applied to inbound pain.002:

- **Transient failure** (database down, a concurrent status change): the transacted JMS session rolls back and the broker redelivers. On delivery number `rtp.outcome.max-deliveries` (5), `Pain002Listener` moves the message, intact, to `RTP.PAIN002.DLQ.L1` with `rtpDeadLetterReason`, `rtpDeliveryCount` and `rtpOriginalJmsMessageId`. L1 messages are safe to replay once the cause is fixed, because processing is idempotent on MsgId. The forward joins the listener's local transaction, so the forward and the consume commit together.
- **Terminal** (not a pain.002, an impossible transition, a non-text body): `OutcomeService` consumes the message and opens a TERMINAL_ERROR case, and a copy goes to `RTP.PAIN002.DLQ.L2` for investigation. Replaying it would fail the same way.
- **An UNMATCHED pain.002** (its OrgnlMsgId isn't ours) is stored with its payload and opens an exception case. It is not dead-lettered: it was processed.

We count deliveries ourselves (JMSXDeliveryCount) instead of relying on the broker's backout queue, so the behaviour is the same on embedded Artemis and IBM MQ. On MQ, set the queue's BOTHRESH above `max-deliveries`, or leave it unset.

Outbound, the outbox is the dead-letter store: a row the publisher gave up on keeps its payload, gets `failed_at`, and opens a TERMINAL_ERROR case (ADR-0009). Copying it to a queue on the broker that just refused it would not help. Inbound files that can't be processed are archived under `archive/REJECTED_*` with their exception case. An accepted RTP that can't be written into a valid pain.001 is held (`rtp.payment_hold`) with a case, so it no longer blocks the others.
