import { performance } from 'node:perf_hooks';
import { randomUUID } from 'node:crypto';
import { mkdir, writeFile } from 'node:fs/promises';
import { resolve, join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { clientNonce, createPinProof, verifyServerProof } from '../src/main/resources/static/pin-proof.mjs';

export const scenarios = ['approve', 'return-resubmit-approve', 'reject', 'return-withdraw'];
const users = ['TEST_MAKER_001', 'TEST_CHECKER_001', 'TEST_CHECKER_002'];
const round = value => Math.round(value * 1000) / 1000;

export function distribution(values) {
  const sorted = [...values].sort((a, b) => a - b);
  const percentile = p => sorted.length ? round(sorted[Math.ceil(p * sorted.length) - 1]) : null;
  return { samples: sorted.length, p50: percentile(.5), p95: percentile(.95), p99: percentile(.99),
    p999: percentile(.999), max: sorted.length ? round(sorted.at(-1)) : null,
    over500ms: sorted.filter(n => n > 500).length };
}

export function endpoint(method, path) {
  return method + ' ' + path.split('?')[0]
    .replace(/(\/confirmations\/(?:returns\/|rejections\/|resubmissions\/)?|\/confirmations\/)\d+(?=\/)/g, '$1{confirmId}')
    .replace(/(\/authorizations\/)\d+(?=\/)/g, '$1{authId}')
    .replace(/(\/notifications\/)\d+(?=\/)/g, '$1{notificationId}');
}

export function summary(samples) {
  const groups = new Map();
  for (const row of samples) {
    if (!groups.has(row.endpoint)) groups.set(row.endpoint, []);
    groups.get(row.endpoint).push(row);
  }
  return { requests: samples.length, errors: samples.filter(r => !r.ok).length,
    latencyMs: distribution(samples.map(r => r.ms)),
    successfulLatencyMs: distribution(samples.filter(r => r.ok).map(r => r.ms)),
    endpoints: [...groups].sort(([a], [b]) => a.localeCompare(b)).map(([name, rows]) => ({ endpoint: name,
      requests: rows.length, errors: rows.filter(r => !r.ok).length,
      statuses: rows.reduce((result, r) => ({ ...result, [r.status]: (result[r.status] || 0) + 1 }), {}),
      latencyMs: distribution(rows.map(r => r.ms)),
      successfulLatencyMs: distribution(rows.filter(r => r.ok).map(r => r.ms)) })) };
}

export function validateSettings({ origin, workers, cycles, mode, isolated, database }) {
  const url = new URL(origin);
  if (!['localhost', '127.0.0.1', '[::1]'].includes(url.hostname) || !['http:', 'https:'].includes(url.protocol)
      || url.username || url.password || url.pathname !== '/' || url.search || url.hash) {
    throw new Error('Only a local HTTP(S) origin is supported.');
  }
  if (isolated !== 'yes' || !/^MC_LOAD_[A-Z0-9]+$/.test(database || '')) {
    throw new Error('Confirm the app uses a disposable MC_LOAD_ database before opting in.');
  }
  if (!Number.isInteger(workers) || workers < 1 || workers > 10 || !Number.isInteger(cycles)
      || cycles < 4 || cycles > 1000 || cycles % 4 !== 0 || !['smoke', 'measure'].includes(mode)) {
    throw new Error('Use smoke/measure, 1-10 workers and 4-1000 journeys divisible by four.');
  }
  return url.origin;
}

const check = condition => { if (!condition) throw new Error('RESPONSE_VALIDATION_FAILED'); };
const success = body => check(body && body.successful !== false);
const sessionHeaders = session => session ? { 'X-Session-Id': String(session.id), Cookie: `MC_SESSION=${session.token}` } : {};

export class Recorder {
  constructor(origin, phase) { this.origin = origin; this.phase = phase; this.rows = []; this.proofComputations = []; }
  async call(scenario, method, path, session, body, validate = success) {
    const startedAt = new Date().toISOString();
    const start = performance.now();
    const row = { scenario, endpoint: endpoint(method, path), startedAt, status: 'network_or_timeout', ok: false };
    try {
      const response = await fetch(new URL(path, this.origin), { method, redirect: 'error', signal: AbortSignal.timeout(30000),
        headers: { ...sessionHeaders(session), ...(body === undefined ? {} : { 'Content-Type': 'application/json' }) },
        body: body === undefined ? undefined : JSON.stringify(body) });
      const text = await response.text();
      row.ms = round(performance.now() - start);
      row.status = response.status;
      const data = JSON.parse(text);
      if (!response.ok || data?.successful === false) {
        const code = typeof data?.code === 'string' && /^[A-Z_]+$/.test(data.code) ? data.code : 'HTTP_OR_BUSINESS_FAILURE';
        throw new Error(code);
      }
      validate(data);
      row.ok = true;
      return { data, headers: response.headers };
    } catch (error) {
      row.ms ??= round(performance.now() - start);
      row.failure = /^[A-Z_]+$/.test(error.message) ? error.message : 'REQUEST_FAILED';
      throw new Error(`${row.endpoint}: ${row.status} ${row.failure}`);
    } finally { this.rows.push(row); }
  }
}

async function login(recorder, username, password) {
  const { data, headers } = await recorder.call('authentication', 'POST', '/api/auth/login', null,
    { username, password, channel: 'WEB' }, d => check(d.userId === username && Number.isSafeInteger(d.sessionId)));
  const token = /MC_SESSION=([^;]+)/.exec(headers.get('set-cookie') || '')?.[1];
  check(Boolean(token));
  return { id: data.sessionId, token };
}

async function logout(recorder, session) {
  await recorder.call('authentication', 'POST', '/api/auth/logout', session, undefined,
    d => check(d.message === 'Logout successful'));
}

function paths(action, id) {
  const base = '/api/confirmations';
  const start = { submit: base, approve: `${base}/approvals`, return: `${base}/returns`, reject: `${base}/rejections`, resubmit: `${base}/resubmissions` }[action];
  const branch = action === 'submit' || action === 'approve' ? `${base}/${id}` : `${start}/${id}`;
  const approval = action === 'approve' ? 'approval-' : '';
  return { start, otp: `${branch}/${approval}otp`, one: `${branch}/${approval}stage-one`, two: `${branch}/${approval}stage-two` };
}

async function action(recorder, scenario, type, session, payload, pin) {
  const started = await recorder.call(scenario, 'POST', paths(type).start, session, payload,
    d => check(Number.isSafeInteger(d.confirmId) && d.confirmId > 0));
  const id = started.data.confirmId;
  const route = paths(type, id);
  const issued = await recorder.call(scenario, 'POST', route.otp, session, undefined,
    d => check(d.successful === true && d.code === 'OTP_ISSUED' && /^\d{6}$/.test(d.demoOtp)));
  await recorder.call(scenario, 'POST', route.one, session, { confirmId: id, otp: issued.data.demoOtp },
    d => check(d.successful === true && d.currentStage === 1));
  const nonce = clientNonce();
  const challenge = await recorder.call(scenario, 'POST', `/api/confirmations/${id}/pin-challenge`, session, { clientNonce: nonce });
  const proofStart = performance.now();
  const proof = await createPinProof(pin, challenge.data, nonce);
  recorder.proofComputations.push({ scenario, ms: round(performance.now() - proofStart) });
  const body = type === 'submit' ? { confirmId: id, tpin: proof.payload, submission: payload } : { tpin: proof.payload };
  const result = await recorder.call(scenario, 'POST', route.two, session, body, d => {
    check(verifyServerProof(proof.serverProof, d.serverProof));
    if (type === 'submit') check(Number.isSafeInteger(d.authId) && d.authId > 0 && d.status === 'P');
    else check(d.successful === true && d.currentStage === 2);
  });
  return result.data;
}

async function queue(recorder, scenario, session, authId, present) {
  await recorder.call(scenario, 'GET', '/api/checker/queue', session, undefined,
    rows => check(Array.isArray(rows) && rows.some(r => r.AUTH_ID === authId) === present));
}

async function journey(recorder, sessions, index, prefix, pin) {
  const kind = scenarios[index % scenarios.length];
  const [maker, checker1, checker2] = sessions;
  const startedAt = new Date().toISOString();
  const start = performance.now();
  await recorder.call(kind, 'GET', '/api/auth/me', maker, undefined, d => check(d.canCheck === false));
  const submission = { serviceId: 1, accountId: 1, amount: 150000,
    businessRef: `${prefix}-${index}`, idempotencyKey: randomUUID() };
  const submitted = await action(recorder, kind, 'submit', maker, submission, pin);
  const authId = submitted.authId;
  await queue(recorder, kind, checker1, authId, true);
  const notifications = await recorder.call(kind, 'GET', '/api/checker/notifications', checker1, undefined,
    rows => check(Array.isArray(rows) && rows.some(n => n.AUTH_ID === authId && !n.READ_AT)));
  const notice = notifications.data.find(n => n.AUTH_ID === authId && !n.READ_AT);
  await recorder.call(kind, 'PATCH', `/api/checker/notifications/${notice.NOTIFICATION_ID}/read`, checker1, undefined,
    d => check(d.status === 'READ'));
  await recorder.call(kind, 'GET', '/api/checker/notifications/unread-count', checker1, undefined,
    d => check(Number.isSafeInteger(d.unreadCount) && d.unreadCount >= 0));
  const payload = () => ({ authId, idempotencyKey: randomUUID(), remarks: 'Disposable workflow latency verification.' });
  if (kind.startsWith('return-')) {
    await action(recorder, kind, 'return', checker1, payload(), pin);
  }
  if (kind === 'return-resubmit-approve') {
    for (const [session, message] of [[maker, 'Maker clarification for this disposable request.'], [checker1, 'Checker acknowledged the requested correction.']]) {
      await recorder.call(kind, 'POST', `/api/authorizations/${authId}/chat`, session, { messageText: message },
        d => check(d.messageText === message));
      await recorder.call(kind, 'GET', `/api/authorizations/${authId}/chat`, session, undefined,
        rows => check(Array.isArray(rows) && rows.some(r => r.messageText === message)));
    }
    await action(recorder, kind, 'resubmit', maker, { ...payload(), amount: 150000, businessRef: null }, pin);
    await queue(recorder, kind, checker1, authId, true);
  }
  let expectedStatus;
  if (kind.endsWith('approve')) {
    await action(recorder, kind, 'approve', checker1, payload(), pin);
    await queue(recorder, kind, checker2, authId, true);
    await action(recorder, kind, 'approve', checker2, payload(), pin);
    expectedStatus = 'A';
  } else if (kind === 'reject') {
    await action(recorder, kind, 'reject', checker1, payload(), pin);
    expectedStatus = 'R';
  } else {
    await recorder.call(kind, 'POST', `/api/authorizations/${authId}/withdraw?idempotencyKey=${randomUUID()}`, maker, undefined,
      d => check(d.successful === true && d.authId === authId && d.status === 'X'));
    expectedStatus = 'X';
  }
  await queue(recorder, kind, checker2, authId, false);
  return { scenario: kind, authId, expectedStatus, startedAt, ms: round(performance.now() - start) };
}

async function metricSnapshot() {
  try {
    const response = await fetch('http://localhost:8084/actuator/prometheus', { signal: AbortSignal.timeout(5000) });
    if (!response.ok) throw new Error('METRICS_UNAVAILABLE');
    return { time: new Date().toISOString(), lines: (await response.text()).split('\n')
      .filter(l => /^(hikaricp_|process_cpu_usage |system_cpu_usage |jvm_gc_pause_seconds)/.test(l)) };
  } catch { return { time: new Date().toISOString(), error: 'METRICS_UNAVAILABLE' }; }
}

async function main() {
  const [origin = 'http://localhost:8083', folder, mode = 'smoke', workersText = '1', cyclesText = '4', authText = '0'] = process.argv.slice(2);
  const workers = Number(workersText), cycles = Number(cyclesText), authCycles = Number(authText);
  validateSettings({ origin, workers, cycles, mode, isolated: process.env.LOAD_TEST_ISOLATED, database: process.env.LOAD_TEST_DATABASE });
  if (!folder || !Number.isInteger(authCycles) || authCycles < 0 || authCycles > 300) throw new Error('Output folder and 0-300 authentication cycles are required.');
  const password = process.env.MC_LOAD_PASSWORD, pin = process.env.MC_LOAD_PIN;
  delete process.env.MC_LOAD_PASSWORD;
  delete process.env.MC_LOAD_PIN;
  if (!password || !/^\d{4,8}$/.test(pin || '')) throw new Error('Supply test password and PIN through the environment.');
  const output = resolve(folder);
  await mkdir(output, { recursive: true });
  const recorder = new Recorder(origin, mode);
  const setup = new Recorder(origin, 'setup');
  const report = { startedAt: new Date().toISOString(), mode, origin, database: process.env.LOAD_TEST_DATABASE,
    pinProtocol: 'PIN-HMAC-SHA-256-v2', pinDerivationIterations: 600000,
    workers, targetJourneys: cycles, authCycles, sharedAccounts: users, amount: 150000, otpRequired: true,
    businessRefPrefix: `WFLOAD-${randomUUID().slice(0,8)}`, scenarios, journeys: [], cleanup: [], metrics: [] };
  const sessions = [];
  let stop = false, metricPending = false, monitor, progress;
  process.on('SIGINT', () => { stop = true; });
  process.on('SIGTERM', () => { stop = true; });
  const save = async () => {
    report.summary = summary(recorder.rows);
    report.journeyLatencyMs = distribution(report.journeys.map(j => j.ms));
    report.clientProofLatencyMs = distribution(recorder.proofComputations.map(p => p.ms));
    report.clientProofComputations = recorder.proofComputations;
    report.journeyScenarios = scenarios.map(name => ({ scenario: name, latencyMs: distribution(report.journeys.filter(j=>j.scenario===name).map(j=>j.ms)) }));
    await writeFile(join(output, 'results.json'), JSON.stringify({ ...report, samples: recorder.rows }, null, 2) + '\n', { mode: 0o600 });
  };
  try {
    // Authentication is a separate serial phase to avoid invalidating shared workflow sessions.
    const authStart = performance.now();
    for (let i = 0; i < authCycles && !stop; i++) {
      const session = await login(recorder, users[i % users.length], password);
      try {
        await recorder.call('authentication', 'GET', '/api/auth/me', session, undefined, d => check(typeof d.canCheck === 'boolean'));
      } finally { await logout(recorder, session); }
      if ((i + 1) % 50 === 0) console.log(JSON.stringify({ authenticationCycles: i + 1 }));
    }
    report.authenticationSeconds = round((performance.now() - authStart) / 1000);
    for (const user of users) sessions.push(await login(setup, user, password));
    for (const session of sessions) await setup.call('pin-enrollment', 'POST', '/api/auth/pin-enrollment', session, { pin },
      data => check(data.successful === true && data.code === 'PIN_ENROLLED'));
    report.workflowStartedAt = new Date().toISOString();
    const start = performance.now();
    const deadline = start + 900000;
    let next = 0;
    report.metrics.push(await metricSnapshot());
    monitor = setInterval(async () => {
      if (metricPending) return;
      metricPending = true;
      try { report.metrics.push(await metricSnapshot()); } finally { metricPending = false; }
    }, 5000);
    progress = setInterval(() => console.log(JSON.stringify({ phase: mode, workers, journeys: report.journeys.length,
      requests: recorder.rows.length, errors: recorder.rows.filter(r=>!r.ok).length, seconds: Math.round((performance.now()-start)/1000) })), 30000);
    await Promise.all(Array.from({ length: workers }, async () => {
      while (!stop && next < cycles && performance.now() < deadline) {
        const index = next++;
        try { report.journeys.push(await journey(recorder, sessions, index, report.businessRefPrefix, pin)); }
        catch (error) { report.error ??= error.message; stop = true; }
      }
    }));
    report.workflowElapsedSeconds = round((performance.now() - start) / 1000);
    report.workflowEndedAt = new Date().toISOString();
    report.complete = !stop && report.journeys.length === cycles;
    if (!report.complete) process.exitCode = 1;
  } catch (error) {
    report.error = error.message;
    report.complete = false;
    process.exitCode = 1;
  } finally {
    clearInterval(monitor);
    clearInterval(progress);
    while (metricPending) await new Promise(resolve => setTimeout(resolve, 10));
    report.metrics.push(await metricSnapshot());
    for (const session of sessions) {
      try {
        await logout(setup, session);
        const response = await fetch(new URL('/api/auth/me', origin), { headers: sessionHeaders(session), signal: AbortSignal.timeout(10000) });
        await response.arrayBuffer();
        report.cleanup.push({ logout: true, revokedStatus: response.status, ok: response.status === 401 });
        if (response.status !== 401) process.exitCode = 1;
      } catch { report.cleanup.push({ ok: false }); process.exitCode = 1; }
    }
    report.finishedAt = new Date().toISOString();
    await save();
    console.log(JSON.stringify({ complete: report.complete, error: report.error, requests: report.summary.requests,
      errors: report.summary.errors, endpoints: report.summary.endpoints.length, httpLatencyMs: report.summary.latencyMs,
      workflowElapsedSeconds: report.workflowElapsedSeconds, journeyLatencyMs: report.journeyLatencyMs,
      cleanupVerified: report.cleanup.every(c=>c.ok), output: join(output, 'results.json') }, null, 2));
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) await main();
