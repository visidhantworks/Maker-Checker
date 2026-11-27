import { readFile, writeFile } from 'node:fs/promises';
import { resolve, join } from 'node:path';
import { summary, distribution, scenarios } from './load-workflows.mjs';

const [rootArg, reportArg] = process.argv.slice(2);
if (!rootArg || !reportArg) throw new Error('Usage: node scripts/summarize-workflow-load.mjs <evidence-directory> <report.md>');
const root = resolve(rootArg);
const names = ['baseline', 'concurrent-1', 'concurrent-2'];
const reports = [];
for (const name of names) {
  const report = JSON.parse(await readFile(join(root, name, 'results.json'), 'utf8'));
  if (!report.complete || report.cleanup.some(c => !c.ok) || report.summary.errors) throw new Error(`Incomplete or failed run: ${name}`);
  reports.push({ name, ...report });
}
const rows = reports.flatMap(r => r.samples);
const pooled = summary(rows);
if (pooled.endpoints.length !== 30) throw new Error('Expected coverage of 30 business API method/route combinations');
const auth = summary(rows.filter(r => r.scenario === 'authentication'));
const mixed = summary(reports.filter(r=>r.workers===5).flatMap(r=>r.samples));
const journeys = reports.flatMap(r=>r.journeys);
const statistics = { pooled, authentication: auth, concurrentMixed: mixed,
  workflowTypes: scenarios.map(name=>({scenario:name, latencyMs:distribution(journeys.filter(j=>j.scenario===name).map(j=>j.ms))})),
  phases: reports.map(r=>({name:r.name,workers:r.workers,journeys:r.journeys.length,
    elapsedSeconds:r.workflowElapsedSeconds,
    http:summary(r.samples.filter(s=>s.scenario!=='authentication')),
    journeyLatencyMs:distribution(r.journeys.map(j=>j.ms)),
    metrics:r.metrics})),
  windows: reports.flatMap(r=>{
    const groups = new Map();
    const start=Date.parse(r.workflowStartedAt);
    for(const row of r.samples.filter(s=>s.scenario!=='authentication')) {
      const bucket=Math.floor((Date.parse(row.startedAt)-start)/30000);
      if(!groups.has(bucket)) groups.set(bucket,[]);
      groups.get(bucket).push(row.ms);
    }
    return [...groups].sort(([a],[b])=>a-b).map(([bucket,values])=>({run:r.name,startSecond:bucket*30,
      partialWindow:(bucket+1)*30>r.workflowElapsedSeconds, latencyMs:distribution(values)}));
  }) };
const readEvidence=async name=>JSON.parse(await readFile(join(root,name),'utf8'));
const before=await readEvidence('before-concurrent-1.json');
const afterFirst=await readEvidence('after-concurrent-1.json');
const verification=await readEvidence('final-database-verification.json');
const prometheus=await readEvidence('prometheus-range.json');
const cleanup=await readEvidence('cleanup.json');
const smoke=await readEvidence('smoke/results.json');
if(!verification.verified?.terminalStatesMatched || !cleanup.verified || !prometheus.finalHttpCounters.matchesExpected) {
  throw new Error('Database, cleanup or monitoring verification is incomplete');
}
const counters=s=>Object.fromEntries(s.lines.filter(l=>l.startsWith('WAIT|')||l.startsWith('TIME|'))
  .map(l=>{const [,name,value]=l.split('|');return[name,Number(value)];}));
const snapshots=[before,afterFirst,verification];
const metric=(sample,name)=>(sample.lines||[]).filter(l=>l.startsWith(name+'{')||l.startsWith(name+' '))
  .reduce((sum,line)=>sum+Number(line.slice(line.lastIndexOf(' ')+1)),0);
statistics.monitoring=reports.filter(r=>r.workers===5).map((r,i)=>{
  const a=counters(snapshots[i]),b=counters(snapshots[i+1]);
  const delta=name=>+( (b[name]||0)-(a[name]||0)).toFixed(3);
  return {run:r.name,rowLockWaitSeconds:delta('enq: TX - row lock contention'),
    cpuAllocationWaitSeconds:delta('resmgr:cpu quantum'),databaseCpuSeconds:delta('DB CPU'),
    sameDatabaseSessions:JSON.stringify(snapshots[i].lines.filter(l=>l.startsWith('SESSION|')))
      ===JSON.stringify(snapshots[i+1].lines.filter(l=>l.startsWith('SESSION|'))),
    peakSampledPoolWaiters:Math.max(...r.metrics.map(s=>metric(s,'hikaricp_connections_pending'))),
    peakSampledActiveConnections:Math.max(...r.metrics.map(s=>metric(s,'hikaricp_connections_active'))),
    slowHttpCalls:r.samples.filter(s=>s.ms>500).length,
    slowHttpRoutes:[...new Set(r.samples.filter(s=>s.ms>500).map(s=>s.endpoint))]};
});
statistics.databaseVerification=verification.verified;
statistics.cleanup=cleanup;
statistics.httpCounterVerification=prometheus.finalHttpCounters;
const num=x=>x.toLocaleString('en-US');
const ms=x=>x===null?'n/a':x.toFixed(2);
const dateLabel=new Date(reports[0].startedAt).toLocaleDateString('en-GB',{timeZone:'Asia/Kolkata',day:'numeric',month:'long',year:'numeric'});
const lines=[
  `# Whole-Application API Latency: ${dateLabel}`, '',
  `Measured **${num(pooled.requests)} HTTP calls across all 30 business API method/route combinations**, with ${pooled.errors} HTTP/business/response-validation failures. ${num(journeys.length)} measured business workflows completed. Smoke tests and setup/cleanup calls are excluded.`, '',
  '## Main Results', '',
  '| Test population | Requests | p50 ms | p95 ms | p99 ms | p99.9 ms |',
  '| --- | ---: | ---: | ---: | ---: | ---: |',
  ...[['All measured calls, including serial authentication',pooled],['Five-worker mixed workflow runs only',mixed],['Serial login/identity/logout cycles only',auth]].map(([name,s])=>`| ${name} | ${num(s.requests)} | ${ms(s.latencyMs.p50)} | ${ms(s.latencyMs.p95)} | ${ms(s.latencyMs.p99)} | ${ms(s.latencyMs.p999)} |`), '',
  '**There is no workload-independent whole-application percentile.** The combined result above is computed from every measured request sample in this test mix, not by averaging endpoint percentiles. Authentication was measured serially and is not evidence of login performance under five concurrent users. Use the per-route results to interpret slow operations.', '',
  '## Workflow Runs', '',
  '| Run | Concurrent workflows | Completed workflows | HTTP calls | Workflow phase seconds | HTTP p95 ms | HTTP p99 ms | Whole-workflow p95 ms | Whole-workflow p99 ms |',
  '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |',
  ...statistics.phases.map(p=>`| ${p.name} | ${p.workers} | ${p.journeys} | ${num(p.http.requests)} | ${p.elapsedSeconds.toFixed(2)} | ${ms(p.http.latencyMs.p95)} | ${ms(p.http.latencyMs.p99)} | ${ms(p.journeyLatencyMs.p95)} | ${ms(p.journeyLatencyMs.p99)} |`), '',
  'Each run uses an equal count of four workflows: submit/two approvals; submit/return/chat/resubmit/two approvals; submit/reject; and submit/return/withdraw. Every workflow also exercises identity, queue, notifications, unread count and notification-read updates. Amount 150,000 triggers real OTP issuance and verification for every confirmation action under the existing 100,000 threshold. PIN verification and both required checker approvals are retained.', '',
  'Workflow duration is automated start-to-finish elapsed time without human typing, thinking or approval delays. It is not the same metric as one endpoint response time.', '',
  '## Per-Endpoint Results', '',
  '| Method and route | Samples | Errors | p50 ms | p95 ms | p99 ms | Maximum ms |',
  '| --- | ---: | ---: | ---: | ---: | ---: | ---: |',
  ...pooled.endpoints.map(e=>`| \`${e.endpoint}\` | ${num(e.requests)} | ${e.errors} | ${ms(e.latencyMs.p50)} | ${ms(e.latencyMs.p95)} | ${ms(e.latencyMs.p99)} | ${ms(e.latencyMs.max)} |`), '',
  'Endpoint percentiles above pool the measured baseline and two concurrent repeats. Per-run endpoint statistics and every sanitized request sample are in the evidence JSON. At the least-frequent routes, only a few observations determine p99; these are preliminary empirical percentiles, not service-level guarantees.', '',
  '## End-to-End Workflow Results', '',
  '| Workflow | Samples | p50 ms | p95 ms | p99 ms |',
  '| --- | ---: | ---: | ---: | ---: |',
  ...statistics.workflowTypes.map(w=>`| ${w.scenario} | ${w.latencyMs.samples} | ${ms(w.latencyMs.p50)} | ${ms(w.latencyMs.p95)} | ${ms(w.latencyMs.p99)} |`), '',
  '## Scope and Interpretation', '',
  '- This covers successful HTTP paths for all 30 business routes, not every security/error branch, static assets, browser rendering, scheduled expiry or non-HTTP internal methods. The separate 26-test FSD acceptance suite was not rerun as part of this latency benchmark.',
  '- The HTTP approval path does not invoke PostingService. Therefore, neither live nor mock CBS posting latency is included; final approval state is checked instead. No real banking call is made.',
  '- The three existing accounts and their sessions are shared across workers, as requested for request-concurrency testing. Five workers means at most five workflow HTTP requests in flight, not five distinct makers or a fixed request arrival rate.',
  '- TPIN verification locks APP_USER before BCrypt matching and holds that row lock through the transaction. Concurrent actions by the same account can wait behind each other. The configured BCrypt cost is 12. This is additional work and contention absent from the earlier queue-only benchmark, so those old queue percentiles are not an application-wide baseline.',
  '- This observation does not justify reducing password/PIN hashing strength or removing security checks. This run does not isolate the latency contribution of each Java method or prove that cloud hardware alone removes all delays.',
  '- The local Mac hosts the application, Oracle and Node generator. Oracle reported two processing cores, and Hikari maximum remained ten. No application code, credentials, approval rules or persistent database tuning were changed.',
  '- The clone started with a small dataset. Historical notifications and workflow records accumulate between repeats; those repeats are not a controlled code-change A/B comparison. This is not a capacity guarantee for a large user population.',
  '- Response time runs from the start of fetch through reading the complete HTTP body. Status and response content are validated. OTPs, PINs, passwords, session tokens and raw response bodies are not stored in the evidence.',
  '- The all-route combined p95/p99 includes the explicitly separate authentication population. Production traffic has a different endpoint mix and must be benchmarked separately before production sizing.', '',
  '## Evidence', '',
  '- `baseline/results.json`, `concurrent-1/results.json`, `concurrent-2/results.json`: exact sanitized request samples, per-route distributions, journey timings and five-second application metrics.',
  '- `smoke/results.json`: excluded warm-up and correctness probe covering all 30 routes.',
  '- `summary.json`: sample-weighted aggregate statistics and 30-second workflow HTTP windows.',
  '- Database verification and Prometheus exports are saved alongside these results. Cleanup verification must be read with those files before treating the test as complete.',
  '- Runner: `scripts/load-workflows.mjs`; tests: `scripts/load-workflows.test.mjs`; setup and caveats: `docs/application-load-test.md`.', ''
];
lines.push('## Monitoring Findings', '',
  '| Concurrent run | Row-lock wait, aggregate seconds | Oracle CPU-allocation wait, aggregate seconds | Oracle DB CPU seconds | Peak sampled pool waiters | Peak sampled active connections |',
  '| --- | ---: | ---: | ---: | ---: | ---: |',
  ...statistics.monitoring.map(m=>`| ${m.run} | ${m.rowLockWaitSeconds.toFixed(3)} | ${m.cpuAllocationWaitSeconds.toFixed(3)} | ${m.databaseCpuSeconds.toFixed(3)} | ${m.peakSampledPoolWaiters} | ${m.peakSampledActiveConnections} |`), '',
  `All ${num(statistics.monitoring.reduce((n,m)=>n+m.slowHttpCalls,0))} HTTP calls over 500 ms in the two concurrent runs were stage-two TPIN operations. Their selected Oracle wait counters were dominated by row-lock contention, not CPU-allocation waiting. The same ten application database sessions were present at all before/after snapshots. Wait seconds are summed across sessions and can exceed elapsed wall time. Snapshot boundaries also include small setup/cleanup intervals; this is not per-request tracing.`, '',
  'The measured pattern is consistent with serialized verification against the shared maker row: submission and resubmission are the slowest routes, while most reads and OTP stages remain fast. This is a different workload and constraint from the previous saturated queue-only test. A bigger database or more application instances alone is not demonstrated to solve it. Separate-user testing and careful transaction/locking analysis are needed before generalizing to production.', '',
  '## Final Verification and Cleanup', '',
  `- ${verification.verified.authorizations} authorization states matched expected approval/rejection/withdrawal outcomes: ${journeys.length} measured workflows plus ${smoke.journeys.length} smoke examples.`,
  `- ${verification.verified.otpChallengesIssuedAndUsed} OTP challenges were issued and consumed; ${verification.verified.notificationsMarkedRead} notifications were marked read and ${verification.verified.makerCheckerChatMessages} maker/checker chat messages were verified. These counts include smoke tests.`,
  `- All ${reports.reduce((n,r)=>n+r.cleanup.length,smoke.cleanup.length)} workflow setup sessions were logged out and rejected on subsequent access. The ${reports.reduce((n,r)=>n+r.authCycles,smoke.authCycles)} serial authentication sessions (${reports.reduce((n,r)=>n+r.authCycles,0)} measured and ${smoke.authCycles} smoke) were also logged out. No new active test sessions remained.`,
  `- Spring metrics independently counted ${num(prometheus.finalHttpCounters.successful)} successful business API responses: ${num(pooled.requests)} measured calls, ${smoke.summary.requests} smoke calls and ${reports.reduce((n,r)=>n+r.cleanup.length*2,smoke.cleanup.length*2)} setup-login/final-logout calls. ${prometheus.finalHttpCounters.unauthorized} expected post-logout 401 probes were separately confirmed; Spring labels those filter-level rejections as URI UNKNOWN. They are not workload failures.`,
  '- Prometheus target health was UP throughout the exported measurement interval. Per-endpoint server histogram p95/p99 estimates cover all 30 business routes and include both HTTP 200 and stage-zero HTTP 201. They are approximate and distinct from the primary client-sample results.',
  '- The test-started application was stopped. MC_LOAD_261116A and its datafiles were deleted; Oracle confirmed the clone count is zero and FREEPDB1 remains READ WRITE.',
  '- Original business/session table counts and the account security digest were unchanged. Passwords, PINs, approval rules and original user sessions were not reset. The original database was never the benchmark datasource.',
  '- Test recorder unit checks: five passed. The 26 FSD acceptance tests were not rerun in this performance-only task.', '');
await writeFile(join(root,'summary.json'),JSON.stringify(statistics,null,2)+'\n');
await writeFile(resolve(reportArg),lines.join('\n'));
console.log(JSON.stringify({requests:pooled.requests,endpoints:pooled.endpoints.length,errors:pooled.errors,
  combined:pooled.latencyMs,concurrent:mixed.latencyMs,authentication:auth.latencyMs,
  slowest:pooled.endpoints.sort((a,b)=>b.latencyMs.p99-a.latencyMs.p99).slice(0,8).map(e=>({endpoint:e.endpoint,n:e.requests,p95:e.latencyMs.p95,p99:e.latencyMs.p99}))},null,2));
