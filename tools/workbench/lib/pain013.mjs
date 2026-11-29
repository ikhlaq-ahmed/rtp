// pain.013.001.07 generator. Every RTP carries the outcome the service SHOULD produce ("expected"), so the
// workbench can check what actually happened against it (functional verification, not just load).
//
// The accounts and limits mirror src/local/resources/application-local.properties.
import { esc } from './xml.mjs';

export const NS = 'urn:iso:std:iso:20022:tech:xsd:pain.013.001.07';

export const ACCOUNTS = {
  open: ['DE89370400440532013000', 'DE02120300000000202051', 'DE75512108001245126199', 'DE12500105170648489890'],
  closed: 'DE11111111111111111111',
  blocked: 'DE22222222222222222222',
  unknown: 'DE44500105175407324931',
  creditor: 'FR1420041010050500013M02606',
  blockedCreditor: 'FR7630006000011234567890189',
};
export const MAX_AMOUNT = 100000;

/**
 * The scenarios an RTP can be generated with, in the order the service checks them. Field rules run at
 * ingest (VALIDATION_FAILED); Decision rules run in DecisionConfig order and the first rejection wins.
 */
export const SCENARIOS = {
  valid:           { label: 'Valid', expected: 'RTP_ACCEPTED' },
  schemaError:     { label: 'Schema error in one transaction', expected: 'VALIDATION_FAILED FF01' },
  wrongCurrency:   { label: 'Currency not EUR', expected: 'VALIDATION_FAILED AM03' },
  badDecimals:     { label: 'Amount with 3 decimals', expected: 'VALIDATION_FAILED AM12' },
  expired:         { label: 'Already expired', expected: 'RTP_REJECTED AEXR' },
  pastExecution:   { label: 'Execution date in the past', expected: 'RTP_REJECTED DT01 (after 15:00 Brussels; accepted before)' },
  unknownDebtor:   { label: 'Debtor account not with us', expected: 'RTP_REJECTED AC01' },
  closedDebtor:    { label: 'Debtor account closed', expected: 'RTP_REJECTED AC04' },
  blockedDebtor:   { label: 'Debtor account blocked', expected: 'RTP_REJECTED AC06' },
  noCreditorIban:  { label: 'No creditor IBAN', expected: 'RTP_REJECTED AC03' },
  overLimit:       { label: 'Amount over the limit', expected: 'RTP_REJECTED AM02' },
  blockedCreditor: { label: 'Creditor on the blocklist', expected: 'RTP_REJECTED MS03' },
  duplicateE2e:    { label: 'Repeats an active RTP', expected: 'RTP_REJECTED AM05' },
};

export const DEFAULTS = {
  files: 1,
  documentsPerFile: 1,
  rtpsPerDocument: 10,
  amountMin: 5,
  amountMax: 250,
  executionOffsetDays: 2,
  expiryOffsetDays: 7,
  instShare: 0,
  creditorInstrId: true,
  remittance: 'ustrd', // ustrd | scor | none
  controlTotals: 'ok', // ok | ctrlsum | nboftxs  (applied to the first Document of each file)
  mix: {}, // scenario -> percent of RTPs, the rest are valid
  seed: undefined,
};

function rng(seed) {
  let s = (seed ?? Math.floor(Math.random() * 2 ** 31)) >>> 0;
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = s;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const iso = (d) => d.toISOString().slice(0, 10);
const isoDateTime = (d) => d.toISOString().slice(0, 19);
const token = (r, n) => Array.from({ length: n }, () => '0123456789ABCDEFGHJKLMNPQRSTUVWXYZ'[Math.floor(r() * 34)]).join('');

/** Picks a scenario per RTP so that the mix percentages are met exactly (rounded), in random order. */
function assignScenarios(n, mix, r) {
  const list = [];
  for (const [name, pct] of Object.entries(mix)) {
    if (!SCENARIOS[name] || name === 'valid') continue;
    const k = Math.round((n * Number(pct || 0)) / 100);
    for (let i = 0; i < k && list.length < n; i++) list.push(name);
  }
  while (list.length < n) list.push('valid');
  for (let i = list.length - 1; i > 0; i--) {
    const j = Math.floor(r() * (i + 1));
    [list[i], list[j]] = [list[j], list[i]];
  }
  return list;
}

/** Generates files: [{ name, xml, documents: [{ msgId, rtps: [{ endToEndId, amount, scenario, expected }] }] }]. */
export function generate(options = {}) {
  const o = { ...DEFAULTS, ...options, mix: { ...DEFAULTS.mix, ...(options.mix ?? {}) } };
  const r = rng(o.seed);
  const now = new Date();
  const run = `${iso(now).replace(/-/g, '')}-${token(r, 5)}`;
  const files = [];
  let previousValid = null; // for duplicateE2e: repeats an RTP generated (and accepted) before it
  const seen = new Set(); // EndToEndId|amount in XML order: the service decides in that order

  for (let f = 0; f < o.files; f++) {
    const documents = [];
    for (let d = 0; d < o.documentsPerFile; d++) {
      const msgId = `SIM-${run}-F${f + 1}D${d + 1}`;
      const scenarios = assignScenarios(o.rtpsPerDocument, o.mix, r);
      const rtps = scenarios.map((scenario, i) => {
        let amount = (o.amountMin + r() * (o.amountMax - o.amountMin)).toFixed(2);
        let endToEndId = `E2E-${run}-${f + 1}${d + 1}-${String(i + 1).padStart(6, '0')}`;
        if (scenario === 'overLimit') amount = (MAX_AMOUNT + 1 + Math.floor(r() * 5000)).toFixed(2);
        if (scenario === 'badDecimals') amount = (Number(amount) + 0.005).toFixed(3);
        if (scenario === 'duplicateE2e') {
          if (previousValid) ({ endToEndId, amount } = previousValid);
          else scenario = 'valid';
        }
        const rtp = {
          endToEndId, amount, scenario, expected: SCENARIOS[scenario].expected,
          creditorInstrId: o.creditorInstrId ? `CI-${token(r, 10)}` : null,
          inst: r() * 100 < o.instShare,
          debtorIban: debtorFor(scenario, i),
        };
        if (scenario === 'valid' && !previousValid) previousValid = { endToEndId, amount };
        return rtp;
      });
      documents.push({ msgId, rtps });
    }
    const name = `${run}-file${f + 1}.xml`;
    files.push({ name, run, xml: fileXml(documents, o, now, seen), documents, options: o });
  }
  return files;
}

function debtorFor(scenario, i) {
  switch (scenario) {
    case 'closedDebtor': return ACCOUNTS.closed;
    case 'blockedDebtor': return ACCOUNTS.blocked;
    case 'unknownDebtor': return ACCOUNTS.unknown;
    default: return ACCOUNTS.open[i % ACCOUNTS.open.length];
  }
}

/** PmtInf-level attributes: debtor, dates, service level. RTPs sharing them share a PmtInf block. */
function pmtInfKey(rtp, o, now) {
  const exec = new Date(now);
  exec.setUTCDate(exec.getUTCDate() + (rtp.scenario === 'pastExecution' ? -3 : o.executionOffsetDays));
  const expiry = new Date(now);
  if (rtp.scenario === 'expired') expiry.setUTCHours(expiry.getUTCHours() - 1);
  else expiry.setUTCDate(expiry.getUTCDate() + o.expiryOffsetDays);
  return { debtorIban: rtp.debtorIban, exec: iso(exec), expiry: isoDateTime(expiry), inst: rtp.inst };
}

function fileXml(documents, o, now, seen) {
  const docs = documents.map((doc, d) => documentXml(doc, o, now, d === 0 ? o.controlTotals : 'ok', seen));
  if (docs.length === 1) return `<?xml version="1.0" encoding="UTF-8"?>\n${docs[0]}\n`;
  return `<?xml version="1.0" encoding="UTF-8"?>\n<Documents>\n${docs.join('\n')}\n</Documents>\n`;
}

function documentXml(doc, o, now, controlTotals, seen) {
  const blocks = new Map();
  for (const rtp of doc.rtps) {
    const key = pmtInfKey(rtp, o, now);
    const k = JSON.stringify(key);
    if (!blocks.has(k)) blocks.set(k, { key, rtps: [] });
    blocks.get(k).rtps.push(rtp);
  }
  // The service decides in XML order, so the first of a repeated EndToEndId + amount is the one accepted.
  for (const { rtps } of blocks.values()) {
    for (const rtp of rtps) {
      const key = rtp.endToEndId + '|' + rtp.amount;
      if (seen.has(key)) {
        rtp.scenario = 'duplicateE2e';
        rtp.expected = SCENARIOS.duplicateE2e.expected;
      } else {
        seen.add(key);
        if (rtp.scenario === 'duplicateE2e') {
          rtp.scenario = 'valid';
          rtp.expected = SCENARIOS.valid.expected;
        }
      }
    }
  }
  const sum = doc.rtps.reduce((s, x) => s + Math.round(Number(x.amount) * 1000), 0) / 1000;
  const nbOfTxs = doc.rtps.length + (controlTotals === 'nboftxs' ? 1 : 0);
  const ctrlSum = (sum + (controlTotals === 'ctrlsum' ? 1 : 0)).toFixed(3).replace(/0$/, '');
  if (controlTotals === 'ctrlsum') doc.expectedGroup = 'Document rejected: AM10';
  if (controlTotals === 'nboftxs') doc.expectedGroup = 'Document rejected: AM18';

  let p = 0;
  const pmtInfs = [...blocks.values()].map(({ key, rtps }) => {
    p++;
    const svc = key.inst ? '<PmtTpInf><SvcLvl><Cd>SEPA</Cd></SvcLvl><LclInstrm><Cd>INST</Cd></LclInstrm></PmtTpInf>' : '';
    const txs = rtps.map((t) => txXml(t, o)).join('');
    for (const t of rtps) t.pmtInfId = `${doc.msgId}-P${p}`;
    return `<PmtInf><PmtInfId>${doc.msgId}-P${p}</PmtInfId><PmtMtd>TRF</PmtMtd>${svc}`
      + `<ReqdExctnDt><Dt>${key.exec}</Dt></ReqdExctnDt><XpryDt><DtTm>${key.expiry}</DtTm></XpryDt>`
      + `<Dbtr><Nm>Simulated Debtor</Nm></Dbtr><DbtrAcct><Id><IBAN>${key.debtorIban}</IBAN></Id></DbtrAcct>`
      + `<DbtrAgt><FinInstnId><BICFI>COBADEFFXXX</BICFI></FinInstnId></DbtrAgt>${txs}</PmtInf>`;
  }).join('');

  return `<Document xmlns="${NS}"><CdtrPmtActvtnReq><GrpHdr><MsgId>${doc.msgId}</MsgId>`
    + `<CreDtTm>${isoDateTime(now)}</CreDtTm><NbOfTxs>${nbOfTxs}</NbOfTxs><CtrlSum>${ctrlSum}</CtrlSum>`
    + `<InitgPty><Nm>Simulated Creditor SA</Nm><Id><OrgId><AnyBIC>BNPAFRPPXXX</AnyBIC></OrgId></Id></InitgPty></GrpHdr>`
    + `${pmtInfs}</CdtrPmtActvtnReq></Document>`;
}

function txXml(t, o) {
  const instrId = t.creditorInstrId ? `<InstrId>${t.creditorInstrId}</InstrId>` : '';
  // A 40-character EndToEndId breaks Max35Text: a schema error pinned to this one transaction (FF01).
  const e2e = t.scenario === 'schemaError' ? `${t.endToEndId}-TOO-LONG-FOR-MAX35TEXT` : t.endToEndId;
  const ccy = t.scenario === 'wrongCurrency' ? 'USD' : 'EUR';
  const creditorIban = t.scenario === 'blockedCreditor' ? ACCOUNTS.blockedCreditor : ACCOUNTS.creditor;
  const cdtrAcct = t.scenario === 'noCreditorIban' ? '' : `<CdtrAcct><Id><IBAN>${creditorIban}</IBAN></Id></CdtrAcct>`;
  let rmt = '';
  if (o.remittance === 'ustrd') rmt = `<RmtInf><Ustrd>${esc('Invoice ' + t.endToEndId.slice(-6))}</Ustrd></RmtInf>`;
  if (o.remittance === 'scor') rmt = '<RmtInf><Strd><CdtrRefInf><Ref>RF18539007547034</Ref></CdtrRefInf></Strd></RmtInf>';
  return `<CdtTrfTx><PmtId>${instrId}<EndToEndId>${e2e}</EndToEndId></PmtId>`
    + `<Amt><InstdAmt Ccy="${ccy}">${t.amount}</InstdAmt></Amt><ChrgBr>SLEV</ChrgBr>`
    + `<CdtrAgt><FinInstnId><BICFI>BNPAFRPPXXX</BICFI></FinInstnId></CdtrAgt>`
    + `<Cdtr><Nm>Simulated Creditor SA</Nm></Cdtr>${cdtrAcct}${rmt}</CdtTrfTx>`;
}

/** Files the service must refuse as a whole, for security and robustness checks. */
export function hostile(kind) {
  const stamp = Date.now().toString(36).toUpperCase();
  switch (kind) {
    case 'xxe':
      return { name: `hostile-xxe-${stamp}.xml`, expected: 'REJECTED_SCHEMA, no file read, no Status Report',
        xml: `<?xml version="1.0"?>\n<!DOCTYPE d [<!ENTITY x SYSTEM "file:///c:/windows/win.ini">]>\n<Document xmlns="${NS}"><CdtrPmtActvtnReq><GrpHdr><MsgId>&x;</MsgId></GrpHdr></CdtrPmtActvtnReq></Document>\n` };
    case 'billion-laughs':
      return { name: `hostile-entities-${stamp}.xml`, expected: 'REJECTED_SCHEMA quickly, memory flat',
        xml: `<?xml version="1.0"?>\n<!DOCTYPE l [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;"><!ENTITY c "&b;&b;&b;&b;&b;&b;&b;&b;&b;&b;"><!ENTITY d "&c;&c;&c;&c;&c;&c;&c;&c;&c;&c;">]>\n<Document xmlns="${NS}">&d;</Document>\n` };
    case 'not-xml':
      return { name: `hostile-garbage-${stamp}.xml`, expected: 'REJECTED_SCHEMA', xml: 'this is not XML at all\n' };
    case 'wrong-message':
      return { name: `hostile-pain001-${stamp}.xml`, expected: 'REJECTED_SCHEMA (not a pain.013)',
        xml: '<?xml version="1.0"?>\n<Document xmlns="urn:iso:std:iso:20022:tech:xsd:pain.001.001.03"><CstmrCdtTrfInitn/></Document>\n' };
    default:
      throw new Error(`Unknown hostile file kind ${kind}`);
  }
}

/** Same Document MsgId and sender as an earlier file, new content: rejected as a duplicate (ADR-0008). */
export function duplicateMsgId(earlierFile) {
  const xml = earlierFile.xml.replace(/<Ustrd>Invoice /g, '<Ustrd>Resent invoice ');
  return { name: earlierFile.name.replace('.xml', `-msgid-dup-${Date.now().toString(36)}.xml`), xml,
    expected: 'REJECTED_DUPLICATE, DUPLICATE_FILE case, no Status Report' };
}
