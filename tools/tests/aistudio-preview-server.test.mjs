import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';

import {
  createPreviewServer,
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
    assert.doesNotMatch(sourceReadyHtml, /http-equiv="refresh"/);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('inspectApkStatus and HTTP server serve ready page and APK download', async () => {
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
    assert.doesNotMatch(rootHtml, /http-equiv="refresh"/);

    const healthRes = await fetch(`http://127.0.0.1:${port}/healthz`);
    assert.equal(healthRes.status, 200);
    const healthJson = await healthRes.json();
    assert.equal(healthJson.ok, true);
    assert.equal(healthJson.androidApkReady, true);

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
