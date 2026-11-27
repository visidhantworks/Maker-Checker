import test from 'node:test';
import assert from 'node:assert/strict';
import { pbkdf2Sync, createHmac } from 'node:crypto';
import { clientNonce, createPinProof, verifyServerProof } from '../src/main/resources/static/pin-proof.mjs';

test('browser proof matches independent Node crypto and rejects tampering', async () => {
  const nonce = clientNonce(), id = clientNonce(), salt = Buffer.alloc(32, 7).toString('base64');
  const challenge = { version: 2, mechanism: 'PIN-HMAC-SHA-256', challengeId: id,
    confirmationId: 42, action: 'APPROVE', clientNonce: nonce, sessionSalt: clientNonce(),
    credentialSalt: salt, iterations: 600000 };
  const result = await createPinProof('1234', challenge, nonce);
  const mac = (key, text) => createHmac('sha256', key).update(text).digest();
  const salted = pbkdf2Sync('1234', Buffer.from(salt, 'base64'), 600000, 32, 'sha256');
  const message = `42.APPROVE.${nonce}.${challenge.sessionSalt}.${id}`;
  assert.equal(result.payload, `v2:${id}:${mac(salted, 'makerchecker/pin-client/v2:' + message).toString('base64')}`);
  assert.ok(verifyServerProof(mac(salted, 'makerchecker/pin-server/v2:' + message).toString('base64'), result.serverProof));
  assert.notEqual((await createPinProof('1234', { ...challenge, sessionSalt: clientNonce() }, nonce)).payload, result.payload);
  assert.equal(verifyServerProof(result.serverProof, Buffer.alloc(32).toString('base64')), false);
  await assert.rejects(createPinProof('1234', { ...challenge, version: 0 }, nonce));
  await assert.rejects(createPinProof('1234', { ...challenge, iterations: 4096 }, nonce));
  await assert.rejects(createPinProof('1234', challenge, clientNonce()));
});
