import { spawn, spawnSync } from 'node:child_process';
import { mkdir, writeFile, readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

const [database, folder, runner = 'scripts/load-workflows.mjs'] = process.argv.slice(2);
if (!/^MC_LOAD_[A-Z0-9]+$/.test(database || '') || !folder) throw new Error('Disposable database and output directory required');
await mkdir(folder, { recursive: true });
function snapshot() {
  const sql = `set heading off feedback off pages 0 lines 300 trimspool on
whenever sqlerror exit failure
alter session set container=${database};
select 'CONNECTION|'||c.name||'|'||s.sid||'|'||s.serial# from v$session s join v$containers c on c.con_id=s.con_id where s.username='MAKER_CHECKER' and s.program='JarLauncher';
select 'WAIT|'||e.event||'|'||sum(e.time_waited_micro)/1000000 from v$session_event e join v$session s on s.sid=e.sid where s.username='MAKER_CHECKER' and s.program='JarLauncher' and e.event in ('resmgr:cpu quantum','enq: TX - row lock contention','log file sync') group by e.event;
select 'TIME|'||t.stat_name||'|'||sum(t.value)/1000000 from v$sess_time_model t join v$session s on s.sid=t.sid where s.username='MAKER_CHECKER' and s.program='JarLauncher' and t.stat_name in ('DB CPU','DB time') group by t.stat_name;
select 'DATA|'||auth_id||'|'||auth_status from maker_checker.corpauth where business_ref like 'WFLOAD-%';
select 'ACTIVE_NEW_SESSIONS|'||count(*) from maker_checker.user_session where session_id>1059 and session_status='ACTIVE';
alter session set container=FREEPDB1;
select 'ORIGINAL_COUNTS|'||(select count(*) from maker_checker.corpauth)||'|'||(select count(*) from maker_checker.confirm_request)||'|'||(select count(*) from maker_checker.user_session) from dual;
select 'ORIGINAL_SECURITY|'||standard_hash(listagg(user_id||':'||user_status||':'||failed_tpin_attempts||':'||tpin_hash||':'||password_hash,'|') within group(order by user_id),'SHA256') from maker_checker.app_user;
exit
`;
  const result = spawnSync('docker', ['exec', '-i', 'oracle-free', 'sqlplus', '-s', '/', 'as', 'sysdba'], { input: sql, encoding: 'utf8', timeout: 30000 });
  if (result.status !== 0 || /ORA-|SP2-/.test(result.stdout)) throw new Error('Database snapshot failed');
  return { time: new Date().toISOString(), lines: result.stdout.split('\n').map(s => s.trim()).filter(Boolean) };
}
const initial = snapshot();
if (!initial.lines.some(line => line.startsWith(`CONNECTION|${database}|`))) throw new Error('No verified application connection to the clone');
await writeFile(resolve(folder, 'initial.json'), JSON.stringify(initial, null, 2));
for (const [name, workers, cycles, auth] of [['baseline', 1, 40, 200], ['concurrent-1', 5, 400, 0], ['concurrent-2', 5, 400, 0]]) {
  await writeFile(resolve(folder, `before-${name}.json`), JSON.stringify(snapshot(), null, 2));
  await new Promise((done, fail) => {
    const child = spawn(process.execPath, [runner, 'http://localhost:8083', resolve(folder, name), 'measure', String(workers), String(cycles), String(auth)],
      { stdio: 'inherit', env: { ...process.env, LOAD_TEST_ISOLATED: 'yes', LOAD_TEST_DATABASE: database } });
    child.on('error', fail);
    child.on('exit', code => code === 0 ? done() : fail(new Error(`Load run failed: ${name}`)));
  });
  await writeFile(resolve(folder, `after-${name}.json`), JSON.stringify(snapshot(), null, 2));
}
const final = snapshot();
for (const prefix of ['ORIGINAL_COUNTS|', 'ORIGINAL_SECURITY|']) {
  if (initial.lines.find(line => line.startsWith(prefix)) !== final.lines.find(line => line.startsWith(prefix))) throw new Error('Original database changed');
}
if (!final.lines.includes('ACTIVE_NEW_SESSIONS|0')) throw new Error('Test sessions remain active');
const actual = new Map(final.lines.filter(l => l.startsWith('DATA|')).map(l => l.split('|').slice(1)));
let journeys = 0;
for (const name of ['baseline', 'concurrent-1', 'concurrent-2']) {
  const report = JSON.parse(await readFile(resolve(folder, name, 'results.json'), 'utf8'));
  if (!report.complete || report.summary.errors || report.cleanup.some(c => !c.ok)) throw new Error('Incomplete run');
  for (const journey of report.journeys) {
    if (actual.get(String(journey.authId)) !== journey.expectedStatus) throw new Error('Workflow database state mismatch');
    journeys++;
  }
}
final.verified = { measuredJourneys: journeys, expectedStatesMatched: true, originalUnchanged: true, testSessionsEnded: true };
await writeFile(resolve(folder, 'verified.json'), JSON.stringify(final, null, 2));
console.log(JSON.stringify(final.verified));
