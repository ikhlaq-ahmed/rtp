#!/usr/bin/env node
// Command-line front end for the resilience drills (the same ones as the dashboard's Resilience tab).
//   node tools/workbench/scripts/crash-drill.mjs <partial-transfer | kill-ingest | kill-decisions | kill-in-flight> [--rtps=N]
// Needs the service (./mvnw -Plocal spring-boot:run) and the workbench running, and JAVA_HOME set for the restart.
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { DRILLS, runDrill } from '../lib/drills.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const args = process.argv.slice(2);
const id = args.find((a) => !a.startsWith('--'));
const drill = DRILLS.find((d) => d.id === id);
if (!drill) {
  console.log(`Usage: node tools/workbench/scripts/crash-drill.mjs <${DRILLS.map((d) => d.id).join(' | ')}> [--rtps=N]`);
  process.exit(2);
}
const rtps = Number(args.find((a) => a.startsWith('--rtps='))?.split('=')[1] ?? drill.defaultRtps);
const time = () => new Date().toLocaleTimeString('en-GB');
console.log(`${time()}  ${drill.title}\n         ${drill.proves}\n`);
let failures;
try {
  failures = await runDrill(id, {
    rtps, root, javaHome: process.env.JAVA_HOME,
    appUrl: process.env.APP_URL ?? 'http://localhost:8080',
    workbenchUrl: process.env.WORKBENCH_URL ?? 'http://localhost:8090',
    waitMs: Number(process.env.DRILL_WAIT_MS ?? 240000),
    report: (e) => console.log(e.kind === 'check' ? `  ${e.ok ? 'PASS' : 'FAIL'}  ${e.text}` : e.kind === 'note' ? `  note  ${e.text}` : `${time()}  ${e.text}`),
  });
} catch (e) {
  console.log(`  FAIL  ${e.message}`);
  failures = 1;
}
console.log(failures ? `\n${failures} check(s) failed` : '\nAll checks passed');
process.exit(failures ? 1 : 0);
