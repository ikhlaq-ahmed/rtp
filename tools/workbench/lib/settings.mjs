// The local service's connection settings, kept in the project's .env (gitignored), which the service's local
// profile reads at start (LocalDatabase). Passwords are written but never read back out to the browser.
import fs from 'node:fs/promises';
import { readFileSync } from 'node:fs';

export const DB_FIELDS = { vendor: 'RTP_DB_VENDOR', host: 'RTP_DB_HOST', port: 'RTP_DB_PORT', name: 'RTP_DB_NAME',
  user: 'RTP_DB_USER', password: 'RTP_DB_PASSWORD', poolSize: 'RTP_DB_POOL_SIZE' };
export const MQ_FIELDS = { transport: 'RTP_MQ_TRANSPORT', host: 'RTP_MQ_HOST', port: 'RTP_MQ_PORT', queueManager: 'RTP_MQ_QUEUE_MANAGER',
  channel: 'RTP_MQ_CHANNEL', user: 'RTP_MQ_USER', password: 'RTP_MQ_PASSWORD', cipherSuite: 'RTP_MQ_CIPHER_SUITE',
  pain001Queue: 'RTP_MQ_PAIN001_QUEUE', pain002Queue: 'RTP_MQ_PAIN002_QUEUE', dlqL1: 'RTP_MQ_DLQ_L1', dlqL2: 'RTP_MQ_DLQ_L2' };

const VENDORS = ['h2', 'postgresql', 'mysql', 'sqlserver'];
const TRANSPORTS = ['embedded', 'ibmmq'];

/** KEY=VALUE pairs of a .env text (comments and blank lines skipped). */
export function parseEnv(text) {
  const out = {};
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith('#')) continue;
    const eq = line.indexOf('=');
    if (eq < 1) continue;
    let v = line.slice(eq + 1).trim();
    if (v.length >= 2 && ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'")))) v = v.slice(1, -1);
    out[line.slice(0, eq).trim()] = v;
  }
  return out;
}

/** Sets keys in place, keeping every comment and every other line; new keys go at the end. null removes a key. */
export function updateEnv(text, changes) {
  const lines = text.split(/\r?\n/);
  const done = new Set();
  const out = [];
  for (const line of lines) {
    const m = /^\s*([A-Z0-9_]+)\s*=/.exec(line);
    if (m && m[1] in changes) {
      done.add(m[1]);
      if (changes[m[1]] !== null) out.push(`${m[1]}=${changes[m[1]]}`);
      continue;
    }
    out.push(line);
  }
  const added = Object.entries(changes).filter(([k, v]) => !done.has(k) && v !== null);
  if (added.length) {
    while (out.length && out.at(-1).trim() === '') out.pop();
    out.push('', ...added.map(([k, v]) => `${k}=${v}`));
  }
  return out.join('\n').replace(/\n*$/, '\n');
}

const clean = (v) => {
  const s = String(v ?? '').trim();
  if (/[\r\n]/.test(s)) throw new Error('Settings cannot contain line breaks');
  return s;
};

export class Settings {
  constructor(file) {
    this.file = file;
  }

  async #read() {
    try { return await fs.readFile(this.file, 'utf8'); } catch { return ''; }
  }

  /** Everything but the passwords; says whether each password is set. */
  async view() {
    const env = parseEnv(await this.#read());
    const pick = (fields) => {
      const o = {};
      for (const [k, key] of Object.entries(fields)) if (k !== 'password') o[k] = env[key] ?? '';
      o.passwordSet = Boolean(env[fields.password]);
      return o;
    };
    const db = pick(DB_FIELDS);
    db.vendor ||= 'h2';
    const mq = pick(MQ_FIELDS);
    mq.transport ||= 'embedded';
    return { db, mq, file: this.file };
  }

  /** The stored password, for a connection test when the form left the field empty. Never sent to the browser. */
  async password(kind) {
    const env = parseEnv(await this.#read());
    return env[(kind === 'mq' ? MQ_FIELDS : DB_FIELDS).password] ?? '';
  }

  /** Writes one group. An empty password keeps the stored one; clearPassword removes it. */
  async save(kind, values) {
    const fields = kind === 'mq' ? MQ_FIELDS : DB_FIELDS;
    if (kind === 'db' && values.vendor && !VENDORS.includes(values.vendor)) throw new Error(`Database must be one of ${VENDORS.join(', ')}`);
    if (kind === 'mq' && values.transport && !TRANSPORTS.includes(values.transport)) throw new Error(`Transport must be one of ${TRANSPORTS.join(', ')}`);
    if (values.port && !/^\d{1,5}$/.test(String(values.port))) throw new Error('Port must be a number');
    const changes = {};
    for (const [k, key] of Object.entries(fields)) {
      if (k === 'password') {
        if (values.clearPassword) changes[key] = '';
        else if (values.password) changes[key] = clean(values.password);
      } else if (k in values) {
        changes[key] = clean(values[k]);
      }
    }
    await fs.writeFile(this.file, updateEnv(await this.#read(), changes));
    return this.view();
  }
}

/** Maven profiles for a restart: IBM MQ needs the client on the classpath (-Pibmmq). */
export function serviceProfiles(envFile) {
  let env = {};
  try { env = parseEnv(readFileSync(envFile, 'utf8')); } catch { /* no .env: defaults */ }
  return env.RTP_MQ_TRANSPORT === 'ibmmq' ? 'local,ibmmq' : 'local';
}
