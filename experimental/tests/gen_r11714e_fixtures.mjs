#!/usr/bin/env node
// R117.1.4E TEST-ONLY signed deployment-manifest fixture generator.
// Uses an ephemeral test seed, NOT the project owner key. No private key is written.
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const outDir = path.join(here, 'fixtures');
const seed = crypto.createHash('sha256')
  .update('F18DROID-R117.1.4-TEST-ONLY-ED25519-VECTOR-NOT-OWNER-KEY').digest();
const pkcs8 = Buffer.concat([Buffer.from('302e020100300506032b657004220420', 'hex'), seed]);
const privateKey = crypto.createPrivateKey({ key: pkcs8, format: 'der', type: 'pkcs8' });
const publicKey = crypto.createPublicKey(privateKey).export({ format: 'jwk' });
const pubHex = Buffer.from(publicKey.x, 'base64url').toString('hex');

const base = {
  manifest_version: 1,
  host_apk_sha256: '03e79a09cd6a6eac70456547402a74b90879f3dade21003c8265569ba312c85e',
  experimental_kernel_sha256: 'bfa2a6181e2b178dfd53bcddfafdcdd351ad4f203fc02e2e206a18261c4faca9',
  guest_machine: 'iPhone14,7',
  guest_os_build: '22G100',
  guest_darwin: '24.6.0',
  device_serial: '3B169C00P0B00000',
  guest_generation: 7,
  experiment_purpose: '22G100_EXPERIMENTAL_KERNEL_DEPLOYMENT_REVIEW',
  expires_epoch: 1893456000,
  serial: 1001,
  nonce: 'r11714e-test-manifest-0001',
};

function q(s) { return JSON.stringify(s); }
function canonical(m) {
  return '{'
    + '"manifest_version":' + m.manifest_version
    + ',"host_apk_sha256":' + q(m.host_apk_sha256)
    + ',"experimental_kernel_sha256":' + q(m.experimental_kernel_sha256)
    + ',"guest_machine":' + q(m.guest_machine)
    + ',"guest_os_build":' + q(m.guest_os_build)
    + ',"guest_darwin":' + q(m.guest_darwin)
    + ',"device_serial":' + q(m.device_serial)
    + ',"guest_generation":' + m.guest_generation
    + ',"experiment_purpose":' + q(m.experiment_purpose)
    + ',"expires_epoch":' + m.expires_epoch
    + ',"serial":' + m.serial
    + ',"nonce":' + q(m.nonce)
    + '}';
}
function sign(m) { return crypto.sign(null, Buffer.from(canonical(m), 'utf8'), privateKey).toString('hex'); }
function write(name, m, sig) {
  const out = { ...m, signature: sig || sign(m) };
  fs.writeFileSync(path.join(outDir, name), JSON.stringify(out, null, 2) + '\n');
}
write('deployment_manifest_r11714e.json', base);
write('deployment_manifest_expired.json', { ...base, nonce: 'r11714e-expired', expires_epoch: 1700000000 });
write('deployment_manifest_bad_generation.json', { ...base, nonce: 'r11714e-gen8', guest_generation: 8 });
write('deployment_manifest_bad_host.json', { ...base, nonce: 'r11714e-host', host_apk_sha256: '1'.repeat(64) });
write('deployment_manifest_bad_kernel.json', { ...base, nonce: 'r11714e-kernel', experimental_kernel_sha256: '2'.repeat(64) });
write('deployment_manifest_bad_guest.json', { ...base, nonce: 'r11714e-guest', guest_os_build: '22G101' });
{
  const bad = Buffer.from(sign(base), 'hex');
  bad[0] ^= 1;
  write('deployment_manifest_bad_signature.json', base, bad.toString('hex'));
}
{
  const validSig = sign(base);
  const tampered = { ...base, guest_generation: 8 };
  fs.writeFileSync(path.join(outDir, 'deployment_manifest_payload_tampered.json'),
    JSON.stringify({ ...tampered, signature: validSig }, null, 2) + '\n');
}
// Real fixed 1216 hash vectors for static audit only (still signed by TEST key).
write('deployment_manifest_r11714e_1216_testkey.json', {
  ...base,
  host_apk_sha256: 'e3daa3e6a96f7cc3cce8b41d704eb6ff9dcd46681832694e709c6a65d1e0c7cc',
  experimental_kernel_sha256: '2523da21e459248707c6f92e7666e6d7203bc0a27c5c7ce309fd491c2cbf03e0',
  nonce: 'r11714e-1216-testkey-only',
});
fs.writeFileSync(path.join(outDir, 'public_key_r11714e.hex'), pubHex + '\n');
console.log('test public key: ' + pubHex);
console.log('canonical base: ' + canonical(base));