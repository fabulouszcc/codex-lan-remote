import http from 'node:http';
import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawn } from 'node:child_process';
import { ConfigStore, addresses, chatScope, validateConfig } from './config.mjs';
import { GatewayRuntime } from './runtime.mjs';
import { LocalEasyTier } from './local-et.mjs';
import { EasyTierManager } from './easytier.mjs';
import { pairingInfo, preflightPairing } from './pairing.mjs';
import { desktopVersion } from './version.mjs';
import { resolveDesktopBinary } from '../server/desktop-binary.mjs';
import { clearCodexPause, pausedForCodex, pauseForCodex, setFollowCodex, shouldFollowCodex, supportsAutoStart } from './autostart.mjs';
const fail = (status, message) => Object.assign(Error(message), { status });
const safeEqual = (a, b) => typeof a === 'string' && a.length === b.length && timingSafeEqual(Buffer.from(a), Buffer.from(b));
// Open a fixed OS settings panel on request. No client-provided command,
// arguments or rule changes. The user decides on OS permissions there.
function openNetworkSettings(platform) {
  const [command, args] = platform === 'darwin'
    ? ['/usr/bin/open', ['-b', 'com.apple.systempreferences']]
    : [join(process.env.SystemRoot || 'C:/Windows', 'System32', 'control.exe'), ['firewall.cpl']];
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { stdio: 'ignore' });
    child.once('error', reject);
    child.once('spawn', () => { child.unref(); resolve(); });
  });
}

export async function createManager({
  root, assets, binDir, port = 19547, platform = process.platform, detectBinary = resolveDesktopBinary, foreground = false, pluginOwned = false,
  runtime = new GatewayRuntime(root), easytier = new EasyTierManager(binDir, { dataDir: join(root, 'easytier') }),
  localEt = new LocalEasyTier({platform, binDir}), store = new ConfigStore(root), token = randomBytes(32).toString('hex'), onShutdown = () => {},
  openPermissions = openNetworkSettings, syncAutoStart = async () => {}, restoreDelays = [1000, 3000, 10000, 30000],
  hostPid = process.ppid, decryptSecret
}) {
  const windows = platform === 'win32';
  const capabilities = { bundledEasyTier: windows, elevate: windows, autoStart: supportsAutoStart(platform), followCodex: platform === 'darwin' };
  function requireSupported(input) {
    if (!capabilities.bundledEasyTier && input?.mode === 'bundled') throw Error('当前平台仅支持局域网和已有组网，请先连接已有 EasyTier');
    if (!capabilities.autoStart && input?.autoStart === true) throw Error('当前平台暂不支持登录自动启动');
  }
  async function configForSave(input) {
    requireSupported(input);
    if (platform !== 'darwin' || !input) return input;
    const codexBinary = await detectBinary(String(input.codexBinary || '').trim(), { platform });
    return { ...input, codexBinary };
  }
  const stopOwnedNetwork = () => capabilities.bundledEasyTier && easytier.stop();
  let paused = capabilities.followCodex && await pausedForCodex(root);
  const revision = value => createHmac('sha256', token).update(JSON.stringify(value ?? null)).digest('hex');
  const normalized = saved => ({ ...validateConfig(saved, saved), secretCipher:saved.secretCipher });
  const differs = saved => {
    if (!runtime.active?.config) return false;
    try { return JSON.stringify(runtime.active.config) !== JSON.stringify(normalized(saved)); }
    catch { return true; }
  };
  let mutation = Promise.resolve(); const events = [];
  let restoreTimer, restoreGeneration = 0, closed = false;
  let recovery = { state: 'idle', attempts: 0, nextRetryAt: null };
  const cancelRestore = () => { ++restoreGeneration; clearTimeout(restoreTimer); restoreTimer = null; recovery = { state: 'idle', attempts: 0, nextRetryAt: null }; };
  const enqueue = operation => { const pending = mutation.catch(() => {}).then(operation); mutation = pending; return pending; };
  const record = message => { events.push({ at: new Date().toISOString(), message }); if (events.length > 50) events.shift(); };
  const status = async () => {
    const saved = await store.load();
    return {
      kind:'codex-lan-manager', version:desktopVersion, platform, capabilities, foreground, pluginOwned, paused,
      followCodex: capabilities.followCodex && await shouldFollowCodex(root),
      detectedCodexBinary: platform === 'darwin' || windows ? await detectBinary('', { platform }).catch(() => '') : '',
      config: await store.public(saved), configRevision:revision(saved), pendingApply:differs(saved),
      activeScope:runtime.active?.config ? chatScope(runtime.active.config) : null,
      addresses:addresses(), gateway:runtime.status(),
      easytier:capabilities.bundledEasyTier ? easytier.status() : { owned:false, state:'仅支持已有组网' },
      recovery:{ ...recovery }, events
    };
  };
  const startConfigured = async target => {
    const saved = target || await store.load(); if (!saved) throw Error('请先保存连接配置');
    requireSupported(saved);
    const config = normalized(saved);
    if (config.mode === 'bundled') {
      const wasRunning = !!easytier.child;
      try {
        await easytier.start(config);
        const deadline = Date.now() + 20000;
        while (!addresses().some(row => row.address === config.host)) {
          if (!easytier.child || Date.now() > deadline) throw Error('内置 EasyTier 未创建虚拟网卡；首次使用可能需要管理员权限，请检查组网参数');
          await new Promise(resolve => setTimeout(resolve, 500));
        }
        await runtime.start(config); easytier.state = '虚拟网卡已建立';
      } catch (error) {
        if (!wasRunning) await easytier.stop();
        // During automatic recovery, keep a separately selected LAN listener
        // available even when the plugin's own ET adapter cannot start.
        if (target && !runtime.active && config.lanHost && addresses().some(row => row.address === config.lanHost)) {
          await runtime.start(config, '内置 EasyTier 未就绪');
        }
        throw error;
      }
    } else {
      if (easytier.child && runtime.active?.config.mode === 'bundled' && runtime.active.config.host === config.host) throw Error('已有网络不能使用即将停止的内置虚拟地址，请选择其他本机网卡');
      await runtime.start(config); await stopOwnedNetwork();
    }
    record('手机连接服务已启动');
  };
  const activate = async target => {
    // Keep the retry timer armed until this attempt succeeds. A retry already
    // queued behind this mutation will see the invalidated generation.
    try { await startConfigured(target); }
    catch (error) {
      recovery.lastError = error.message;
      record('连接启动失败：' + error.message);
      throw error;
    }
  };
  const manualStart = async () => {
    await activate();
    cancelRestore();
    if (paused && capabilities.followCodex) await clearCodexPause(root);
    paused = false;
    return status();
  };
  const pause = async () => {
    cancelRestore();
    paused = true;
    try { if (capabilities.followCodex) await pauseForCodex(root, hostPid); }
    finally { await runtime.stop(); await stopOwnedNetwork(); }
  };
  const scheduleRetry = (generation, error, target) => {
    if (closed || paused || generation !== restoreGeneration) return;
    const delay = restoreDelays[Math.max(0, Math.min(recovery.attempts - 1, restoreDelays.length - 1))] ?? 30000;
    recovery = { ...recovery, state:'waiting', lastError:error.message, nextRetryAt:new Date(Date.now() + delay).toISOString() };
    clearTimeout(restoreTimer);
    restoreTimer = setTimeout(() => { restoreTimer = null; void restoreAttempt(generation, target).catch(() => {}); }, delay);
    restoreTimer.unref();
  };
  const restoreAttempt = (generation, target) => enqueue(async () => {
    if (closed || paused || generation !== restoreGeneration) return;
    recovery = { state: 'starting', attempts: recovery.attempts + 1, nextRetryAt: null };
    try {
      const saved = await store.load();
      const enabled = capabilities.followCodex
        ? pluginOwned && saved && await shouldFollowCodex(root)
        : capabilities.autoStart && saved?.autoStart === true;
      if (!enabled) { cancelRestore(); return; }
      const needsEt = runtime.active?.config?.mode === 'bundled' && !easytier.child;
      if (!runtime.status().running || needsEt || target) await activate(target || saved);
      if (closed || generation !== restoreGeneration) return;
      recovery = { ...recovery, state: 'ready', nextRetryAt: null };
    } catch (error) { scheduleRetry(generation, error, target); }
  });
  const restore = () => { cancelRestore(); return restoreAttempt(restoreGeneration); };
  const ownedNetworkLost = () => {
    void enqueue(async () => {
      const active = runtime.active;
      if (closed || paused || easytier.child || active?.config.mode !== 'bundled') return;
      const message = '内置 EasyTier 已退出，请检查权限或配置';
      record(message);
      if (active.listeners) await active.listeners.check(message);
      else await runtime.stop();
      if (recovery.state === 'waiting') return;
      cancelRestore();
      recovery.lastError = message;
      // A saved but unapplied profile must never widen access during recovery.
      if ((await store.load())?.autoStart === true) scheduleRetry(restoreGeneration, Error(message), active.config);
    }).catch(() => record('内置 EasyTier 恢复失败，请检查连接设置'));
  };
  if (windows) easytier.on?.('unexpectedExit', ownedNetworkLost);
  const server = http.createServer(async (request, response) => {
    const reply = (code, body, type = 'application/json; charset=utf-8') => {
      response.writeHead(code, { 'content-type': type, 'cache-control': 'no-store', 'x-content-type-options': 'nosniff', 'referrer-policy': 'no-referrer',
        'content-security-policy': "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; frame-ancestors 'self'; base-uri 'none'" });
      response.end(typeof body === 'string' ? body : JSON.stringify(body));
    };
    try {
      const origin = `http://127.0.0.1:${server.address().port}`;
      if (request.headers.host !== new URL(origin).host || (request.headers.origin && request.headers.origin !== origin)) throw fail(403, '仅允许本机设置页面');
      const url = new URL(request.url, origin);
      if (request.method === 'GET' && ['/', '/app.js', '/style.css', '/qrcode.js'].includes(url.pathname)) {
        const name = url.pathname === '/' ? 'index.html' : url.pathname.slice(1);
        const content = await readFile(join(assets, name), 'utf8').catch(error => {
          if (name !== 'qrcode.js' || error.code !== 'ENOENT') throw error;
          return readFile(new URL('../node_modules/qrcode-generator/dist/qrcode.js', import.meta.url), 'utf8');
        });
        reply(200, content, name.endsWith('.html') ? 'text/html; charset=utf-8' : name.endsWith('.js') ? 'text/javascript; charset=utf-8' : 'text/css; charset=utf-8'); return;
      }
      if (!safeEqual(request.headers.authorization || '', 'Bearer ' + token)) throw fail(401, '请通过插件入口重新打开设置页面');
      if (request.method === 'GET' && url.pathname === '/api/local-et') {
        try { reply(200, await localEt.list()); }
        catch { throw fail(503, '无法读取本机 EasyTier，请手动选择网卡'); }
        return;
      }
      if (request.method === 'GET' && url.pathname === '/api/status') { reply(200, await status()); return; }
      if (request.method !== 'POST') throw fail(404, '接口不存在');
      if (!request.headers['content-type']?.startsWith('application/json')) throw fail(415, '需要 JSON 请求');
      let size = 0; const chunks = [];
      for await (const chunk of request) { size += chunk.length; if (size > 65536) throw fail(413, '配置过大'); chunks.push(chunk); }
      let input; try { input = JSON.parse(Buffer.concat(chunks)); } catch { throw fail(400, '配置格式无效'); }
      if (!input || typeof input !== 'object' || Array.isArray(input)) throw fail(400, '配置格式无效');
      const operation = mutation.catch(() => {}).then(async () => {
        if (closed) throw fail(503, '手机连接正在退出');
        // Check inside the mutation queue, before preflight, rotation or save.
        if (['/api/config','/api/pairing','/api/start'].includes(url.pathname) && input.expectedRevision !== undefined) {
          if (input.expectedRevision !== revision(await store.load())) throw fail(409, '连接配置已在其他窗口更改，请刷新后重新确认');
          delete input.expectedRevision;
        }
        if (url.pathname === '/api/follow-codex') {
          if (!capabilities.followCodex) throw fail(400, '仅 Mac 支持随 Codex 启动');
          if (Object.keys(input).length !== 1) throw fail(400, '只需指定是否随 Codex 启动');
          await setFollowCodex(root, input.enabled);
          if (!input.enabled) cancelRestore();
          record(input.enabled ? '已开启随 Codex 启动' : '已关闭随 Codex 启动');
          return status();
        }
        if (url.pathname === '/api/config') {
          const priorRevision = revision(await store.load());
          const value = await store.save(await configForSave(input));
          const configRevision = revision(await store.load());
          if (priorRevision !== configRevision) cancelRestore();
          if (capabilities.autoStart) await syncAutoStart(root);
          record('连接配置已保存，启用后生效');
          return { ...value, configRevision };
        }
        if (url.pathname === '/api/start') return manualStart();
        if (url.pathname === '/api/stop') { await pause(); record('手机连接服务已停止'); return status(); }
        if (url.pathname === '/api/pairing') {
          requireSupported(input);
          let network;
          if (input.localEasyTier === true) {
            const selected = input.apply === true ? input.config : runtime.active?.config;
            if (input.mode !== 'external' || selected?.mode !== 'external') throw Error('请先切换到已有 EasyTier');
            network = await localEt.forPairing(selected.host,input);
          }
          if (input.apply === true) {
            const config = await configForSave(input.config);
            const prior = await store.load();
            const draft = validateConfig(config, prior);
            if (draft.mode !== input.mode) throw Error('配对方式与准备启用的连接方式不一致');
            // Reject invalid mobile network settings before writing config or changing a live connection.
            await preflightPairing(draft, input, prior, network, decryptSecret);
            const priorRevision = revision(prior);
            await store.save(config);
            if (priorRevision !== revision(await store.load())) cancelRestore();
            if (capabilities.autoStart) await syncAutoStart(root);
            await manualStart();
          }
          if (!runtime.active) throw Error('请先启动手机连接服务');
          const active = runtime.active.config;
          const saved = await store.load();
          if (!saved) throw Error('请先保存连接配置');
          if (differs(saved)) throw Error('已保存配置尚未应用，请先应用并启动');
          // Validate credentials and mobile address before rotating a working pairing code.
          if (network && input.apply === true) network = await localEt.forPairing(active.host,input);
          const info = await pairingInfo(runtime.pairing(false), active, input, decryptSecret, undefined, network);
          return { ...info, ...runtime.pairing(input.rotate === true) };
        }
        if (url.pathname === '/api/revoke') { if (!runtime.active) throw Error('服务尚未运行'); const value = await runtime.active.gateway.revokeDevice(input.id); record('已撤销一台手机的授权'); return value; }
        if (url.pathname === '/api/easytier-stop') {
          if (!capabilities.bundledEasyTier) throw fail(400, '当前平台不管理已有 EasyTier');
          cancelRestore(); if (runtime.active?.config.mode === 'bundled') await runtime.stop();
          await stopOwnedNetwork(); record('受管 EasyTier 已停止'); return status();
        }
        if (url.pathname === '/api/shutdown') { await pause(); setTimeout(onShutdown, 100); return { stopping: true }; }
        if (url.pathname === '/api/permissions') {
          if (!windows && platform !== 'darwin') throw fail(400, '请手动打开系统网络权限设置');
          if (Object.keys(input).length) throw fail(400, '网络权限入口无需参数');
          try { await openPermissions(platform); }
          catch { throw fail(500, '未能打开系统设置，请按照页面提示手动检查网络权限'); }
          return { requested: true };
        }
        if (url.pathname === '/api/elevate') {
          if (!capabilities.elevate) throw fail(400, '当前平台不支持请求 Windows 管理员授权');
          const script = fileURLToPath(new URL('../scripts/start-desktop-plugin.ps1', import.meta.url));
          const child = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script, '-Administrator', '-DataDirectory', root], { windowsHide: true, stdio: 'ignore' });
          child.on('error', () => {}); child.unref(); return { requested: true };
        }
        throw fail(404, '接口不存在');
      });
      mutation = operation; reply(200, await operation);
    } catch (error) { reply(error.status || 400, { error: error.message }); }
  });
  server.maxConnections = 20; server.requestTimeout = 30000; server.headersTimeout = 10000;
  await new Promise((resolve, reject) => { server.once('error', reject); server.listen(port, '127.0.0.1', resolve); });
  const url = `http://127.0.0.1:${server.address().port}/#${token}`;
  return { server, token, url, status, start:manualStart, restore, async close() {
    closed = true; cancelRestore();
    if (windows) easytier.off?.('unexpectedExit', ownedNetworkLost);
    await mutation.catch(() => {}); await runtime.stop(); await stopOwnedNetwork();
    server.closeAllConnections(); await new Promise(resolve => server.close(resolve));
  } };
}
