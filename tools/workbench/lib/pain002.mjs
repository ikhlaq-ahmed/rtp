// pain.001.001.03 reader and pain.002.001.03 writer for the simulated Payment App.
import { all, attr, esc, first } from './xml.mjs';

export const NS_002 = 'urn:iso:std:iso:20022:tech:xsd:pain.002.001.03';

/** What the Payment App needs from a pain.001: its MsgId and every Payment's references. */
export function readPain001(xml) {
  const msgId = first(first(xml, 'GrpHdr') ?? '', 'MsgId');
  const pmtInfs = all(xml, 'PmtInf').map((p) => ({
    pmtInfId: first(p, 'PmtInfId'),
    serviceLevel: first(first(p, 'SvcLvl') ?? '', 'Cd'),
    localInstrument: first(first(p, 'LclInstrm') ?? '', 'Cd'),
    executionDate: first(p, 'ReqdExctnDt'),
    payments: all(p, 'CdtTrfTxInf').map((t) => ({
      instrId: first(t, 'InstrId'),
      endToEndId: first(t, 'EndToEndId'),
      amount: first(t, 'InstdAmt'),
      currency: attr(t, 'InstdAmt', 'Ccy'),
    })),
  }));
  const payments = pmtInfs.reduce((n, p) => n + p.payments.length, 0);
  return { msgId, nbOfTxs: first(xml, 'NbOfTxs'), ctrlSum: first(xml, 'CtrlSum'), pmtInfs, payments };
}

const reason = (code, text) => (code || text
  ? `<StsRsnInf>${code ? `<Rsn><Cd>${esc(code)}</Cd></Rsn>` : ''}${text ? `<AddtlInf>${esc(text)}</AddtlInf>` : ''}</StsRsnInf>`
  : '');

/**
 * spec: { msgId, orgnlMsgId, group: { sts, reason }, pmtInfs: [{ id, sts, reason, txs: [{ stsId, instrId, endToEndId, sts, reason }] }] }
 * Any status may be omitted; the service then inherits from the level above (ADR-0010).
 */
export function writePain002(spec) {
  const created = new Date().toISOString().slice(0, 19);
  const grp = spec.group ?? {};
  const blocks = (spec.pmtInfs ?? []).map((p) => {
    const txs = (p.txs ?? []).map((t) => '<TxInfAndSts>'
      + (t.stsId ? `<StsId>${esc(t.stsId)}</StsId>` : '')
      + (t.instrId ? `<OrgnlInstrId>${esc(t.instrId)}</OrgnlInstrId>` : '')
      + (t.endToEndId ? `<OrgnlEndToEndId>${esc(t.endToEndId)}</OrgnlEndToEndId>` : '')
      + (t.sts ? `<TxSts>${t.sts}</TxSts>` : '')
      + reason(t.reason, t.reasonText)
      + '</TxInfAndSts>').join('');
    return `<OrgnlPmtInfAndSts><OrgnlPmtInfId>${esc(p.id)}</OrgnlPmtInfId>`
      + (p.sts ? `<PmtInfSts>${p.sts}</PmtInfSts>` : '') + reason(p.reason) + txs + '</OrgnlPmtInfAndSts>';
  }).join('');
  return `<?xml version="1.0" encoding="UTF-8"?>\n<Document xmlns="${NS_002}"><CstmrPmtStsRpt>`
    + `<GrpHdr><MsgId>${esc(spec.msgId)}</MsgId><CreDtTm>${created}</CreDtTm></GrpHdr>`
    + `<OrgnlGrpInfAndSts><OrgnlMsgId>${esc(spec.orgnlMsgId)}</OrgnlMsgId><OrgnlMsgNmId>pain.001.001.03</OrgnlMsgNmId>`
    + (grp.sts ? `<GrpSts>${grp.sts}</GrpSts>` : '') + reason(grp.reason)
    + `</OrgnlGrpInfAndSts>${blocks}</CstmrPmtStsRpt></Document>\n`;
}

/** A pain.002 covering every Payment of a pain.001 with one outcome per Payment, as compactly as ISO allows. */
export function answerFor(pain001, msgId, outcomeOf, { echoInstrId = true } = {}) {
  const codes = new Set();
  const pmtInfs = pain001.pmtInfs.map((p) => ({
    id: p.pmtInfId,
    txs: p.payments.map((pay) => {
      const o = outcomeOf(pay);
      if (o) codes.add(o.sts + (o.reason ?? ''));
      return o && {
        instrId: echoInstrId ? pay.instrId : undefined,
        endToEndId: pay.endToEndId,
        sts: o.sts,
        reason: o.reason,
      };
    }).filter(Boolean),
  })).filter((p) => p.txs.length);

  const answered = pmtInfs.reduce((n, p) => n + p.txs.length, 0);
  if (answered === pain001.payments && codes.size === 1) {
    // Everyone got the same answer: a single group-level status says it all.
    const only = pmtInfs[0].txs[0];
    return writePain002({ msgId, orgnlMsgId: pain001.msgId, group: { sts: only.sts, reason: only.reason } });
  }
  return writePain002({ msgId, orgnlMsgId: pain001.msgId, group: { sts: 'PART' }, pmtInfs: pmtInfs.map((p) => ({ ...p, sts: 'PART' })) });
}
