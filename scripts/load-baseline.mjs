import { readFile } from 'node:fs/promises';
import { performance } from 'node:perf_hooks';

const usage = 'Usage: node scripts/load-baseline.mjs <base-url> <sessions.json> <concurrency> <seconds> [me|queue]';
const [base, file, concurrencyArg, secondsArg, scenario = 'me'] = process.argv.slice(2);
const concurrency = Number(concurrencyArg);
const seconds = Number(secondsArg);
if (!base || !file || !Number.isInteger(concurrency) || concurrency < 1 || concurrency > 500 ||
    !Number.isInteger(seconds) || seconds < 1 || seconds > 600 || !['me', 'queue'].includes(scenario)) {
  throw new Error(usage);
}
const url = new URL(base);
if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash || url.pathname !== '/') {
  throw new Error('Base URL must be an HTTP(S) origin without credentials, path, query or fragment.');
}
if (process.env.LOAD_TEST_ISOLATED !== 'yes') {
  throw new Error('Set LOAD_TEST_ISOLATED=yes only after confirming the target and database are isolated test environments.');
}
const sessions = JSON.parse(await readFile(file, 'utf8'));
const reuseSessions = process.env.LOAD_TEST_REUSE_SESSIONS === 'yes';
if (!Array.isArray(sessions) || sessions.length < 1 || (!reuseSessions && sessions.length < concurrency) || sessions.some(s =>
  !s || !/^\d+$/.test(String(s.sessionId)) || typeof s.sessionToken !== 'string' ||
  !/^[A-Za-z0-9._~-]+$/.test(s.sessionToken))) {
  throw new Error('Provide at least one valid {"sessionId":"...","sessionToken":"..."} per worker.');
}
if (new Set(sessions.map(s => String(s.sessionId))).size !== sessions.length) {
  throw new Error('Session IDs must be unique.');
}
const path = scenario === 'queue' ? '/api/checker/queue' : '/api/auth/me';
const start = performance.now();
const deadline = start + seconds * 1000;
const latencies = [];
const statuses = {};
let errors = 0;
async function worker(session) {
  while (performance.now() < deadline) {
    const began = performance.now();
    try {
      const response = await fetch(new URL(path, url), {
        headers: { 'X-Session-Id': String(session.sessionId), Cookie: `MC_SESSION=${session.sessionToken}` },
        redirect: 'error', signal: AbortSignal.timeout(10000)
      });
      await response.arrayBuffer();
      statuses[response.status] = (statuses[response.status] || 0) + 1;
      if (!response.ok) errors++;
    } catch {
      statuses.network_or_timeout = (statuses.network_or_timeout || 0) + 1;
      errors++;
    }
    latencies.push(performance.now() - began);
  }
}
await Promise.all(Array.from({ length: concurrency }, (_, index) => worker(sessions[index % sessions.length])));
const elapsed = (performance.now() - start) / 1000;
latencies.sort((a, b) => a - b);
const percentile = p => latencies.length ? Math.round(latencies[Math.ceil(p * latencies.length) - 1] * 100) / 100 : null;
console.log(JSON.stringify({ scenario, concurrency, uniqueSessions: Math.min(concurrency, sessions.length), elapsedSeconds: +elapsed.toFixed(2), requests: latencies.length,
  requestsPerSecond: +(latencies.length / elapsed).toFixed(2), errors, statuses,
  latencyMs: { p50: percentile(0.5), p95: percentile(0.95), p99: percentile(0.99) } }, null, 2));
