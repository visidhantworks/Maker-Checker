const encoder = new TextEncoder();
const decode = text => Uint8Array.from(atob(text), c => c.charCodeAt(0));
const encode = bytes => btoa(String.fromCharCode(...bytes));
const randomValue = /^[A-Za-z0-9_-]{43}$/;
const mac = async (key, text) => {
  const imported = await crypto.subtle.importKey('raw', key, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', imported, encoder.encode(text)));
};

export function clientNonce() {
  return encode(crypto.getRandomValues(new Uint8Array(32))).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '');
}

// No PIN, key or proof is placed in browser storage or logged.
export async function createPinProof(pin, challenge, nonce) {
  if (!/^\d{4,8}$/.test(pin) || challenge.version !== 2 || challenge.mechanism !== 'PIN-HMAC-SHA-256'
      || !randomValue.test(challenge.challengeId) || !randomValue.test(challenge.sessionSalt)
      || !randomValue.test(nonce) || challenge.clientNonce !== nonce
      || !Number.isSafeInteger(challenge.confirmationId) || challenge.confirmationId <= 0
      || !['SUBMIT', 'APPROVE', 'RETURN', 'REJECT', 'RESUBMIT'].includes(challenge.action)) {
    throw new Error('Invalid PIN confirmation');
  }
  const { iterations } = challenge;
  const salt = decode(challenge.credentialSalt);
  if (!Number.isInteger(iterations) || iterations < 600000 || iterations > 1000000 || salt.length !== 32) {
    throw new Error('Invalid PIN challenge');
  }
  const key = await crypto.subtle.importKey('raw', encoder.encode(pin), 'PBKDF2', false, ['deriveBits']);
  const salted = new Uint8Array(await crypto.subtle.deriveBits(
    { name: 'PBKDF2', hash: 'SHA-256', salt, iterations }, key, 256));
  try {
    const transcript = [challenge.confirmationId, challenge.action, nonce, challenge.sessionSalt, challenge.challengeId].join('.');
    return { payload: `v2:${challenge.challengeId}:${encode(await mac(salted, 'makerchecker/pin-client/v2:' + transcript))}`,
      serverProof: encode(await mac(salted, 'makerchecker/pin-server/v2:' + transcript)) };
  } finally {
    salted.fill(0);
  }
}

export function verifyServerProof(expected, actual) {
  if (typeof actual !== 'string' || actual.length !== 44) return false;
  try {
    const left = decode(expected), right = decode(actual);
    if (left.length !== 32 || right.length !== 32) return false;
    let difference = 0;
    for (let i = 0; i < 32; i++) difference |= left[i] ^ right[i];
    return difference === 0;
  } catch { return false; }
}
