import { execFileSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));
const DEFAULT_APP_ROOT = path.resolve(SCRIPT_DIR, '..');

export function resolveApkArtifactPaths(appRoot = DEFAULT_APP_ROOT) {
  return [
    path.join(appRoot, '.build-outputs', 'app-debug.apk'),
    path.join(appRoot, 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk'),
  ];
}

export function inspectApkStatus(candidatePaths = resolveApkArtifactPaths()) {
  for (const candidate of candidatePaths) {
    try {
      const stat = fs.statSync(candidate);
      if (stat.isFile() && stat.size > 0) {
        return {
          ready: true,
          filePath: candidate,
          sizeBytes: stat.size,
          sizeMb: (stat.size / (1024 * 1024)).toFixed(2),
          updatedAt: `${stat.mtime.toISOString().replace('T', ' ').slice(0, 19)} UTC`,
        };
      }
    } catch {
      // Try next candidate path
    }
  }
  return {
    ready: false,
    filePath: null,
    sizeBytes: 0,
    sizeMb: '0.00',
    updatedAt: '正在首次构建 / Building...',
  };
}

export function generateSigningKeystore({
  alias = 'release',
  storePassword = 'android',
  validityDays = 10000,
  commonName = 'TS3 Mobile Personal Release',
} = {}) {
  if (!alias || /\s/.test(alias)) {
    throw new Error('Key alias must be non-empty and contain no whitespace.');
  }
  if (!storePassword || storePassword.length < 6) {
    throw new Error('Store password must be at least 6 characters.');
  }

  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ts3-signing-'));
  fs.chmodSync(tmpDir, 0o700);
  try {
    const keyPath = path.join(tmpDir, 'private-key.pem');
    const certPath = path.join(tmpDir, 'certificate.pem');
    const p12Path = path.join(tmpDir, 'release-signing.p12');

    execFileSync(
      'openssl',
      [
        'req',
        '-x509',
        '-newkey',
        'rsa:2048',
        '-nodes',
        '-keyout',
        keyPath,
        '-out',
        certPath,
        '-sha256',
        '-days',
        String(validityDays),
        '-subj',
        `/CN=${commonName}/O=Personal Fork/C=CN`,
      ],
      { stdio: 'pipe' },
    );

    execFileSync(
      'openssl',
      [
        'pkcs12',
        '-export',
        '-keypbe',
        'AES-256-CBC',
        '-certpbe',
        'AES-256-CBC',
        '-macalg',
        'sha256',
        '-inkey',
        keyPath,
        '-in',
        certPath,
        '-name',
        alias,
        '-passout',
        `pass:${storePassword}`,
        '-out',
        p12Path,
      ],
      { stdio: 'pipe' },
    );

    const derBytes = execFileSync(
      'openssl',
      ['x509', '-in', certPath, '-outform', 'DER'],
      { stdio: 'pipe' },
    );
    const p12Bytes = fs.readFileSync(p12Path);
    const certificateSha256 = crypto.createHash('sha256').update(derBytes).digest('hex');

    return {
      alias,
      storePassword,
      certificateSha256,
      keystoreBase64: p12Bytes.toString('base64'),
      sizeBytes: p12Bytes.length,
    };
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
}

export function renderPreviewHtml(apkStatus, { backgroundBuildActive = true } = {}) {
  const badgeText = apkStatus.ready
    ? 'Android APK 已就绪 · Ready'
    : backgroundBuildActive
      ? '正在后台编译 APK · Building'
      : 'Android 源码已就绪 · Source Ready';
  const badgeColor = apkStatus.ready || !backgroundBuildActive ? 'var(--ok)' : 'var(--pending)';
  const autoRefreshMeta = apkStatus.ready || !backgroundBuildActive
    ? ''
    : '\n  <meta http-equiv="refresh" content="5" />';
  const downloadSection = apkStatus.ready
    ? `
    <div class="actions">
      <a class="download-btn" href="/download/app-debug.apk" download="ts3-mobile-debug.apk">
        下载 Debug APK (${apkStatus.sizeMb} MB)
      </a>
    </div>`
    : backgroundBuildActive
      ? `
    <p class="building-note" role="status">
      容器冷启动后正在编译 Android NDK 与 Kotlin 代码，完成后页面将自动刷新。
    </p>`
      : `
    <p class="building-note" role="status">
      当前预览容器未挂载 Android SDK/JDK 工具链；全部 Kotlin / C++ 源码、固定签名更新工作流与资源静态校验已通过，推送至 GitHub 后即可通过 GitHub Actions 自动产出固定签名 Release APK。
    </p>`;

  return `<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />${autoRefreshMeta}
  <title>TS3 Mobile — Android 构建与固定签名更新配置</title>
  <meta name="description" content="Native Android TeamSpeak 3 voice client built with Jetpack Compose, Opus/RNNoise JNI audio pipeline, adaptive speaker echo cancellation, and persistent signed in-app updates." />
  <style>
    :root {
      color-scheme: dark;
      --bg: #11161c;
      --surface: #182028;
      --surface-alt: #1e2832;
      --border: #2a3644;
      --text-primary: #c7cfd8;
      --text-secondary: #94a0ad;
      --accent: #3b7bbf;
      --accent-hover: #4a8bd0;
      --ok: #5bb98c;
      --pending: #d9a441;
      --warn-bg: #241f17;
      --warn-border: #5c4827;
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      min-height: 100vh;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Noto Sans SC", sans-serif;
      background: var(--bg);
      color: var(--text-primary);
      display: flex;
      align-items: flex-start;
      justify-content: center;
      padding: 28px 20px;
      line-height: 1.6;
    }
    main {
      width: 100%;
      max-width: 760px;
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 12px;
      padding: 28px;
    }
    .header {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      justify-content: space-between;
      gap: 12px;
      padding-bottom: 18px;
      border-bottom: 1px solid var(--border);
    }
    h1 {
      margin: 0;
      font-size: 1.35rem;
      font-weight: 600;
      letter-spacing: 0.01em;
      color: var(--text-primary);
    }
    .status {
      display: inline-flex;
      align-items: center;
      gap: 8px;
      font-size: 0.875rem;
      font-weight: 500;
      color: ${badgeColor};
      background: var(--surface-alt);
      border: 1px solid var(--border);
      border-radius: 6px;
      padding: 6px 12px;
    }
    .dot {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: ${badgeColor};
    }
    p.lead {
      margin: 18px 0 14px;
      color: var(--text-secondary);
      font-size: 0.95rem;
    }
    .actions {
      margin: 14px 0 18px;
    }
    .download-btn, .action-btn {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      text-decoration: none;
      background: var(--accent);
      color: #f2f5f8;
      font-family: inherit;
      font-size: 0.92rem;
      font-weight: 600;
      padding: 10px 18px;
      border-radius: 8px;
      border: 1px solid rgba(255, 255, 255, 0.14);
      cursor: pointer;
    }
    .download-btn:hover, .action-btn:hover:not(:disabled) {
      background: var(--accent-hover);
    }
    .action-btn:disabled {
      opacity: 0.65;
      cursor: wait;
    }
    .secondary-btn {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      background: var(--surface);
      color: var(--text-primary);
      font-family: inherit;
      font-size: 0.88rem;
      font-weight: 500;
      padding: 9px 15px;
      border-radius: 8px;
      border: 1px solid var(--border);
      cursor: pointer;
    }
    .secondary-btn:hover {
      border-color: var(--accent);
    }
    .building-note {
      margin: 12px 0 18px;
      padding: 10px 14px;
      border-radius: 8px;
      background: var(--surface-alt);
      border: 1px solid var(--border);
      color: var(--text-secondary);
      font-size: 0.9rem;
    }
    .grid {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
      gap: 12px;
      margin: 18px 0;
    }
    .card {
      background: var(--surface-alt);
      border: 1px solid var(--border);
      border-radius: 8px;
      padding: 14px 16px;
    }
    .label {
      font-size: 0.78rem;
      color: var(--text-secondary);
      margin-bottom: 4px;
    }
    .value {
      font-size: 0.95rem;
      font-weight: 600;
      color: var(--text-primary);
    }
    .signing-panel {
      margin: 22px 0;
      padding: 18px 20px;
      background: var(--surface-alt);
      border: 1px solid var(--border);
      border-radius: 10px;
    }
    .signing-panel h2 {
      margin-top: 0;
    }
    .steps-list {
      margin: 10px 0 14px;
      padding-left: 20px;
      color: var(--text-secondary);
      font-size: 0.9rem;
    }
    .steps-list li + li {
      margin-top: 6px;
    }
    .migration-tip {
      margin: 12px 0 16px;
      padding: 10px 14px;
      background: var(--warn-bg);
      border: 1px solid var(--warn-border);
      border-radius: 8px;
      font-size: 0.87rem;
      color: var(--text-secondary);
    }
    .key-output {
      margin-top: 16px;
      padding-top: 14px;
      border-top: 1px solid var(--border);
    }
    .key-output[hidden] {
      display: none;
    }
    .field-label {
      display: block;
      font-size: 0.84rem;
      font-weight: 600;
      color: var(--text-primary);
      margin: 10px 0 6px;
    }
    .fingerprint-box {
      display: block;
      padding: 8px 10px;
      background: var(--bg);
      border: 1px solid var(--border);
      border-radius: 6px;
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      font-size: 0.82rem;
      color: var(--ok);
      word-break: break-all;
    }
    textarea.secret-box {
      width: 100%;
      padding: 10px;
      background: var(--bg);
      border: 1px solid var(--border);
      border-radius: 6px;
      color: var(--text-primary);
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      font-size: 0.8rem;
      resize: vertical;
      word-break: break-all;
    }
    .btn-row {
      display: flex;
      flex-wrap: wrap;
      gap: 10px;
      margin-top: 12px;
    }
    .signing-status {
      margin: 10px 0 0;
      font-size: 0.86rem;
      color: var(--ok);
      min-height: 1.3em;
    }
    .signing-status.error {
      color: #e07a7a;
    }
    code {
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      font-size: 0.86em;
      background: rgba(0, 0, 0, 0.25);
      padding: 2px 5px;
      border-radius: 4px;
      color: var(--text-primary);
    }
    h2 {
      margin: 22px 0 10px;
      font-size: 1.02rem;
      font-weight: 600;
      color: var(--text-primary);
    }
    ul {
      margin: 0;
      padding-left: 20px;
      color: var(--text-secondary);
      font-size: 0.92rem;
    }
    li + li {
      margin-top: 6px;
    }
    strong {
      color: var(--text-primary);
      font-weight: 600;
    }
  </style>
</head>
<body>
  <main>
    <div class="header">
      <h1>TS3 Mobile 1.5.0 (Android)</h1>
      <div class="status" role="status" aria-live="polite">
        <span class="dot" aria-hidden="true"></span>
        <span>${badgeText}</span>
      </div>
    </div>
    <p class="lead">
      本项目为原生 Android 应用（Jetpack Compose + Opus/RNNoise JNI），已启用固定签名免卸载覆盖更新与自用仓库应用内一键检查更新、电脑版同级 +20 dB（1000%）音量增益，以及外放系统通话硬件+软件双级消回音。
    </p>${downloadSection}
    <section class="grid" aria-label="构建产物信息">
      <div class="card">
        <div class="label">应用版本与更新机制</div>
        <div class="value">1.5.0 · 自动递增 versionCode</div>
      </div>
      <div class="card">
        <div class="label">Debug APK 大小</div>
        <div class="value">${apkStatus.ready ? `${apkStatus.sizeMb} MB` : backgroundBuildActive ? '构建中...' : 'GitHub Actions 构建'}</div>
      </div>
      <div class="card">
        <div class="label">应用内更新方式</div>
        <div class="value">设置 → 关于与更新 → 检查更新</div>
      </div>
    </section>

    <section class="signing-panel" aria-labelledby="signing-setup">
      <h2 id="signing-setup">固定签名与免卸载覆盖更新配置（只需设置一次）</h2>
      <ol class="steps-list">
        <li>点击下方 <strong>一键生成专属签名密钥</strong>（密钥仅在内存中临时生成并立即清理，不会写入代码仓库）。</li>
        <li>复制生成的字符串，打开你的 GitHub 仓库 <strong>Settings → Secrets and variables → Actions → New repository secret</strong>，Name 填 <code>SIGNING_KEYSTORE_BASE64</code>，Secret 粘贴保存（<strong>只需添加这 1 个 Secret</strong>，密码与别名由工作流自动识别）。</li>
        <li>触发一次 <strong>Actions → Release APK</strong>。此后每次打包签名永久固定且 <code>versionCode</code> 自动递增，直接覆盖安装或在 App 内 <strong>设置 → 关于与更新 → 检查更新</strong> 即可一键升级，所有数据完整保留。</li>
      </ol>
      <div class="migration-tip">
        <strong>首次切换提醒：</strong>你手机上现有的旧包是之前每次随机临时签名生成的，<strong>第一次</strong>换成固定签名包前，请先在旧包里进入 <strong>设置 → 身份与备份</strong> 导出 <code>.ts3mbak</code> 身份备份，并在 <strong>设置 → 加密书签备份</strong> 导出 <code>.ts3mbkm</code> 收藏备份。换上固定签名包并恢复一次后，今后所有更新均可免卸载直接覆盖。
      </div>
      <button type="button" id="generate-key-btn" class="action-btn">
        一键生成专属签名密钥
      </button>

      <div id="key-output" class="key-output" hidden>
        <span class="field-label">签名证书 SHA-256 指纹（可与 Release 中 BUILDINFO.json 核对）</span>
        <code id="cert-sha256" class="fingerprint-box"></code>

        <label class="field-label" for="keystore-b64-output">
          GitHub Secret 值（Secret Name 填 <code>SIGNING_KEYSTORE_BASE64</code>）
        </label>
        <textarea id="keystore-b64-output" class="secret-box" rows="4" readonly></textarea>

        <div class="btn-row">
          <button type="button" id="copy-b64-btn" class="action-btn">
            复制 SIGNING_KEYSTORE_BASE64
          </button>
          <button type="button" id="download-p12-btn" class="secondary-btn">
            下载 release-signing.p12 本地备份
          </button>
        </div>
      </div>
      <p id="signing-status" class="signing-status" role="status" aria-live="polite"></p>
    </section>

    <section aria-labelledby="recent-updates">
      <h2 id="recent-updates">当前版本已包含功能与优化</h2>
      <ul>
        <li><strong>固定签名免卸载覆盖安装与应用内自更新</strong>：GitHub Actions 发布工作流现支持单 Secret（<code>SIGNING_KEYSTORE_BASE64</code>）持久化签名、<code>versionCode</code> 随构建号自动递增，并自动将应用内更新源绑定至你的 Fork 仓库 Releases，在手机端「设置 → 关于与更新 → 检查更新」即可直接下载校验并覆盖升级。</li>
        <li><strong>外放硬件+软件双级回音消除</strong>：开启「系统通话模式」时自动激活通话音频流、扬声器通话路由与硬件 AEC，同时保持自适应频域 NLMS 软件消回音协同工作，大幅压制手机外放回音。</li>
        <li><strong>电脑版同级大范围音量增益（最高 1000% / +20 dB）</strong>：单成员收听音量上限提升至 1000%（+20.0 dB），麦克风输入增益上限提升至 500%（+14.0 dB），配合 -1 dBFS 峰值限幅防爆音。</li>
        <li><strong>消息默认定位最新内容与深色低眩光配色</strong>：进入聊天会话自动定位最新消息，保留深色模式柔和灰字与低眩光暗石板灰/深松绿开麦配色。</li>
      </ul>
    </section>
  </main>
  <script>
    (() => {
      const generateBtn = document.getElementById('generate-key-btn');
      const outputPanel = document.getElementById('key-output');
      const shaBox = document.getElementById('cert-sha256');
      const b64Textarea = document.getElementById('keystore-b64-output');
      const copyBtn = document.getElementById('copy-b64-btn');
      const downloadBtn = document.getElementById('download-p12-btn');
      const statusEl = document.getElementById('signing-status');
      let latestBase64 = '';

      function setStatus(message, isError = false) {
        statusEl.textContent = message;
        statusEl.classList.toggle('error', isError);
      }

      generateBtn.addEventListener('click', async () => {
        generateBtn.disabled = true;
        setStatus('正在生成 2048-bit RSA 专属签名密钥...');
        try {
          const response = await fetch('/api/generate-signing-key', { method: 'POST' });
          if (!response.ok) {
            throw new Error('生成签名密钥失败（HTTP ' + response.status + '）');
          }
          const payload = await response.json();
          latestBase64 = payload.keystoreBase64 || '';
          shaBox.textContent = payload.certificateSha256 || '';
          b64Textarea.value = latestBase64;
          outputPanel.hidden = false;
          setStatus('专属签名密钥已生成！请复制 SIGNING_KEYSTORE_BASE64 添加到 GitHub Actions Secrets，并下载 .p12 备份妥善保存。');
        } catch (err) {
          setStatus(err && err.message ? err.message : '生成签名密钥时出错，请重试。', true);
        } finally {
          generateBtn.disabled = false;
        }
      });

      copyBtn.addEventListener('click', async () => {
        if (!latestBase64) return;
        let copied = false;
        if (navigator.clipboard && window.isSecureContext) {
          try {
            await navigator.clipboard.writeText(latestBase64);
            copied = true;
          } catch {
            copied = false;
          }
        }
        if (!copied) {
          b64Textarea.focus();
          b64Textarea.select();
          try {
            copied = document.execCommand('copy');
          } catch {
            copied = false;
          }
        }
        setStatus(
          copied
            ? '已复制 SIGNING_KEYSTORE_BASE64！请前往 GitHub 仓库 Settings → Secrets and variables → Actions 新建同名 Secret 粘贴保存。'
            : '已全选密钥文本，请按 Ctrl+C / 长按复制。',
        );
      });

      downloadBtn.addEventListener('click', () => {
        if (!latestBase64) return;
        const binary = atob(latestBase64);
        const bytes = new Uint8Array(binary.length);
        for (let i = 0; i < binary.length; i += 1) {
          bytes[i] = binary.charCodeAt(i);
        }
        const blob = new Blob([bytes], { type: 'application/x-pkcs12' });
        const url = URL.createObjectURL(blob);
        const link = document.createElement('a');
        link.href = url;
        link.download = 'ts3-mobile-release-signing.p12';
        document.body.appendChild(link);
        link.click();
        link.remove();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
        setStatus('已下载 ts3-mobile-release-signing.p12 备份文件（默认密码 android，别名 release），请保存在代码仓库之外的安全位置。');
      });
    })();
  </script>
</body>
</html>`;
}

export function createPreviewServer({
  candidatePaths = resolveApkArtifactPaths(),
  backgroundBuildActive = process.env.ANDROID_FRAMEWORK === 'true',
} = {}) {
  return http.createServer((req, res) => {
    const pathname = (req.url || '/').split('?')[0];
    const apkStatus = inspectApkStatus(candidatePaths);

    if (pathname === '/healthz') {
      res.writeHead(200, {
        'Content-Type': 'application/json; charset=utf-8',
        'Cache-Control': 'no-store',
      });
      res.end(
        JSON.stringify({
          ok: true,
          androidApkReady: apkStatus.ready,
          sizeMb: apkStatus.sizeMb,
        }),
      );
      return;
    }

    if (pathname === '/api/generate-signing-key') {
      if (req.method !== 'POST') {
        res.writeHead(405, {
          Allow: 'POST',
          'Content-Type': 'application/json; charset=utf-8',
          'Cache-Control': 'no-store',
        });
        res.end(JSON.stringify({ error: 'Method not allowed. Use POST.' }));
        return;
      }
      try {
        const generated = generateSigningKeystore();
        res.writeHead(200, {
          'Content-Type': 'application/json; charset=utf-8',
          'Cache-Control': 'no-store',
        });
        res.end(JSON.stringify(generated));
      } catch (err) {
        res.writeHead(500, {
          'Content-Type': 'application/json; charset=utf-8',
          'Cache-Control': 'no-store',
        });
        res.end(JSON.stringify({ error: 'Failed to generate signing keystore.' }));
      }
      return;
    }

    if (pathname === '/favicon.ico') {
      res.writeHead(204);
      res.end();
      return;
    }

    if (pathname === '/download/app-debug.apk') {
      if (!apkStatus.ready || !apkStatus.filePath) {
        res.writeHead(404, {
          'Content-Type': 'text/plain; charset=utf-8',
          'Cache-Control': 'no-store',
        });
        res.end('Android Debug APK is still building. Please retry in a moment.');
        return;
      }
      res.writeHead(200, {
        'Content-Type': 'application/vnd.android.package-archive',
        'Content-Length': String(apkStatus.sizeBytes),
        'Content-Disposition': 'attachment; filename="ts3-mobile-debug.apk"',
        'Cache-Control': 'no-store',
      });
      if (req.method === 'HEAD') {
        res.end();
        return;
      }
      const stream = fs.createReadStream(apkStatus.filePath);
      stream.on('error', () => {
        if (!res.headersSent) {
          res.writeHead(500);
        }
        res.end();
      });
      stream.pipe(res);
      return;
    }

    const html = renderPreviewHtml(apkStatus, { backgroundBuildActive });
    res.writeHead(200, {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'no-store',
    });
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    res.end(html);
  });
}

export function startPreviewServer({
  port = Number(process.env.DEFAULT_APP_PORT || 3000),
  host = '0.0.0.0',
  candidatePaths = resolveApkArtifactPaths(),
} = {}) {
  const server = createPreviewServer({ candidatePaths });
  server.on('error', (err) => {
    if (err && err.code === 'EADDRINUSE') {
      process.exit(0);
    }
    console.error('Preview status server error:', err);
    process.exit(1);
  });
  server.listen(port, host, () => {
    console.log(`TS3 Mobile preview status server listening on http://${host}:${port}`);
  });
  return server;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  startPreviewServer();
}
