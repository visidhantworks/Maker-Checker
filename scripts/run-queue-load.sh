#!/usr/bin/env bash
# Local development helper: authenticate, run queue reads, then remove the test session.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BASE="${1:-http://localhost:8083}"
WORKERS="${2:-5}"
DURATION="${3:-30}"
USERNAME="${4:-}"

if [[ "${LOAD_TEST_ISOLATED:-}" != "yes" ]]; then
  printf '%s\n' "Set LOAD_TEST_ISOLATED=yes only for your development/test database." >&2
  exit 2
fi
if [[ -z "$USERNAME" ]]; then
  read -r -p "Test checker username: " USERNAME
fi
if [[ -z "${MC_LOAD_PASSWORD:-}" ]]; then
  read -r -s -p "Test checker password (hidden): " MC_LOAD_PASSWORD
  printf '\n'
fi
export MC_LOAD_PASSWORD

node --input-type=module - "$ROOT" "$BASE" "$USERNAME" "$WORKERS" "$DURATION" <<'JS'
import { spawn } from 'node:child_process';
import { mkdtemp, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const [root, base, username, workersText, durationText] = process.argv.slice(2);
const workers = Number(workersText);
const seconds = Number(durationText);
const url = new URL(base);
if (!['localhost', '127.0.0.1', '[::1]'].includes(url.hostname) ||
    !['http:', 'https:'].includes(url.protocol) || url.username || url.password ||
    url.pathname !== '/' || url.search || url.hash) {
  throw new Error('This helper only supports a local HTTP(S) origin.');
}
if (!Number.isInteger(workers) || workers < 1 || workers > 500 ||
    !Number.isInteger(seconds) || seconds < 1 || seconds > 600) {
  throw new Error('Use 1-500 workers and 1-600 seconds.');
}
const password = process.env.MC_LOAD_PASSWORD;
delete process.env.MC_LOAD_PASSWORD;
if (!username || !password) throw new Error('A test checker username and password are required.');
let directory, session, child;
let interrupted = false;
process.on('SIGINT', () => { interrupted = true; child?.kill('SIGINT'); });
process.on('SIGTERM', () => { interrupted = true; child?.kill('SIGTERM'); });

async function request(path, options = {}) {
  return fetch(new URL(path, url), {
    ...options, redirect: 'error', signal: AbortSignal.timeout(10000)
  });
}
function headers() {
  return { 'X-Session-Id': String(session.sessionId), Cookie: 'MC_SESSION=' + session.sessionToken };
}
try {
  console.log('Signing in to the local development app. An existing WEB session may be replaced.');
  const login = await request('/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password, channel: 'WEB' })
  });
  if (login.status !== 200) throw new Error('Login failed (HTTP ' + login.status + '). Check the test credentials.');
  const data = await login.json();
  const cookie = /MC_SESSION=([^;]+)/.exec(login.headers.get('set-cookie') ?? '');
  if (!data.sessionId || !cookie) throw new Error('Login did not return a usable session.');
  session = { sessionId: data.sessionId, sessionToken: cookie[1] };
  const me = await request('/api/auth/me', { headers: headers() });
  if (!me.ok || (await me.json()).canCheck !== true) throw new Error('This account does not have active checker access.');
  if (interrupted) throw new Error('Test interrupted before load generation.');
  directory = await mkdtemp(join(tmpdir(), 'makerchecker-queue-load-'));
  const file = join(directory, 'sessions.json');
  await writeFile(file, JSON.stringify([session]), { mode: 0o600, flag: 'wx' });
  console.log('Reading the checker queue with ' + workers + ' concurrent workers for ' + seconds + ' seconds.');
  child = spawn(process.execPath,
    [join(root, 'scripts/load-baseline.mjs'), url.origin, file, String(workers), String(seconds), 'queue'],
    { env: { ...process.env, LOAD_TEST_ISOLATED: 'yes', LOAD_TEST_REUSE_SESSIONS: 'yes' },
      stdio: ['ignore', 'pipe', 'pipe'] });
  let output = '';
  child.stdout.on('data', chunk => { output += chunk; });
  child.stderr.on('data', chunk => { process.stderr.write(chunk); });
  const exitCode = await new Promise((resolve, reject) => {
    child.once('error', reject);
    child.once('close', resolve);
  });
  if (interrupted || exitCode !== 0) throw new Error('Load run interrupted or failed.');
  const report = JSON.parse(output);
  console.log(JSON.stringify(report, null, 2));
  if (report.errors > 0) process.exitCode = 1;
} catch (error) {
  console.error(error.cause?.code === 'ECONNREFUSED'
    ? 'Cannot connect. Start Spring Boot on ' + url.origin + ' first.'
    : error.message);
  process.exitCode = 1;
} finally {
  if (session) {
    try {
      const logout = await request('/api/auth/logout', { method: 'POST', headers: headers() });
      if (!logout.ok) throw new Error('logout failed');
      console.log('Temporary test session logged out.');
    } catch {
      console.error('Could not verify logout. Sign out of the test account before reusing it.');
      process.exitCode = 1;
    }
  }
  if (directory) await rm(directory, { recursive: true, force: true });
}
JS
