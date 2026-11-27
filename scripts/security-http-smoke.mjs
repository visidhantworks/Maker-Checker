import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';

const origin = process.argv[2];
const output = process.argv[3];
const url = new URL(origin);
assert(['127.0.0.1', 'localhost'].includes(url.hostname));
assert.equal(process.env.LOAD_TEST_ISOLATED, 'yes');
assert.match(process.env.LOAD_TEST_DATABASE ?? '', /^MC_LOAD_[A-Z0-9]+$/);
const password = process.env.MC_LOAD_PASSWORD;
delete process.env.MC_LOAD_PASSWORD;
assert(password && output);
const sessions = [];
let checks = 0;
async function call(path, method, session, body, expected = 200) {
  const response = await fetch(new URL(path, origin), {
    method, signal: AbortSignal.timeout(15000), redirect: 'error',
    headers: { ...(session ? { 'X-Session-Id': String(session.id), Cookie: session.cookie } : {}),
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }) },
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  const data = await response.json();
  assert.equal(response.status, expected, `${method} ${path}: ${data.code ?? 'unexpected status'}`);
  assert.equal(response.headers.get('cache-control'), 'no-store');
  if (expected >= 400) {
    assert.equal(typeof data.code, 'string');
    assert.match(data.correlationId, /^[a-f0-9-]{36}$/);
    assert(!JSON.stringify(data).includes('ORA-'));
  }
  checks++;
  return { response, data };
}
async function login(username) {
  const { response, data } = await call('/api/auth/login', 'POST', null, { username, password, channel: 'WEB' });
  const cookie = response.headers.get('set-cookie');
  assert(cookie.includes('HttpOnly') && cookie.includes('SameSite=Strict'));
  const session = { id: data.sessionId, cookie: cookie.split(';')[0] };
  sessions.push(session);
  return session;
}
try {
  await call('/api/backoffice/rule-changes', 'GET', null, undefined, 401);
  await call('/api/auth/login', 'POST', null, { username: 'TEST_MAKER_001', password: 'invalid', channel: 'WEB' }, 401);
  const maker = await login('TEST_CHECKER_002');
  const checker = await login('TEST_MAKER_001');
  const ordinary = await login('TEST_CHECKER_001');
  await call('/api/backoffice/rule-changes', 'GET', ordinary, undefined, 403);
  const { data } = await call('/api/backoffice/rule-changes', 'POST', maker,
    { ruleId: Number(process.env.MC_RULE_ID), stageOrder: Number(process.env.MC_STAGE_ORDER), requiredCount: Number(process.env.MC_NEW_COUNT) });
  await call(`/api/backoffice/rule-changes/${data.changeId}/decision`, 'POST', maker, { approve: true }, 403);
  await call(`/api/backoffice/rule-changes/${data.changeId}/decision`, 'POST', checker, { approve: false });
  await call(`/api/backoffice/rule-changes/${data.changeId}/decision`, 'POST', checker, { approve: true }, 409);
  await call('/api/auth/password', 'POST', checker, { currentPassword: 'invalid', newPassword: 'unused-test-password' }, 403);
  await call('/api/auth/me', 'GET', checker);
} finally {
  for (const session of sessions) {
    await call('/api/auth/logout', 'POST', session);
    await call('/api/auth/me', 'GET', session, undefined, 401);
  }
}
await writeFile(output, JSON.stringify({ passed: true, checks, database: process.env.LOAD_TEST_DATABASE,
  verified: ['missing session', 'invalid login', 'role isolation', 'separate approval', 'stale decision',
    'password-change rejection', 'safe correlated errors', 'cookie flags', 'logout revocation'] }, null, 2) + '\n');
console.log(JSON.stringify({ passed: true, checks }));
