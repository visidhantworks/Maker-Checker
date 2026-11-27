import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { spawn } from 'node:child_process';
import { mkdtemp, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

function run(args, isolated) {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, ['scripts/load-baseline.mjs', ...args], {
      env: { ...process.env, LOAD_TEST_ISOLATED: isolated }, stdio: ['ignore', 'pipe', 'pipe']
    });
    let stdout = '', stderr = '';
    child.stdout.on('data', data => { stdout += data; });
    child.stderr.on('data', data => { stderr += data; });
    child.on('error', reject);
    child.on('close', code => resolve({ code, stdout, stderr }));
  });
}

test('requires isolated acknowledgement and records authenticated requests', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'mc-load-test-'));
  const file = join(dir, 'sessions.json');
  const server = createServer((req, res) => {
    assert.equal(req.url, '/api/auth/me');
    assert.equal(req.headers['x-session-id'], '1');
    assert.equal(req.headers.cookie, 'MC_SESSION=example-token');
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end('{}');
  });
  try {
    await writeFile(file, JSON.stringify([{ sessionId: '1', sessionToken: 'example-token' }]));
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const args = [`http://127.0.0.1:${server.address().port}`, file, '1', '1', 'me'];
    const refused = await run(args, 'no');
    assert.notEqual(refused.code, 0);
    assert.match(refused.stderr, /LOAD_TEST_ISOLATED/);
    const result = await run(args, 'yes');
    assert.equal(result.code, 0, result.stderr);
    const report = JSON.parse(result.stdout);
    assert.ok(report.requests > 0);
    assert.equal(report.errors, 0);
    assert.equal(report.statuses['200'], report.requests);
    assert.ok(report.latencyMs.p95 >= 0);
    assert.doesNotMatch(result.stdout, /example-token/);
  } finally {
    await new Promise(resolve => server.close(resolve));
    await rm(dir, { recursive: true, force: true });
  }
});
