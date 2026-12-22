// Long-lived Codex app-server JSON-RPC client used as the desktop bridge when
// the private Codex desktop coordination pipe is unavailable.
import { spawn } from 'node:child_process';
import { EventEmitter } from 'node:events';
import { createInterface } from 'node:readline';
import { resolveDesktopBinary } from './desktop-binary.mjs';

export class AppServerClient extends EventEmitter {
  constructor({ binary, clientName = 'codex_lan_bridge', clientVersion = '0.5.0', requestTimeoutMs = 30000 } = {}) {
    super();
    this.binary = binary;
    this.clientName = clientName;
    this.clientVersion = clientVersion;
    this.requestTimeoutMs = requestTimeoutMs;
    this.pending = new Map();
    this.sequence = 0;
    this.initialized = false;
    this.closed = false;
    this.child = null;
    this.lines = null;
  }

  async connect() {
    if (this.closed) throw new Error('桥接连接已关闭');
    if (this.initialized) return;
    if (this.connecting) return this.connecting;
    this.connecting = this.#open();
    try { await this.connecting; } finally { this.connecting = null; }
  }

  async #open() {
    const binary = await resolveDesktopBinary(this.binary);
    const child = spawn(binary, ['app-server', '--listen', 'stdio://'], { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
    this.child = child;
    child.stderr.on('data', () => {});
    child.stdin.on('error', () => {});
    const failed = () => {
      if (this.child !== child) return;
      this.child = null; this.initialized = false;
      for (const entry of this.pending.values()) { clearTimeout(entry.timer); entry.reject(new Error('桌面接口连接不可用')); }
      this.pending.clear();
      if (!this.closed) this.emit('disconnected');
    };
    child.on('error', failed);
    child.on('exit', failed);
    this.lines = createInterface({ input: child.stdout });
    this.lines.on('line', line => {
      let value; try { value = JSON.parse(line); } catch { return; }
      if (typeof value?.method === 'string' && value.id !== undefined) {
        // Server-initiated request (approval, user input, ...).
        this.emit('request', value);
        return;
      }
      if (typeof value?.method === 'string') {
        this.emit('notification', value);
        return;
      }
      const request = this.pending.get(value?.id);
      if (!request) return;
      this.pending.delete(value.id);
      clearTimeout(request.timer);
      if (value.error) {
        const error = new Error(value.error.message || '桌面接口请求失败');
        error.code = value.error.code;
        request.reject(error);
      } else request.resolve(value.result);
    });
    await this.request('initialize', { clientInfo: { name: this.clientName, version: this.clientVersion }, capabilities: { experimentalApi: true } });
    this.notify('initialized');
    this.initialized = true;
  }

  notify(method, params) {
    if (!this.child?.stdin?.writable) throw new Error('桌面接口未连接');
    const message = { method };
    if (params !== undefined) message.params = params;
    this.child.stdin.write(JSON.stringify(message) + '\n');
  }

  request(method, params, timeoutMs = this.requestTimeoutMs) {
    if (!this.child?.stdin?.writable) return Promise.reject(new Error('桌面接口未连接'));
    return new Promise((resolve, reject) => {
      const id = ++this.sequence;
      const timer = setTimeout(() => { this.pending.delete(id); reject(new Error(`桌面接口 ${method} 超时`)); }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      const message = { id, method };
      if (params !== undefined) message.params = params;
      this.child.stdin.write(JSON.stringify(message) + '\n', error => {
        if (error) { this.pending.delete(id); clearTimeout(timer); reject(new Error('桌面接口连接不可用')); }
      });
    });
  }

  respond(id, result) {
    if (!this.child?.stdin?.writable) return;
    this.child.stdin.write(JSON.stringify({ id, result }) + '\n');
  }

  respondError(id, code, message) {
    if (!this.child?.stdin?.writable) return;
    this.child.stdin.write(JSON.stringify({ id, error: { code, message } }) + '\n');
  }

  close() {
    this.closed = true;
    const child = this.child; this.child = null; this.initialized = false;
    for (const entry of this.pending.values()) { clearTimeout(entry.timer); entry.reject(new Error('桥接连接已关闭')); }
    this.pending.clear();
    try { this.lines?.close(); } catch {}
    try { child?.stdin?.end(); } catch {}
    const timer = setTimeout(() => { try { child?.kill(); } catch {} }, 500);
    timer.unref?.();
  }
}