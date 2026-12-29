import { randomBytes, randomUUID, X509Certificate } from 'node:crypto';
import { spawn } from 'node:child_process';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { mkdir, mkdtemp, readFile, appendFile, writeFile, rm, lstat, chmod } from 'node:fs/promises';
import { createSecureContext } from 'node:tls';
import { DesktopBridge } from '../server/desktop-bridge.mjs';
import { HistoryReader } from '../server/history-reader.mjs';
import { ChatCreator } from '../server/chat-creator.mjs';
import { resolveDesktopBinary } from '../server/desktop-binary.mjs';
import { createGateway } from '../server/gateway.mjs';
import { atomicJson, readJson, addresses } from './config.mjs';
import { desktopVersion } from './version.mjs';
const here = dirname(fileURLToPath(import.meta.url));

// LibreSSL reads passwords from stdin. Do not expose them via argv, environment or diagnostics.
function runMacOpenSSL(args, passwordInput, stage) {
  return new Promise((resolve, reject) => {
    const child = spawn('/usr/bin/openssl', args, {
      env: { PATH: '/usr/bin:/bin' }, stdio: ['pipe', 'ignore', 'ignore'], timeout: 30000
    });
    const fail = () => reject(Error('macOS 证书生成失败（' + stage + '）'));
    child.once('error', fail);
    child.once('close', code => code === 0 ? resolve() : fail());
    child.stdin.on('error', () => {});
    child.stdin.end(passwordInput);
  });
}
async function createMacCertificate({ pfx, certificate, password }) {
  const scratch = await mkdtemp(join(dirname(pfx), '.identity-'));
  const key = join(scratch, 'key.pem'), crt = join(scratch, 'gateway.crt'), bundle = join(scratch, 'gateway.p12');
  try {
    await runMacOpenSSL(['req', '-x509', '-batch', '-newkey', 'rsa:3072', '-sha256', '-days', '1825',
      '-subj', '/CN=Codex LAN Remote', '-addext', 'subjectAltName=DNS:codex-lan.local',
      '-keyout', key, '-passout', 'stdin', '-out', crt], password + '\n', '生成密钥和证书');
    // Explicit PBE choices keep the P12 readable by Node without legacy ciphers.
    await runMacOpenSSL(['pkcs12', '-export', '-in', crt, '-inkey', key, '-out', bundle,
      '-certpbe', 'AES-256-CBC', '-keypbe', 'AES-256-CBC', '-macalg', 'sha256',
      '-passin', 'stdin', '-passout', 'stdin'], password + '\n' + password + '\n', '生成 PKCS#12');
    const bytes = await readFile(bundle);
    createSecureContext({ pfx: bytes, passphrase: password });
    await writeFile(pfx, bytes, { mode: 0o600, flag: 'wx' });
    await writeFile(certificate, await readFile(crt), { mode: 0o600, flag: 'wx' });
  } finally {
    await rm(scratch, { recursive: true, force: true });
  }
}
async function createCertificate(input) {
  if (process.platform === 'darwin') return createMacCertificate(input);
  return new Promise((resolve, reject) => {
    const windowsPowerShell = join(process.env.SystemRoot || 'C:/Windows', 'System32/WindowsPowerShell/v1.0');
    const child = spawn(join(windowsPowerShell, 'powershell.exe'), ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', join(here, 'create-certificate.ps1')],
      { windowsHide: true, env: { ...process.env, PSModulePath: join(windowsPowerShell, 'Modules') }, stdio: ['pipe', 'ignore', 'pipe'] });
    let stage = ''; child.stderr.on('data', bytes => { const match = /CERTIFICATE_ERROR:([a-z-]+):([a-zA-Z0-9_.,:-]+)/.exec(bytes.toString()); if (match) stage = match[1] + ':' + match[2]; });
    child.stdin.on('error', () => {});
    const timer = setTimeout(() => { child.kill(); reject(Error('证书生成超时')); }, 30000);
    child.on('error', () => { clearTimeout(timer); reject(Error('无法启动 Windows 证书工具')); });
    child.on('exit', code => { clearTimeout(timer); code === 0 ? resolve() : reject(Error('Windows 证书生成失败' + (stage ? '（' + stage + '）' : ''))); });
    child.stdin.end(JSON.stringify(input));
  });
}
function closeServer(server) {
  const closed = new Promise(resolve => server.close(resolve));
  server.closeAllConnections();
  return closed;
}

// Keep the shared gateway alive while individual interfaces come and go.
// A listener can only bind the exact address already chosen by the user.
export class GatewayListeners {
  constructor(config, gateway, published, { interfaces = addresses, interval = 5000 } = {}) {
    this.config = config;
    this.gateway = gateway;
    this.published = published;
    this.interfaces = interfaces;
    this.interval = interval;
    this.bindings = new Map();
    this.errors = {};
    this.pending = Promise.resolve();
    this.targets = [{ key:config.mode === 'existing' ? 'lan' : 'easytier', host:config.host, primary:true }];
    if (config.mode !== 'existing' && config.lanHost && config.lanHost !== config.host) {
      this.targets.push({key:'lan', host:config.lanHost});
    }
  }
  async check(primaryError = this.primaryError) {
    if (this.closed) return;
    this.primaryError = primaryError;
    clearTimeout(this.timer);
    const pending = this.pending.catch(() => {}).then(() => this.refresh());
    this.pending = pending;
    try { await pending; }
    finally {
      if (!this.closed && this.pending === pending) {
        this.nextCheckAt = new Date(Date.now() + this.interval).toISOString();
        this.timer = setTimeout(() => this.check().catch(() => {}), this.interval).unref();
      }
    }
  }
  async refresh() {
    if (this.closed) return;
    const online = new Set(this.interfaces().map(row => row.address));
    for (const {key, host, primary} of this.targets) {
      const previous = this.bindings.get(key);
      const unavailable = (primary && this.primaryError) || (!online.has(host) && '网卡地址暂不可用');
      if (!unavailable && previous?.listening) continue;
      delete this.published[key];
      if (primary) delete this.published.primary;
      if (previous) {
        this.bindings.delete(key);
        await closeServer(previous);
      }
      if (unavailable) { this.errors[key] = unavailable; continue; }
      const server = this.gateway.createListener();
      try {
        await new Promise((resolve, reject) => {
          server.once('error', reject);
          server.listen(this.config.port, host, () => { server.off('error', reject); resolve(); });
        });
        server.on('error', () => { if (this.bindings.get(key) === server) void closeServer(server); });
        server.once('close', () => {
          if (this.closed || this.bindings.get(key) !== server) return;
          this.bindings.delete(key);
          delete this.published[key];
          if (primary) delete this.published.primary;
          this.errors[key] = '监听已中断，正在重试';
        });
        this.bindings.set(key, server);
        this.published[key] = `https://${host}:${this.config.port}`;
        if (primary) this.published.primary = this.published[key];
        delete this.errors[key];
      } catch (error) {
        this.errors[key] = error.code === 'EADDRINUSE' ? '远控端口被占用' : '无法监听远控地址';
        await closeServer(server);
      }
    }
  }
  async close() {
    this.closed = true;
    clearTimeout(this.timer);
    await this.pending.catch(() => {});
    await Promise.all([...this.bindings.values()].map(closeServer));
    this.bindings.clear();
    // The original server owns shared state and subscriptions. Only dispose
    // them once all per-interface listeners have stopped.
    await closeServer(this.gateway.server);
  }
}

export class GatewayRuntime {
  constructor(root) { this.root = root; this.active = null; }
  async prepareIdentity() {
    const secrets = join(this.root, 'secrets'); await mkdir(secrets, { recursive: true, mode: 0o700 });
    if (process.platform === 'darwin') {
      if (!(await lstat(secrets)).isDirectory()) throw Error('证书目录必须是本机独立目录');
      await chmod(secrets, 0o700);
    }
    const identityPath = join(secrets, 'gateway-identity.local.json');
    let identity = await readJson(identityPath, null);
    const pfx = join(secrets, 'gateway.p12'), certificate = join(secrets, 'gateway.crt');
    if (!identity) {
      // Do not silently replace a partial pre-existing identity.
      for (const file of [pfx, certificate]) {
        const existing = await lstat(file).catch(error => { if (error.code !== 'ENOENT') throw error; });
        if (existing) throw Error('证书存在但身份配置缺失，请先修复数据目录');
      }
      identity = { deviceId: randomUUID(), password: randomBytes(32).toString('hex') };
      await createCertificate({ pfx, certificate, password: identity.password }); await atomicJson(identityPath, identity);
    }
    const cert = new X509Certificate(await readFile(certificate));
    this.identity = { ...identity, fingerprint: cert.fingerprint256.replaceAll(':', '').toLowerCase() };
    this.tls = { pfx: await readFile(pfx), passphrase: identity.password };
  }
  async candidate(config, primaryError) {
    const devicesPath = join(this.root, 'secrets', 'devices.local.json');
    const devices = await readJson(devicesPath, []);
    const binary = process.platform === 'darwin' ? await resolveDesktopBinary(config.codexBinary) : config.codexBinary;
    const bridge = new DesktopBridge(config.threads, {
      historyReader: binary ? new HistoryReader(binary) : undefined,
      backgroundHistoryReader: binary ? new HistoryReader(binary) : undefined,
      allowSelectedChats: config.allowSelectedChats,
      chatCreator: binary ? new ChatCreator(binary) : undefined
    });
    const connectionAddresses = {};
    const gateway = createGateway({ tls: this.tls, bridge, desktopVersion, deviceId: this.identity.deviceId, deviceName: config.name, connectionAddresses, devices, saveDevices: value => atomicJson(devicesPath, value) });
    const listeners = new GatewayListeners(config, gateway, connectionAddresses);
    gateway.server.on('controlAction', event => { void appendFile(join(this.root, 'actions.local.jsonl'), JSON.stringify(event) + '\n', { mode: 0o600 }).catch(() => {}); });
    try {
      await listeners.check(primaryError);
      if (!listeners.bindings.size) throw Error('无法监听远控地址，请检查端口占用和网卡状态');
    } catch (error) { bridge.close(); await listeners.close(); throw error; }
    void bridge.connect();
    return { config, gateway, bridge, listeners };
  }
  async start(config, primaryError = null) {
    if (!addresses().some(row => (!primaryError && row.address === config.host) ||
        (config.mode !== 'existing' && row.address === config.lanHost))) {
      throw Error('远控 IP 尚未出现在本机网卡，请先连接组网或调整地址');
    }
    if (!this.identity) await this.prepareIdentity();
    const prior = this.active;
    if (prior && JSON.stringify(prior.config) === JSON.stringify(config)) {
      await prior.listeners.check(primaryError);
      if (!prior.listeners.bindings.size) throw Error('无法监听远控地址，请检查端口占用和网卡状态');
      return this.status();
    }
    if (prior && prior.config.port === config.port) {
      await this.stop();
      try { this.active = await this.candidate(config, primaryError); }
      catch (error) { this.active = await this.candidate(prior.config, prior.listeners.primaryError).catch(() => null); throw error; }
    } else {
      const next = await this.candidate(config, primaryError); await this.stop(); this.active = next;
    }
    return this.status();
  }
  status() {
    const active = this.active;
    const listening = active?.listeners;
    return { running: !!listening?.bindings.size, mode: active?.config.mode || null, address: listening?.published.primary || null,
      lanAddress: listening?.published.lan || null, easytierAddress: listening?.published.easytier || null,
      listenerErrors: { ...listening?.errors }, nextListenerCheckAt: listening?.nextCheckAt || null,
      desktopConnected: active?.bridge.client?.initialized === true,
      fingerprint: this.identity?.fingerprint, deviceId: this.identity?.deviceId,
      chats: active?.bridge.snapshot().map(row => ({
        id: row.id, name: row.name, ready: row.ready, writable: row.writable,
        historyReady: !!row.historyReady, connectionMode: row.connectionMode, connectionNotice: row.connectionNotice
      })) || [],
      devices: active?.gateway.listDevices() || [] };
  }
  pairing(rotate = false) {
    if (!this.active) throw Error('请先启动手机连接服务');
    if (!this.active.listeners.published.primary) throw Error('所选配对地址当前未监听，请等待网卡恢复或重新选择地址');
    const gateway = this.active.gateway; if (rotate) gateway.rotatePairing();
    return { address: this.status().address, fingerprint: this.identity.fingerprint, code: gateway.pairingCode, expiresAt: new Date(gateway.pairingUntil).toISOString() };
  }
  async stop() {
    const active = this.active; if (!active) return;
    this.active = null; active.bridge.close();
    await active.listeners.close();
  }
}
