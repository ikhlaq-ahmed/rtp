// The creditor's side of FileAct: picks up every pain.014 Status Report the service drops in the outbox
// directory and keeps what each one said about each EndToEndId, for the dashboard's comparison.
import { EventEmitter } from 'node:events';
import fs from 'node:fs/promises';
import path from 'node:path';
import { all, first } from './xml.mjs';

export function readPain014(xml) {
  const grp = first(xml, 'OrgnlGrpInfAndSts') ?? '';
  const items = all(xml, 'TxInfAndSts').map((t) => ({
    stsId: first(t, 'StsId'),
    orgnlInstrId: first(t, 'OrgnlInstrId'),
    endToEndId: first(t, 'OrgnlEndToEndId'),
    txSts: first(t, 'TxSts'),
    reason: first(first(t, 'Rsn') ?? '', 'Cd'),
    reasonText: first(t, 'AddtlInf'),
    ourRef: first(t, 'AcctSvcrRef'),
  }));
  const counts = {};
  for (const i of items) counts[i.txSts] = (counts[i.txSts] ?? 0) + 1;
  return {
    msgId: first(first(xml, 'GrpHdr') ?? '', 'MsgId'),
    orgnlMsgId: first(grp, 'OrgnlMsgId'),
    groupStatus: first(grp, 'GrpSts'),
    groupReason: first(first(grp, 'Rsn') ?? '', 'Cd'),
    items, counts,
  };
}

export class CreditorInbox extends EventEmitter {
  constructor(dir, pollMs = 1000) {
    super();
    this.dir = dir;
    this.pollMs = pollMs;
    this.reports = new Map(); // file name -> report summary
    this.byE2e = new Map();   // EndToEndId -> [{ code, reason, reportMsgId, at }]
  }

  start() {
    this.timer = setInterval(() => this.scan().catch(() => {}), this.pollMs);
    return this;
  }

  async scan() {
    let names;
    try {
      names = await fs.readdir(this.dir);
    } catch {
      return; // the service hasn't written a report yet
    }
    for (const name of names.filter((n) => n.endsWith('.xml') && !this.reports.has(n))) {
      const xml = await fs.readFile(path.join(this.dir, name), 'utf8');
      const r = readPain014(xml);
      const at = new Date().toISOString();
      this.reports.set(name, { name, at, ...r, items: undefined, itemCount: r.items.length });
      for (const i of r.items) {
        if (!this.byE2e.has(i.endToEndId)) this.byE2e.set(i.endToEndId, []);
        this.byE2e.get(i.endToEndId).push({ code: i.txSts, reason: i.reason, reportMsgId: r.msgId, at });
      }
      if (!this.seeded) continue; // reports already there when the workbench started are history, not news
      const what = r.groupStatus ? `group ${r.groupStatus} ${r.groupReason ?? ''}`
        : Object.entries(r.counts).map(([k, v]) => `${v} ${k}`).join(', ');
      this.emit('event', { kind: 'pain014', text: `pain.014 ${r.msgId} for ${r.orgnlMsgId}: ${what}`, ref: r.msgId });
    }
    this.seeded = true;
  }

  async xml(name) {
    if (!/^[A-Za-z0-9._-]+$/.test(name)) throw new Error('bad name');
    return fs.readFile(path.join(this.dir, name), 'utf8');
  }

  list() {
    return [...this.reports.values()].sort((a, b) => b.at.localeCompare(a.at));
  }
}
