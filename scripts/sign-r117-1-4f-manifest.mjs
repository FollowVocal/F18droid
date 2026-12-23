#!/usr/bin/env node
// R117.1.4F offline manifest signer/verifier. Takes an external test private key
// path; never writes or embeds the private key. Splits sign and verify modes.
import crypto from 'node:crypto';
import fs from 'node:fs';

const [mode, keyPath, manifestPath, publicHexOrOut] = process.argv.slice(2);
const q = (s) => JSON.stringify(s);
export function canonical(m) {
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
if (mode === 'sign') {
  const fields = JSON.parse(fs.readFileSync(keyPath, 'utf8')); // keyPath holds payload fields in sign mode
  const priv = crypto.createPrivateKey(fs.readFileSync(manifestPath, 'utf8')); // manifestPath is private key PEM here
  const sig = crypto.sign(null, Buffer.from(canonical(fields), 'utf8'), priv).toString('hex');
  const out = { ...fields, signature: sig };
  fs.writeFileSync(publicHexOrOut, JSON.stringify(out, null, 2) + '\n');
  console.log('signed manifest: ' + publicHexOrOut);
} else if (mode === 'verify') {
  const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
  const pubHex = fs.readFileSync(keyPath, 'utf8').trim();
  const pub = crypto.createPublicKey({
    key: { kty: 'OKP', crv: 'Ed25519', x: Buffer.from(pubHex, 'hex').toString('base64url') },
    format: 'jwk',
  });
  const sig = Buffer.from(manifest.signature, 'hex');
  const ok = crypto.verify(null, Buffer.from(canonical(manifest), 'utf8'), pub, sig);
  console.log('ed25519_verify=' + (ok ? 'PASS' : 'FAIL'));
  console.log('public_key_hex=' + pubHex);
  console.log('canonical_sha256=' + crypto.createHash('sha256').update(canonical(manifest)).digest('hex'));
  console.log('manifest_sha256=' + crypto.createHash('sha256').update(fs.readFileSync(manifestPath)).digest('hex'));
  if (!ok) process.exit(1);
} else {
  console.error('usage: sign <fields.json> <private.pem> <out.json> | verify <public.hex> <manifest.json>');
  process.exit(2);
}
