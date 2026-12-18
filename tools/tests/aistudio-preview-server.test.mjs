import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';

import {
  createPreviewServer,
  generateSigningKeystore,
  inspectApkStatus,
  renderPreviewHtml,
} from '../aistudio-preview-server.mjs';

test('inspectApkStatus reports building state when no APK exists', () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ts3-preview-empty-'));
  try {
    const status = inspectApkStatus([path.join(tmpDir, 'missing.apk')]);
    assert.equal(status.ready, false);
    assert.equal(status.filePath, null);
    const html = renderPreviewHtml(status);
    assert.match(html, /http-equiv="refresh"/);
    assert.doesNotMatch(html, /\/download\/app-debug\.apk/);

    const sourceReadyHtml = renderPreviewHtml(status, { backgroundBuildActive: false });
    assert.match(sourceReadyHtml, /Android 源码已就绪 · Source Ready/);
    assert.match(sourceReadyHtml, /SIGNING_KEYSTORE_BASE64/);
    assert.doesNotMatch(sourceReadyHtml, /http-equiv="refresh"/);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('generateSigningKeystore creates valid PKCS#12 payload and cleans up temp files', () => {
  const generated = generateSigningKeystore();
  assert.equal(generated.alias, 'release');
  assert.equal(generated.storePassword, 'android');
  assert.match(generated.certificateSha256, /^[0-9a-f]{64}$/);
  assert.doesNotMatch(generated.keystoreBase64, /\s/);

  const p12Buffer = Buffer.from(generated.keystoreBase64, 'base64');
  assert.equal(p12Buffer.length, generated.sizeBytes);
  assert.ok(p12Buffer.length > 1000);

  const verifyDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ts3-verify-p12-'));
  try {
    const p12Path = path.join(verifyDir, 'check.p12');
    fs.writeFileSync(p12Path, p12Buffer);
    const certOutput = execFileSync(
      'openssl',
      ['pkcs12', '-in', p12Path, '-passin', 'pass:android', '-nokeys'],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] },
    );
    assert.match(certOutput, /BEGIN CERTIFICATE/);
    assert.match(certOutput, /friendlyName: release/);
  } finally {
    fs.rmSync(verifyDir, { recursive: true, force: true });
  }
});

test('HTTP server serves preview page, APK download, and POST /api/generate-signing-key', async () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ts3-preview-ready-'));
  const apkPath = path.join(tmpDir, 'app-debug.apk');
  const payload = Buffer.from('PK\x03\x04fake-debug-apk-payload');
  fs.writeFileSync(apkPath, payload);

  const server = createPreviewServer({ candidatePaths: [apkPath] });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();

  try {
    const status = inspectApkStatus([apkPath]);
    assert.equal(status.ready, true);
    assert.equal(status.sizeBytes, payload.length);

    const rootRes = await fetch(`http://127.0.0.1:${port}/`);
    assert.equal(rootRes.status, 200);
    const rootHtml = await rootRes.text();
    assert.match(rootHtml, /Android APK 已就绪/);
    assert.match(rootHtml, /\/download\/app-debug\.apk/);
    assert.match(rootHtml, /一键生成专属签名密钥/);
    assert.doesNotMatch(rootHtml, /http-equiv="refresh"/);

    const healthRes = await fetch(`http://127.0.0.1:${port}/healthz`);
    assert.equal(healthRes.status, 200);
    const healthJson = await healthRes.json();
    assert.equal(healthJson.ok, true);
    assert.equal(healthJson.androidApkReady, true);

    const getKeyRes = await fetch(`http://127.0.0.1:${port}/api/generate-signing-key`);
    assert.equal(getKeyRes.status, 405);

    const postKeyRes = await fetch(`http://127.0.0.1:${port}/api/generate-signing-key`, {
      method: 'POST',
    });
    assert.equal(postKeyRes.status, 200);
    assert.equal(postKeyRes.headers.get('cache-control'), 'no-store');
    const keyJson = await postKeyRes.json();
    assert.equal(keyJson.alias, 'release');
    assert.match(keyJson.certificateSha256, /^[0-9a-f]{64}$/);
    assert.ok(keyJson.keystoreBase64.length > 1000);

    const apkRes = await fetch(`http://127.0.0.1:${port}/download/app-debug.apk`);
    assert.equal(apkRes.status, 200);
    assert.equal(apkRes.headers.get('content-type'), 'application/vnd.android.package-archive');
    const downloaded = Buffer.from(await apkRes.arrayBuffer());
    assert.deepEqual(downloaded, payload);
  } finally {
    await new Promise((resolve) => server.close(resolve));
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});
