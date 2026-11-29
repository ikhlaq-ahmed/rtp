// Ready-made scenarios. Each one names the requirement it exercises and what to look for afterwards.
// generate: pain.013 options (lib/pain013.mjs) | policy: Payment App policy (lib/paymentApp.mjs)
// then: an extra step the workbench performs after the first file was processed.

const calm = { duplicatePct: 0, lateActcPct: 0, conflictPct: 0, unmatchedPct: 0, unknownOrgnlPct: 0, invalidXmlPct: 0 };
const settleAll = { mode: 'auto', paused: false, delayMs: 300, actcFirst: true, finalDelayMs: 1500, settlePct: 100, rejectPct: 0, echoInstrId: true, chaos: calm };

export const SCENARIOS = [
  {
    id: 'happy-path', group: 'Functional', title: 'Happy path',
    requirement: 'Every accepted RTP becomes a Payment, settles, and is reported twice: ACCP, then ACSC.',
    generate: { rtpsPerDocument: 20 }, policy: settleAll,
    lookFor: 'All 20 RTPs SETTLED; one pain.001; one ACTC and one ACSC pain.002; two pain.014 for the Document; the file reconciles.',
  },
  {
    id: 'decision-rules', group: 'Functional', title: 'Every Decision rule',
    requirement: 'Each rule rejects with its own ISO reason code, the first rejection wins, the rest are accepted.',
    generate: { rtpsPerDocument: 60, mix: { expired: 8, pastExecution: 8, unknownDebtor: 8, closedDebtor: 8, blockedDebtor: 8, noCreditorIban: 8, overLimit: 8, blockedCreditor: 8, duplicateE2e: 4 } },
    policy: settleAll,
    lookFor: 'The expectation check in Inspect: every row matches (DT01 depends on the 15:00 Brussels cut-off).',
  },
  {
    id: 'field-validation', group: 'Functional', title: 'Field validation at ingest',
    requirement: 'A bad transaction fails alone (VALIDATION_FAILED) without rejecting its file.',
    generate: { rtpsPerDocument: 20, mix: { schemaError: 10, wrongCurrency: 10, badDecimals: 10 } }, policy: settleAll,
    lookFor: 'FF01, AM03 and AM12 reported as RJCT; the others go on to settle. Note the truncated EndToEndId on the FF01 row.',
  },
  {
    id: 'control-totals', group: 'Functional', title: 'Control totals mismatch',
    requirement: 'A CtrlSum that does not match rejects the whole file; innocent Documents are rejected with NARR.',
    generate: { documentsPerFile: 2, rtpsPerDocument: 5, controlTotals: 'ctrlsum' }, policy: settleAll,
    lookFor: 'File REJECTED_CONTROL_TOTALS, no RTPs, two group-level pain.014: AM10 and NARR.',
  },
  {
    id: 'duplicate-file', group: 'Functional', title: 'Duplicate file and duplicate MsgId',
    requirement: 'A repeated file or Document MsgId is rejected, opens an exception case, and gets no Status Report.',
    generate: { rtpsPerDocument: 5 }, policy: settleAll, then: ['resend-identical', 'resend-same-msgid'],
    lookFor: 'Two REJECTED_DUPLICATE files with DUPLICATE_FILE cases; only the original gets pain.014.',
  },
  {
    id: 'payment-rejections', group: 'Payment Outcomes', title: 'Payment App rejects some',
    requirement: 'A RJCT from the Payment App is final and is reported with its reason.',
    generate: { rtpsPerDocument: 30 }, policy: { ...settleAll, settlePct: 70, rejectPct: 30 },
    lookFor: 'About 30 % PAYMENT_REJECTED with AM04 / AC04 / AC06 / MS03, reported as RJCT; the file reconciles.',
  },
  {
    id: 'pause-recover', group: 'Payment Outcomes', title: 'Payment App down, then back',
    requirement: 'Payments without an answer time out after the SLA (3 min locally) and recover when the answer comes late.',
    generate: { rtpsPerDocument: 10 }, policy: { ...settleAll, paused: true },
    lookFor: 'After 3 minutes: TIMED_OUT and TIMED_OUT cases. Resume the Payment App: SETTLED, cases closed with a resolution.',
  },
  {
    id: 'silence', group: 'Payment Outcomes', title: 'Some Payments never answered',
    requirement: 'A PART pain.002 that leaves Payments out changes nothing for them; they time out and stay visible.',
    generate: { rtpsPerDocument: 20 }, policy: { ...settleAll, settlePct: 75, rejectPct: 0 },
    lookFor: 'About 5 RTPs stay IN_PAIN001 / PAYMENT_ACCEPTED_TECH, then TIMED_OUT; reconciliation counts them as pending.',
  },
  {
    id: 'late-and-duplicate', group: 'Robustness', title: 'Late and repeated pain.002',
    requirement: 'A repeated MsgId is ignored, a late ACTC is stale (SUPERSEDED): neither is an error.',
    generate: { rtpsPerDocument: 10 }, policy: { ...settleAll, chaos: { ...calm, duplicatePct: 100, lateActcPct: 100 } },
    lookFor: 'pain.002 results DUPLICATE and SUPERSEDED; no new exception cases; RTPs SETTLED.',
  },
  {
    id: 'conflict', group: 'Robustness', title: 'RJCT after ACSC',
    requirement: 'A contradiction of a final status is refused, keeps the status, and opens a CONFLICTING_OUTCOME case.',
    generate: { rtpsPerDocument: 5 }, policy: { ...settleAll, chaos: { ...calm, conflictPct: 100 } },
    lookFor: 'One RTP with a CONFLICT payment outcome and an open CONFLICTING_OUTCOME case, still SETTLED.',
  },
  {
    id: 'unmatched', group: 'Robustness', title: 'References we never sent',
    requirement: 'Unknown OrgnlMsgId or InstrId is never guessed: stored as UNMATCHED with an exception case.',
    generate: { rtpsPerDocument: 5 }, policy: { ...settleAll, chaos: { ...calm, unmatchedPct: 100, unknownOrgnlPct: 100 } },
    lookFor: 'UNMATCHED_PAIN002 cases; the real Payments still settle.',
  },
  {
    id: 'poison', group: 'Robustness', title: 'Broken pain.002 on the queue',
    requirement: 'A message that can never be processed is consumed, dead-lettered to L2, and opens a TERMINAL_ERROR case.',
    generate: { rtpsPerDocument: 5 }, policy: { ...settleAll, chaos: { ...calm, invalidXmlPct: 100 } },
    lookFor: 'Dead letters panel: one L2 message; a TERMINAL_ERROR case; everything else unaffected.',
  },
  {
    id: 'no-instrid', group: 'Robustness', title: 'Payment App does not echo our InstrId',
    requirement: 'Matching falls back to PmtInfId + EndToEndId (ADR-0003, ADR-0010).',
    generate: { rtpsPerDocument: 10 }, policy: { ...settleAll, echoInstrId: false },
    lookFor: 'All RTPs SETTLED although the pain.002 carries no OrgnlInstrId.',
  },
  {
    id: 'manual', group: 'Payment Outcomes', title: 'Answer each pain.001 by hand',
    requirement: 'You decide each outcome in the Payment App tab: settle, reject with a reason, ACTC only, or never.',
    generate: { rtpsPerDocument: 8, documentsPerFile: 2 }, policy: { ...settleAll, mode: 'hold' },
    lookFor: 'Held pain.001 in the Payment App tab, waiting for your answer.',
  },
  {
    id: 'inst-mix', group: 'Functional', title: 'SCT Inst alongside SCT',
    requirement: 'INST and plain SCT Payments never share a PmtInf.',
    generate: { rtpsPerDocument: 20, instShare: 50 }, policy: settleAll,
    lookFor: 'Open the pain.001: separate PmtInf blocks with LclInstrm INST.',
  },
  { id: 'hostile-xxe', group: 'Security', title: 'XXE attempt', requirement: 'DTDs and external entities are refused; nothing is read from disk.', hostile: 'xxe', lookFor: 'REJECTED_SCHEMA with a TERMINAL_ERROR case; no Status Report.' },
  { id: 'hostile-entities', group: 'Security', title: 'Entity expansion bomb', requirement: 'Entity expansion is refused before it can exhaust memory.', hostile: 'billion-laughs', lookFor: 'REJECTED_SCHEMA immediately; heap flat in Performance.' },
  { id: 'hostile-garbage', group: 'Security', title: 'Not XML', requirement: 'Garbage is rejected as a whole, the service keeps going.', hostile: 'not-xml', lookFor: 'REJECTED_SCHEMA.' },
  { id: 'hostile-wrong', group: 'Security', title: 'Wrong message type', requirement: 'Only pain.013.001.07 is accepted on the inbound channel.', hostile: 'wrong-message', lookFor: 'REJECTED_SCHEMA.' },
];
