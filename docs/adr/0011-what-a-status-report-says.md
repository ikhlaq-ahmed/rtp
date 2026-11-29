# A Status Report tells the creditor our Decision and, optionally, the Payment Outcome, never our internal steps

The creditor hears our Decision and, when `rtp.reporting.report-payment-outcomes` is on (the default, until the scheme confirms otherwise), the Payment Outcome:

| RTP status | Reported as |
|---|---|
| RTP_ACCEPTED | ACCP |
| VALIDATION_FAILED | RJCT |
| RTP_REJECTED | RJCT |
| SETTLED | ACSC (with the flag on) |
| PAYMENT_REJECTED | RJCT (with the flag on) |

IN_PAIN001, PAYMENT_ACCEPTED_TECH and TIMED_OUT are our own steps, and they still mean "accepted". `ReportedStatus` is the single definition of this mapping. `rtp.last_reported_status` holds its result, so the delta is between what we would say now and what we last said, not between raw statuses. Because the comparison is with what we would say now, an RTP that moves from RTP_ACCEPTED to IN_PAIN001 between two reporter runs is still reported as accepted. An RTP that reaches SETTLED before its first report goes straight to ACSC. A delta reporter reports the latest state, not every state in between.

References: the creditor's references go back unchanged:
- OrgnlMsgId, OrgnlCreDtTm and OrgnlPmtInfId;
- OrgnlInstrId, if the creditor sent its own;
- OrgnlEndToEndId.

Our InstrId travels as AcctSvcrRef. A PmtInfId that never arrived is reported as NOTPROVIDED, following the EPC convention. A Document rejected as a whole (control totals, ADR-0007) gets one group-level RJCT report with its own reason: AM10 or AM18 for the offender, NARR for the others.

To avoid scanning every RTP each minute, `StatusChanger` sets `rtp.report_due` with every status change. The reporter reads only flagged rows. It clears the flag only if the RTP's version is unchanged, and it advances `last_reported_status` only from the value it read, so a concurrent change stays due and a concurrent reporter can't double-report. A consequence: switching the outcome flag on later reports outcomes only for RTPs that change after the switch.
