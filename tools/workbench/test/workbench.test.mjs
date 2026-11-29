// node --test tools/workbench/test
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { generate, hostile, SCENARIOS, MAX_AMOUNT } from '../lib/pain013.mjs';
import { readPain001, writePain002, answerFor } from '../lib/pain002.mjs';
import { readPain014 } from '../lib/creditor.mjs';
import { parsePrometheus } from '../lib/perf.mjs';
import { prettyXml } from '../public/ui.mjs';

const count = (xml, tag) => (xml.match(new RegExp(`<${tag}>`, 'g')) ?? []).length;

test('control totals match the transactions', () => {
  const [f] = generate({ rtpsPerDocument: 25, seed: 1 });
  const amounts = [...f.xml.matchAll(/<InstdAmt Ccy="EUR">([^<]+)</g)].map((m) => Number(m[1]));
  assert.equal(count(f.xml, 'CdtTrfTx'), 25);
  assert.equal(f.xml.match(/<NbOfTxs>(\d+)</)[1], '25');
  assert.equal(Number(f.xml.match(/<CtrlSum>([^<]+)</)[1]).toFixed(2), amounts.reduce((a, b) => a + b, 0).toFixed(2));
});

test('the mix is met exactly and every RTP carries its expectation', () => {
  const [f] = generate({ rtpsPerDocument: 100, mix: { closedDebtor: 10, overLimit: 5, wrongCurrency: 3 }, seed: 2 });
  const rtps = f.documents[0].rtps;
  const by = (s) => rtps.filter((r) => r.scenario === s).length;
  assert.equal(by('closedDebtor'), 10);
  assert.equal(by('overLimit'), 5);
  assert.equal(by('wrongCurrency'), 3);
  assert.ok(rtps.every((r) => r.expected === SCENARIOS[r.scenario].expected));
  assert.ok(rtps.filter((r) => r.scenario === 'overLimit').every((r) => Number(r.amount) > MAX_AMOUNT));
  assert.equal((f.xml.match(/<IBAN>DE11111111111111111111<\/IBAN>/g) ?? []).length, 1, 'closed-account RTPs share one PmtInf');
});

test('a repeated EndToEndId is expected to be rejected only after the first one in XML order', () => {
  const [f] = generate({ rtpsPerDocument: 40, mix: { duplicateE2e: 10, closedDebtor: 20 }, seed: 3 });
  const order = [...f.xml.matchAll(/<EndToEndId>([^<]+)</g)].map((m) => m[1]);
  const rtps = f.documents[0].rtps;
  for (const dup of rtps.filter((r) => r.scenario === 'duplicateE2e')) {
    const original = rtps.find((r) => r !== dup && r.endToEndId === dup.endToEndId && r.amount === dup.amount);
    assert.ok(original, 'a duplicate has an original');
    assert.equal(original.scenario, 'valid');
    assert.ok(order.indexOf(original.endToEndId) <= order.lastIndexOf(dup.endToEndId));
  }
});

test('a broken CtrlSum is announced as a whole-Document rejection', () => {
  const [f] = generate({ documentsPerFile: 2, rtpsPerDocument: 3, controlTotals: 'ctrlsum', seed: 4 });
  assert.equal(f.documents[0].expectedGroup, 'Document rejected: AM10');
  assert.equal(f.documents[1].expectedGroup, undefined);
  assert.ok(f.xml.startsWith('<?xml') && f.xml.includes('<Documents>'));
});

test('hostile files are what they claim', () => {
  assert.match(hostile('xxe').xml, /<!ENTITY x SYSTEM/);
  assert.match(hostile('billion-laughs').xml, /<!ENTITY d/);
  assert.throws(() => hostile('nope'));
});

const PAIN001 = `<Document><CstmrCdtTrfInitn><GrpHdr><MsgId>P1</MsgId><NbOfTxs>3</NbOfTxs><CtrlSum>30.00</CtrlSum></GrpHdr>
<PmtInf><PmtInfId>A</PmtInfId><CdtTrfTxInf><PmtId><InstrId>I1</InstrId><EndToEndId>E1</EndToEndId></PmtId><Amt><InstdAmt Ccy="EUR">10.00</InstdAmt></Amt></CdtTrfTxInf>
<CdtTrfTxInf><PmtId><InstrId>I2</InstrId><EndToEndId>E2</EndToEndId></PmtId><Amt><InstdAmt Ccy="EUR">10.00</InstdAmt></Amt></CdtTrfTxInf></PmtInf>
<PmtInf><PmtInfId>B</PmtInfId><CdtTrfTxInf><PmtId><InstrId>I3</InstrId><EndToEndId>E3</EndToEndId></PmtId><Amt><InstdAmt Ccy="EUR">10.00</InstdAmt></Amt></CdtTrfTxInf></PmtInf>
</CstmrCdtTrfInitn></Document>`;

test('reads every Payment of a pain.001', () => {
  const p = readPain001(PAIN001);
  assert.equal(p.msgId, 'P1');
  assert.equal(p.payments, 3);
  assert.deepEqual(p.pmtInfs.map((x) => x.pmtInfId), ['A', 'B']);
  assert.equal(p.pmtInfs[0].payments[1].instrId, 'I2');
});

test('one outcome for everyone becomes a single group status', () => {
  const xml = answerFor(readPain001(PAIN001), 'S1', () => ({ sts: 'ACSC' }));
  assert.match(xml, /<GrpSts>ACSC<\/GrpSts>/);
  assert.equal(count(xml, 'TxInfAndSts'), 0);
});

test('mixed or missing outcomes become PART with only the answered Payments listed', () => {
  const outcomes = { E1: { sts: 'ACSC' }, E3: { sts: 'RJCT', reason: 'AM04' } };
  const xml = answerFor(readPain001(PAIN001), 'S2', (p) => outcomes[p.endToEndId], { echoInstrId: false });
  assert.match(xml, /<GrpSts>PART<\/GrpSts>/);
  assert.equal(count(xml, 'TxInfAndSts'), 2);
  assert.ok(!xml.includes('<OrgnlInstrId>'), 'EndToEndId only');
  assert.match(xml, /<Cd>AM04<\/Cd>/);
});

test('writes statuses in pain.002.001.03 element order', () => {
  const xml = writePain002({ msgId: 'M', orgnlMsgId: 'P', group: { sts: 'RJCT', reason: 'FF01' } });
  assert.ok(xml.indexOf('<OrgnlMsgNmId>') < xml.indexOf('<GrpSts>') && xml.indexOf('<GrpSts>') < xml.indexOf('<StsRsnInf>'));
});

test('reads a pain.014', () => {
  const r = readPain014(`<Document><CdtrPmtActvtnReqStsRpt><GrpHdr><MsgId>R1</MsgId></GrpHdr><OrgnlGrpInfAndSts><OrgnlMsgId>D1</OrgnlMsgId></OrgnlGrpInfAndSts>
    <OrgnlPmtInfAndSts><TxInfAndSts><StsId>S</StsId><OrgnlEndToEndId>E1</OrgnlEndToEndId><TxSts>RJCT</TxSts><StsRsnInf><Rsn><Cd>AC04</Cd></Rsn></StsRsnInf></TxInfAndSts>
    <TxInfAndSts><OrgnlEndToEndId>E2</OrgnlEndToEndId><TxSts>ACCP</TxSts></TxInfAndSts></OrgnlPmtInfAndSts></CdtrPmtActvtnReqStsRpt></Document>`);
  assert.equal(r.msgId, 'R1');
  assert.deepEqual(r.counts, { RJCT: 1, ACCP: 1 });
  assert.equal(r.items[0].reason, 'AC04');
});

test('reads heap, CPU and the service counters from Prometheus text', () => {
  const m = parsePrometheus(`# HELP x\njvm_memory_used_bytes{area="heap",id="Eden"} 1048576\njvm_memory_used_bytes{area="heap",id="Old"} 2097152\njvm_memory_used_bytes{area="nonheap",id="Meta"} 9e9\nprocess_cpu_usage 0.25\nrtp_pain002_received_total{disposition="PROCESSED"} 7.0\n`);
  assert.equal(m.heapMb, 3);
  assert.equal(m.cpu, 0.25);
  assert.equal(m.counters['rtp_pain002_received_total{disposition="PROCESSED"}'], 7);
});

test('the XML viewer escapes content and marks the searched id', () => {
  const html = prettyXml('<a><b>x&lt;</b><c>ID-1</c></a>', 'ID-1');
  assert.ok(!html.includes('<b>'), 'tags are escaped');
  assert.match(html, /<mark>ID-1<\/mark>/);
});

// ---- .env settings (Control → Connections) ----
import { parseEnv, updateEnv, Settings, serviceProfiles } from '../lib/settings.mjs';
import { mkdtempSync, writeFileSync as wf, readFileSync as rf } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

test('updateEnv keeps comments and other lines, replaces in place, appends new keys', () => {
  const text = '# my db\nRTP_DB_VENDOR=h2\n\n# keep me\nOTHER=1\n';
  const out = updateEnv(text, { RTP_DB_VENDOR: 'postgresql', RTP_DB_HOST: 'localhost' });
  assert.equal(out, '# my db\nRTP_DB_VENDOR=postgresql\n\n# keep me\nOTHER=1\n\nRTP_DB_HOST=localhost\n');
  assert.deepEqual(parseEnv('A="quoted"\n#B=2\nC = x \n'), { A: 'quoted', C: 'x' });
});

test('settings never hand the password out, keep it when the form leaves it empty, and pick the ibmmq profile', async () => {
  const file = join(mkdtempSync(join(tmpdir(), 'rtp-env-')), '.env');
  wf(file, 'RTP_DB_VENDOR=postgresql\nRTP_DB_PASSWORD=s3cret\n');
  const s = new Settings(file);
  const view = await s.view();
  assert.equal(JSON.stringify(view).includes('s3cret'), false);
  assert.equal(view.db.passwordSet, true);
  await s.save('db', { vendor: 'mysql', host: 'db', port: '3306', password: '' });
  assert.match(rf(file, 'utf8'), /RTP_DB_PASSWORD=s3cret/);
  assert.match(rf(file, 'utf8'), /RTP_DB_VENDOR=mysql/);
  await assert.rejects(() => s.save('db', { vendor: 'oracle' }));
  await assert.rejects(() => s.save('db', { host: 'a\nRTP_DB_VENDOR=x' }));
  assert.equal(serviceProfiles(file), 'local');
  await s.save('mq', { transport: 'ibmmq', host: 'mq1' });
  assert.equal(serviceProfiles(file), 'local,ibmmq');
});
