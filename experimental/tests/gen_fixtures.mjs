#!/usr/bin/env node
// R117.1.4 TEST-ONLY fixture generator.
// Derives an ephemeral Ed25519 keypair from a public test seed. This key is NOT
// the project owner key; private key material is never written to disk or repo.
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const outDir = path.join(here, 'fixtures');
fs.mkdirSync(outDir, { recursive: true });

const seed = crypto.createHash('sha256')
  .update('F18DROID-R117.1.4-TEST-ONLY-ED25519-VECTOR-NOT-OWNER-KEY').digest();
const pkcs8 = Buffer.concat([Buffer.from('302e020100300506032b657004220420', 'hex'), seed]);
const privateKey = crypto.createPrivateKey({ key: pkcs8, format: 'der', type: 'pkcs8' });
const publicJwk = crypto.createPublicKey(privateKey).export({ format: 'jwk' });
const pubBytes = Buffer.from(publicJwk.x, 'base64url');
if (pubBytes.length !== 32) throw new Error('bad test public key');
fs.writeFileSync(path.join(outDir, 'public_key.hex'), pubBytes.toString('hex') + '\n');

const KERNEL_SHA = 'a'.repeat(64);
const HOST_SHA = 'b'.repeat(64);
const basePayload = {
  version: 1,
  purpose: '22G100_H4_MINIMAL_BRINGUP',
  machine: 'iPhone14,7',
  os_build: '22G100',
  darwin: '24.6.0',
  kernel_build_sha256: KERNEL_SHA,
  experiment_generation: 7,
  serial: 4242,
  nonce: 'test-nonce-0007',
  issued_at: '2026-12-20T00:00:00Z',
  not_before: '2026-12-20T00:00:00Z',
  expires_at: '2027-01-20T00:00:00Z',
  permissions: ['H4_BRINGUP', 'HCI_RESET_ONLY', 'RECORD_LOGS'],
};

function canonical(p) {
  return '{'
    + `"version":1`
    + `,"purpose":${JSON.stringify(p.purpose)}`
    + `,"machine":${JSON.stringify(p.machine)}`
    + `,"os_build":${JSON.stringify(p.os_build)}`
    + `,"darwin":${JSON.stringify(p.darwin)}`
    + `,"kernel_build_sha256":${JSON.stringify(p.kernel_build_sha256)}`
    + `,"experiment_generation":${p.experiment_generation}`
    + `,"serial":${p.serial}`
    + `,"nonce":${JSON.stringify(p.nonce)}`
    + `,"issued_at":${JSON.stringify(p.issued_at)}`
    + `,"not_before":${JSON.stringify(p.not_before)}`
    + `,"expires_at":${JSON.stringify(p.expires_at)}`
    + `,"permissions":["H4_BRINGUP","HCI_RESET_ONLY","RECORD_LOGS"]}`
    ;
}

function signPayload(p) {
  const cp = Buffer.from(canonical(p), 'utf8');
  return crypto.sign(null, cp, privateKey).toString('base64');
}

function envelope(p, sigBase64, mutate) {
  const payload = { ...p };
  if (mutate) mutate(payload);
  return JSON.stringify({ payload, signature: sigBase64 }, null, 2) + '\n';
}

function write(name, text) {
  fs.writeFileSync(path.join(outDir, name), text);
}

const goodSig = signPayload(basePayload);
write('token_valid.json', envelope(basePayload, goodSig));

// Signature does not cover the envelope: payload modified after signing.
write('token_tampered_payload.json', envelope(basePayload, goodSig, (p) => { p.machine = 'iPhone14,8'; }));

// Flip first byte of the valid signature.
const badSigBytes = Buffer.from(goodSig, 'base64');
badSigBytes[0] ^= 1;
write('token_bad_signature.json', envelope(basePayload, badSigBytes.toString('base64')));

function signedVariant(name, changes) {
  const p = { ...basePayload, ...changes };
  write(name, envelope(p, signPayload(p)));
}
signedVariant('token_machine_mismatch.json', { machine: 'iPhone14,8', nonce: 'test-nonce-mach' });
signedVariant('token_build_mismatch.json', { os_build: '24B156', nonce: 'test-nonce-bld' });
signedVariant('token_darwin_mismatch.json', { darwin: '24.5.0', nonce: 'test-nonce-darw' });
signedVariant('token_kernel_mismatch.json', { kernel_build_sha256: 'c'.repeat(64), nonce: 'test-nonce-kern' });
signedVariant('token_generation_mismatch.json', { experiment_generation: 8, nonce: 'test-nonce-gen8' });
signedVariant('token_expired.json', {
  issued_at: '2026-12-01T00:00:00Z', not_before: '2026-12-01T00:00:00Z',
  expires_at: '2026-12-22T00:00:00Z', nonce: 'test-nonce-expd',
});
signedVariant('token_not_yet_valid.json', {
  issued_at: '2026-12-22T00:00:00Z', not_before: '2026-12-25T00:00:00Z',
  expires_at: '2027-01-20T00:00:00Z', nonce: 'test-nonce-future',
});
signedVariant('token_revoked.json', { serial: 9001, nonce: 'test-nonce-revk' });

// Permission escalation: signature is valid, parser must reject the extra permission.
{
  const p = { ...basePayload, nonce: 'test-nonce-perm' };
  const cp = canonical(p).replace('"RECORD_LOGS"]', '"RECORD_LOGS","BLE_SCAN"]');
  const sig = crypto.sign(null, Buffer.from(cp, 'utf8'), privateKey).toString('base64');
  write('token_permission_escalation.json', envelope(p, sig, (q) => {
    q.permissions = ['H4_BRINGUP', 'HCI_RESET_ONLY', 'RECORD_LOGS', 'BLE_SCAN'];
  }));
}
// Unknown field and type error.
write('token_unknown_field.json', envelope(basePayload, goodSig, (p) => { p.extra_field = 'x'; }));
write('token_type_error.json', envelope(basePayload, goodSig, (p) => { p.version = '1'; }));
// Duplicate JSON key at envelope payload level.
{
  const obj = JSON.parse(envelope(basePayload, goodSig));
  const payloadText = JSON.stringify(obj.payload);
  const dup = payloadText.slice(0, -1) + ',"serial":4242}';
  write('token_duplicate_key.json', `{"payload":${dup},"signature":${JSON.stringify(obj.signature)}}\n`);
}
write('token_corrupted.json', '{"payload":{"version":1,"purpose":');

write('revocation_serial.json', JSON.stringify({ revoked_serials: [4242], all: false }) + '\n');
write('revocation_all.json', JSON.stringify({ revoked_serials: [], all: true }) + '\n');
write('revocation_invalid.json', '{"revoked_serials":"bad","all":false}\n');

const manifestBase = {
  experimental: true,
  target_machine: 'iPhone14,7',
  target_os_build: '22G100',
  target_darwin: '24.6.0',
  kernel_sha256: KERNEL_SHA,
  host_sha256: HOST_SHA,
  production_h4_gate: false,
  experimental_h4_default: false,
  token_required: true,
};
write('manifest_exp.json', JSON.stringify(manifestBase, null, 2) + '\n');
write('manifest_prod.json', JSON.stringify({ ...manifestBase, experimental: false }, null, 2) + '\n');
write('manifest_unknown.json', JSON.stringify({ ...manifestBase, extra: true }, null, 2) + '\n');
write('manifest_bad_kernel.json', JSON.stringify({ ...manifestBase, kernel_sha256: 'd'.repeat(64) }, null, 2) + '\n');
write('fixture_meta.json', JSON.stringify({
  test_only: true,
  owner_key: false,
  note: 'Generated from an ephemeral test seed; not an owner key and not a real authorization token.',
  kernel_sha256: KERNEL_SHA,
  host_sha256: HOST_SHA,
  generation: 7,
  serial: 4242,
  now_epoch: 1798027200,
}, null, 2) + '\n');
console.log('fixtures written to ' + outDir);