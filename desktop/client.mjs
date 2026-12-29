import { join } from 'node:path';
import { homedir } from 'node:os';
import { spawn } from 'node:child_process';
import { readJson } from './config.mjs';
import { fileURLToPath } from 'node:url';
import { pausedForCodex, shouldFollowCodex, startBackgroundTask, supportsAutoStart } from './autostart.mjs';
export function dataRoot({ platform = process.platform, env = process.env, home = homedir() } = {}) {
  if (env.CODEX_LAN_DATA_DIR) return env.CODEX_LAN_DATA_DIR;
  if (platform === 'darwin') return join(home, 'Library', 'Application Support', 'CodexLAN');
  if (!env.LOCALAPPDATA) throw Error('此插件需要 macOS 或 Windows 本地执行环境');
  return join(env.LOCALAPPDATA, 'CodexLAN');
}
export async function adminCall(endpoint, path, body, timeoutMs = 30000) {
  const base = new URL(endpoint.origin);
  if (base.protocol !== 'http:' || base.hostname !== '127.0.0.1' || base.username || base.password || base.pathname !== '/') throw Error('本机管理地址无效');
  const response = await fetch(new URL(path, base), { method: body === undefined ? 'GET' : 'POST',
    headers: { authorization: 'Bearer ' + endpoint.token, ...(body === undefined ? {} : { 'content-type': 'application/json' }) },
    body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(timeoutMs), redirect: 'error' });
  const result = await response.json(); if (!response.ok) throw Error(result.error || '本机连接设置不可用'); return result;
}
const starting = new Map();
export function ensureManager(root = dataRoot(), { mcpChildren } = {}) {
  if (starting.has(root)) return starting.get(root);
  const pending = findOrStartManager(root, mcpChildren).finally(() => starting.delete(root));
  starting.set(root, pending); return pending;
}
async function findOrStartManager(root, mcpChildren) {
  const path = join(root, 'manager.local.json');
  let endpoint = await readJson(path, null);
  const available = endpoint => endpoint && adminCall(endpoint, '/api/status', undefined, 1500).then(value => value.kind === 'codex-lan-manager', () => false);
  if (await available(endpoint)) return endpoint;
  const args = [fileURLToPath(new URL('./daemon.mjs', import.meta.url)), '--data', root];
  if (process.platform === 'darwin' && mcpChildren) {
    // Keep the desktop connection in the host's lifetime. A separate IPC
    // channel signals owner loss without sharing the MCP JSON-RPC streams.
    const child = spawn(process.execPath, [...args, '--foreground', '--no-browser', '--mcp-owner', '--mcp-host', String(process.ppid)], {
      stdio: ['ignore', 'ignore', 'ignore', 'ipc']
    });
    mcpChildren.add(child);
    // With an IPC-only stdio setup an explicit disconnect may not emit
    // "close". Track process exit, including failed spawns with no PID.
    child.on('error', () => { if (!child.pid) mcpChildren.delete(child); });
    child.once('exit', () => mcpChildren.delete(child));
  } else if (!await startBackgroundTask(root)) {
    const child = spawn(process.execPath, args, { detached: true, windowsHide: true, stdio: 'ignore', env: process.env });
    child.on('error', () => {}); child.unref();
  }
  for (let i = 0; i < 80; i++) {
    await new Promise(resolve => setTimeout(resolve, 250)); endpoint = await readJson(path, null);
    if (await available(endpoint)) return endpoint;
  }
  throw Error('后台启动失败，请检查管理端口占用或用启动脚本查看错误');
}
export async function restoreAutoStart(root = dataRoot(), platform = process.platform, { mcpChildren } = {}) {
  if (platform === 'darwin') {
    if (!mcpChildren || !await shouldFollowCodex(root) || await pausedForCodex(root)) return null;
    if (!await readJson(join(root, 'config.local.json'), null)) return null;
    return ensureManager(root, { mcpChildren });
  }
  if (!supportsAutoStart(platform)) return null;
  const config = await readJson(join(root, 'config.local.json'), null);
  // Initialization is not permission to enable a previously disabled service.
  if (config?.autoStart !== true) return null;
  return ensureManager(root);
}

// A second Codex window can outlive the MCP process that owns the manager.
// Only take over after that process is gone. Never issue /api/start against
// a live manager: the user may have deliberately paused the gateway.
export function followManager({ root = dataRoot(), platform = process.platform, mcpChildren, interval = 10000 }) {
  let timer, stopped = false, current, pending;
  const check = async () => {
    if (Number.isSafeInteger(current?.pid) && current.pid > 0) {
      try { process.kill(current.pid, 0); return; }
      catch (error) { if (error.code !== 'ESRCH') return; }
    }
    current = await restoreAutoStart(root, platform, { mcpChildren });
  };
  const poll = () => {
    pending = check().catch(() => console.error('手机连接自动恢复失败，请在设置中检查后台状态。')).finally(() => {
      if (!stopped && platform === 'darwin') timer = setTimeout(poll, interval).unref();
    });
  };
  poll();
  return async () => { stopped = true; clearTimeout(timer); await pending; };
}
