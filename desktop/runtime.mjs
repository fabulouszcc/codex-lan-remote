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
  async candidate(config) {
    if (!addresses().some(row => row.address === config.host)) throw Error('远控 IP 尚未出现在本机网卡；请先连接组网或调整地址');
    const devicesPath = join(this.root, 'secrets', 'devices.local.json');
    const devices = await readJson(devicesPath, []);
    const binary = process.platform === 'darwin' ? await resolveDesktopBinary(config.codexBinary) : config.codexBinary;
    const bridge = new DesktopBridge(config.threads, {
      historyReader: binary ? new HistoryReader(binary) : undefined,
      backgroundHistoryReader: binary ? new HistoryReader(binary) : undefined,
      allowSelectedChats: config.allowSelectedChats,
      chatCreator: binary ? new ChatCreator(binary) : undefined
    });
    const connectionAddresses={ primary:`https://${config.host}:${config.port}`, ...(config.lanHost ? {lan:`https://${config.lanHost}:${config.port}`} : {}) };
    const gateway = createGateway({ tls: this.tls, bridge, desktopVersion, deviceId: this.identity.deviceId, deviceName: config.name, connectionAddresses, devices, saveDevices: value => atomicJson(devicesPath, value) });
    const servers=[gateway.server];
    gateway.server.on('controlAction', event => { void appendFile(join(this.root, 'actions.local.jsonl'), JSON.stringify(event) + '\n', { mode: 0o600 }).catch(() => {}); });
    try {
      await new Promise((resolve, reject) => { gateway.server.once('error', reject); gateway.server.listen(config.port, config.host, resolve); });
      if(config.lanHost && config.lanHost!==config.host){const lan=gateway.createListener();servers.push(lan);await new Promise((resolve,reject)=>{lan.once('error',reject);lan.listen(config.port,config.lanHost,resolve);});}
    } catch { bridge.close(); for(const server of servers){server.closeAllConnections();server.close();} throw Error('无法监听远控地址，请检查端口占用和网卡状态'); }
    void bridge.connect();
    return { config, gateway, bridge, servers };
  }
  async start(config) {
    if (!this.identity) await this.prepareIdentity();
    const prior = this.active;
    if (prior && JSON.stringify(prior.config) === JSON.stringify(config)) return this.status();
    if (prior && prior.config.port === config.port) {
      await this.stop();
      try { this.active = await this.candidate(config); }
      catch (error) { this.active = await this.candidate(prior.config).catch(() => null); throw error; }
    } else {
      const next = await this.candidate(config); await this.stop(); this.active = next;
    }
    return this.status();
  }
  status() {
    const active = this.active;
    return { running: !!active, mode: active?.config.mode || null, address: active ? `https://${active.config.host}:${active.config.port}` : null,
      lanAddress: active?.config.lanHost ? `https://${active.config.lanHost}:${active.config.port}` : null,
      fingerprint: this.identity?.fingerprint, deviceId: this.identity?.deviceId,
      chats: active?.bridge.snapshot().map(row => ({
        id: row.id, name: row.name, ready: row.ready, writable: row.writable,
        historyReady: !!row.historyReady, connectionMode: row.connectionMode, connectionNotice: row.connectionNotice
      })) || [],
      devices: active?.gateway.listDevices() || [] };
  }
  pairing(rotate = false) {
    if (!this.active) throw Error('请先启动手机连接服务');
    const gateway = this.active.gateway; if (rotate) gateway.rotatePairing();
    return { address: this.status().address, fingerprint: this.identity.fingerprint, code: gateway.pairingCode, expiresAt: new Date(gateway.pairingUntil).toISOString() };
  }
  async stop() {
    const active = this.active; if (!active) return;
    this.active = null; active.bridge.close();
    await Promise.all(active.servers.map(server=>{server.closeAllConnections();return new Promise(resolve=>server.close(resolve));}));
  }
}
