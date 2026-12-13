import fs from 'node:fs';
import http from 'node:http';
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

export function renderPreviewHtml(apkStatus) {
  const badgeText = apkStatus.ready
    ? 'Android APK 已就绪 · Ready'
    : '正在后台编译 APK · Building';
  const badgeColor = apkStatus.ready ? 'var(--ok)' : 'var(--pending)';
  const autoRefreshMeta = apkStatus.ready
    ? ''
    : '\n  <meta http-equiv="refresh" content="5" />';
  const downloadSection = apkStatus.ready
    ? `
    <div class="actions">
      <a class="download-btn" href="/download/app-debug.apk" download="ts3-mobile-debug.apk">
        下载 Debug APK (${apkStatus.sizeMb} MB)
      </a>
    </div>`
    : `
    <p class="building-note" role="status">
      容器冷启动后正在编译 Android NDK 与 Kotlin 代码，完成后页面将自动刷新。
    </p>`;

  return `<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />${autoRefreshMeta}
  <title>TS3 Mobile — Android 构建与预览状态</title>
  <meta name="description" content="Native Android TeamSpeak 3 voice client built with Jetpack Compose, Opus/RNNoise JNI audio pipeline, and adaptive speaker echo cancellation." />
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
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      min-height: 100vh;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Noto Sans SC", sans-serif;
      background: var(--bg);
      color: var(--text-primary);
      display: flex;
      align-items: center;
      justify-content: center;
      padding: 24px;
      line-height: 1.6;
    }
    main {
      width: 100%;
      max-width: 680px;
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
    .download-btn {
      display: inline-block;
      text-decoration: none;
      background: var(--accent);
      color: #f2f5f8;
      font-size: 0.92rem;
      font-weight: 600;
      padding: 10px 18px;
      border-radius: 8px;
      border: 1px solid rgba(255, 255, 255, 0.12);
    }
    .download-btn:hover {
      background: var(--accent-hover);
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
    h2 {
      margin: 22px 0 10px;
      font-size: 1rem;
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
      <h1>TS3 Mobile 1.4.0 (Android)</h1>
      <div class="status" role="status" aria-live="polite">
        <span class="dot" aria-hidden="true"></span>
        <span>${badgeText}</span>
      </div>
    </div>
    <p class="lead">
      本项目为原生 Android 应用（Jetpack Compose + Opus/RNNoise JNI），已合并上游 1.4.0 新功能并保留本地全部定制优化。可在 Android 设备预览中直接运行，或下载已编译的 Debug APK 到手机安装测试。
    </p>${downloadSection}
    <section class="grid" aria-label="构建产物信息">
      <div class="card">
        <div class="label">应用版本</div>
        <div class="value">1.4.0 (Native Android APK)</div>
      </div>
      <div class="card">
        <div class="label">Debug APK 大小</div>
        <div class="value">${apkStatus.ready ? `${apkStatus.sizeMb} MB` : '构建中...'}</div>
      </div>
      <div class="card">
        <div class="label">最近构建时间</div>
        <div class="value">${apkStatus.updatedAt}</div>
      </div>
    </section>
    <section aria-labelledby="recent-updates">
      <h2 id="recent-updates">当前版本已包含功能与优化</h2>
      <ul>
        <li><strong>上游 1.4.0 核心新功能</strong>：频道文件上传与个人头像管理、应用内 GitHub Release 校验下载安装器与双语更新日志、全新设置架构与内联实时麦克风试音工作台、离线经典英文语音提示音与触觉反馈、本地持久化的单人音量/静音与优先发言人自动闪避、以及浮窗 PTT 贴边停靠/闲置透明度/一键静音等增强。</li>
        <li><strong>消息默认定位最新内容</strong>：每次点进「聊天」会话或浏览已保存聊天记录时，自动定位到最新一条消息，不再停留在上次翻阅的历史位置。</li>
        <li><strong>深色模式低眩光配色与快捷切换</strong>：深色模式柔和灰字、低眩光暗石板灰/深松绿按键开麦配色，以及顶栏快捷夜间模式切换。</li>
        <li><strong>系统通话模式（强效外放消回音）</strong>：保留外放软件消回音管线，并在「设置」与「设置 → 麦克风」中支持一键切换系统通话硬件回音消除通道。</li>
      </ul>
    </section>
  </main>
</body>
</html>`;
}

export function createPreviewServer({ candidatePaths = resolveApkArtifactPaths() } = {}) {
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

    const html = renderPreviewHtml(apkStatus);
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
