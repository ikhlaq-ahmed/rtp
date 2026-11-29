// The simulated Payment App (owned by another team in real life). It reads pain.001 from MQ and answers with
// pain.002 according to a policy you control from the dashboard, including the awkward cases the service must
// survive: late and duplicate reports, contradictions, unknown references, broken XML, silence.
import { EventEmitter } from 'node:events';
import { readPain001, answerFor, writePain002 } from './pain002.mjs';

export const DEFAULT_POLICY = {
  mode: 'auto',          // auto: answer by the rules below | hold: queue every pain.001 for a manual answer
  paused: false,         // paused: read nothing from MQ (pain.001 pile up; Payments time out after the SLA)
  delayMs: 500,          // before the first pain.002
  actcFirst: true,       // send a technical acceptance (ACTC) before the final outcome
  finalDelayMs: 2000,    // between ACTC and the final outcome
  settlePct: 95,         // ACSC
  rejectPct: 5,          // RJCT with one of rejectReasons; the rest of 100 % get no final answer at all
  rejectReasons: ['AM04', 'AC04', 'AC06', 'MS03'],
  echoInstrId: true,     // false: only OrgnlEndToEndId, the service must match on PmtInfId + EndToEndId
  chaos: {
    duplicatePct: 0,     // send the same pain.002 (same MsgId) twice              -> DUPLICATE, nothing changes
    lateActcPct: 0,      // after the final outcome, send an ACTC again             -> SUPERSEDED (stale)
    conflictPct: 0,      // after ACSC, send RJCT for one Payment                   -> CONFLICT case, stays SETTLED
    unmatchedPct: 0,     // add an entry for an InstrId we never received           -> UNMATCHED case
    unknownOrgnlPct: 0,  // send a pain.002 for a pain.001 that doesn't exist       -> UNMATCHED case
    invalidXmlPct: 0,    // send broken XML                                         -> L2 dead letter + case
  },
};

const QUEUE_IN = 'RTP.PAIN001.OUT';
const QUEUE_OUT = 'RTP.PAIN002.IN';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const roll = (pct) => Math.random() * 100 < Number(pct || 0);

export class PaymentApp extends EventEmitter {
  constructor(stomp) {
    super();
    this.stomp = stomp;
    this.policy = structuredClone(DEFAULT_POLICY);
    this.pain001s = new Map(); // msgId -> { msgId, receivedAt, traceparent, parsed, state, answers: [] }
    this.sent = [];            // pain.002 log
    this.seq = 0;
    this.waiting = [];         // messages read while paused are not read: we unsubscribe instead
    stomp.subscribe(QUEUE_IN, (m) => this.#onPain001(m));
  }

  setPolicy(p) {
    const wasPaused = this.policy.paused;
    this.policy = { ...this.policy, ...p, chaos: { ...this.policy.chaos, ...(p.chaos ?? {}) } };
    if (wasPaused && !this.policy.paused) this.emit('event', { kind: 'payment-app', text: 'Payment App resumed' });
    if (!wasPaused && this.policy.paused) this.emit('event', { kind: 'payment-app', text: 'Payment App paused: pain.001 will wait on the queue' });
    return this.policy;
  }

  async #onPain001({ headers, body }) {
    // While paused, hold the delivery open (no ACK): the message stays on the queue, unread by the app.
    while (this.policy.paused) await sleep(500);
    const parsed = readPain001(body);
    const entry = {
      msgId: parsed.msgId, receivedAt: new Date().toISOString(), traceparent: headers.traceparent ?? null,
      parsed, xml: body, state: this.policy.mode === 'hold' ? 'held' : 'processing', answers: [],
    };
    this.pain001s.set(parsed.msgId, entry);
    this.emit('event', { kind: 'pain001', text: `pain.001 ${parsed.msgId} received: ${parsed.payments} Payments`, ref: parsed.msgId });
    if (entry.state === 'auto' || entry.state === 'processing') this.#auto(entry).catch((e) => this.emit('event', { kind: 'error', text: e.message }));
  }

  async #auto(entry) {
    const p = this.policy;
    await sleep(p.delayMs);
    if (p.actcFirst) await this.answer(entry.msgId, { action: 'actc' });
    if (p.actcFirst) await sleep(p.finalDelayMs);

    if (roll(p.chaos.invalidXmlPct)) {
      this.#send(entry, '<Document><CstmrPmtStsRpt><GrpHdr><MsgId>BROKEN', 'invalid XML (chaos)');
    }
    if (roll(p.chaos.unknownOrgnlPct)) {
      this.#send(entry, writePain002({ msgId: this.#id(), orgnlMsgId: 'NOT-A-PAIN001-WE-KNOW', group: { sts: 'ACSC' } }),
        'unknown OrgnlMsgId (chaos)');
    }
    const outcomes = new Map();
    for (const pay of entry.parsed.pmtInfs.flatMap((x) => x.payments)) {
      const r = Math.random() * 100;
      if (r < p.settlePct) outcomes.set(pay.endToEndId, { sts: 'ACSC' });
      else if (r < p.settlePct + p.rejectPct) {
        outcomes.set(pay.endToEndId, { sts: 'RJCT', reason: p.rejectReasons[Math.floor(Math.random() * p.rejectReasons.length)] || 'AM04' });
      }
    }
    await this.answer(entry.msgId, { action: 'outcomes', outcomes });

    if (roll(p.chaos.lateActcPct)) await this.answer(entry.msgId, { action: 'actc', note: 'late ACTC after the outcome (chaos)' });
    if (roll(p.chaos.conflictPct)) {
      const settled = [...outcomes.entries()].find(([, o]) => o.sts === 'ACSC');
      if (settled) {
        await this.answer(entry.msgId, { action: 'outcomes', outcomes: new Map([[settled[0], { sts: 'RJCT', reason: 'AM04' }]]),
          note: 'RJCT after ACSC (chaos)' });
      }
    }
    entry.state = outcomes.size < entry.parsed.payments ? 'partly answered' : 'answered';
  }

  /** Answers one pain.001: actc | settle | reject | outcomes | silent. */
  async answer(msgId, { action, reason, outcomes, note }) {
    const entry = this.pain001s.get(msgId);
    if (!entry) throw new Error(`No pain.001 ${msgId} received`);
    const p = this.policy;
    const opts = { echoInstrId: p.echoInstrId };
    let xml;
    let what;
    switch (action) {
      case 'actc':
        xml = writePain002({ msgId: this.#id(), orgnlMsgId: msgId, group: { sts: 'ACTC' } });
        what = note ?? 'ACTC for the whole pain.001';
        break;
      case 'settle':
        xml = answerFor(entry.parsed, this.#id(), () => ({ sts: 'ACSC' }), opts);
        what = 'ACSC for every Payment';
        break;
      case 'reject':
        xml = answerFor(entry.parsed, this.#id(), () => ({ sts: 'RJCT', reason: reason || 'AM04' }), opts);
        what = `RJCT ${reason || 'AM04'} for every Payment`;
        break;
      case 'outcomes':
        xml = answerFor(entry.parsed, this.#id(), (pay) => outcomes.get(pay.endToEndId), opts);
        if (roll(p.chaos.unmatchedPct)) {
          xml = xml.replace('</CstmrPmtStsRpt>', `<OrgnlPmtInfAndSts><OrgnlPmtInfId>${entry.parsed.pmtInfs[0].pmtInfId}</OrgnlPmtInfId>`
            + '<TxInfAndSts><OrgnlInstrId>NEVER-SENT-BY-THE-SERVICE</OrgnlInstrId><TxSts>ACSC</TxSts></TxInfAndSts></OrgnlPmtInfAndSts></CstmrPmtStsRpt>');
        }
        what = note ?? summarise(outcomes, entry.parsed.payments);
        break;
      case 'silent':
        entry.state = 'ignored';
        this.emit('event', { kind: 'payment-app', text: `pain.001 ${msgId} will never be answered: its Payments will time out`, ref: msgId });
        return null;
      default:
        throw new Error(`Unknown action ${action}`);
    }
    this.#send(entry, xml, what);
    if (roll(p.chaos.duplicatePct)) this.#send(entry, xml, 'the same pain.002 again (chaos)');
    if (action !== 'actc' && entry.state === 'held') entry.state = 'answered';
    return xml;
  }

  /** Any pain.002, as typed in the dashboard. */
  sendRaw(xml) {
    this.stomp.send(QUEUE_OUT, xml, { rtpMessageType: 'PAIN002' });
    const m = /<MsgId>([^<]*)<\/MsgId>/.exec(xml);
    const rec = { msgId: m?.[1] ?? '(none)', orgnlMsgId: /<OrgnlMsgId>([^<]*)</.exec(xml)?.[1] ?? '', what: 'custom pain.002', sentAt: new Date().toISOString(), xml };
    this.sent.unshift(rec);
    this.emit('event', { kind: 'pain002', text: `custom pain.002 ${rec.msgId} sent`, ref: rec.msgId });
    return rec;
  }

  #send(entry, xml, what) {
    const msgId = /<MsgId>([^<]*)<\/MsgId>/.exec(xml)?.[1] ?? '(broken)';
    const headers = { rtpMessageType: 'PAIN002', rtpMessageId: msgId };
    if (entry.traceparent) headers.traceparent = entry.traceparent; // continue the service's trace
    this.stomp.send(QUEUE_OUT, xml, headers);
    const rec = { msgId, orgnlMsgId: entry.msgId, what, sentAt: new Date().toISOString(), xml };
    entry.answers.push(rec);
    this.sent.unshift(rec);
    if (this.sent.length > 2000) this.sent.length = 2000;
    this.emit('event', { kind: 'pain002', text: `pain.002 ${msgId} for ${entry.msgId}: ${what}`, ref: msgId });
  }

  #id() {
    return `PAYAPP-${Date.now().toString(36).toUpperCase()}-${(++this.seq).toString(36).toUpperCase()}`;
  }

  summary() {
    const states = {};
    for (const e of this.pain001s.values()) states[e.state] = (states[e.state] ?? 0) + 1;
    return { policy: this.policy, received: this.pain001s.size, states, sent: this.sent.length };
  }
}

function summarise(outcomes, total) {
  let acsc = 0;
  let rjct = 0;
  for (const o of outcomes.values()) (o.sts === 'ACSC' ? acsc++ : rjct++);
  const silent = total - acsc - rjct;
  return `${acsc} ACSC, ${rjct} RJCT` + (silent ? `, ${silent} without an answer` : '');
}
