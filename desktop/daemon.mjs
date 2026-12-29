import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { mkdir, rm, rmdir, stat, readFile, writeFile } from 'node:fs/promises';
import { createManager } from './manager.mjs';
import { atomicJson, protectDirectory, readJson, run } from './config.mjs';
import { dataRoot, adminCall } from './client.mjs';
import { setTimeout as wait } from 'node:timers/promises';
import { configureAutoStart, supportsAutoStart } from './autostart.mjs';
import { managerLockOwnerAlive } from './manager-lock.mjs';
const here = dirname(fileURLToPath(import.meta.url));
const root = resolve(process.argv.includes('--data') ? process.argv[process.argv.indexOf('--data') + 1] : dataRoot());
const foreground = process.platform === 'darwin' && process.argv.includes('--foreground');
const mcpOwned = foreground && process.argv.includes('--mcp-owner');
const hostPid = mcpOwned && process.argv.includes('--mcp-host') ? Number(process.argv[process.argv.indexOf('--mcp-host') + 1]) : process.ppid;
const resume = foreground && process.argv.includes('--resume');
const endpointFile = join(root, 'manager.local.json');
async function openSettings(url) {
  if (resume || mcpOwned || process.argv.includes('--no-browser')) return;
  // The fragment is a local admin credential. Never log the URL or the command.
  try { await run('/usr/bin/open', [url], { timeout: 10000 }); }
  catch { console.error('设置页未能自动打开。请保留此窗口，再次打开手机连接设置。'); }
}
async function reuseManager() {
  if (!foreground) return;
  for (let i = 0; i < 16; i++) {
    const endpoint = await readJson(endpointFile, null);
    if (endpoint) {
      const status = await adminCall(endpoint, '/api/status', undefined, 1500).catch(() => null);
      if (status?.kind === 'codex-lan-manager' && status.platform === 'darwin') {
        if (resume) {
          // Never take another instance's lock or interrupt active phone sessions.
          if (!status.foreground && !status.gateway?.chats?.some(chat => chat.ready)) {
            console.error('已有独立后台。请先停止手机连接后台，再从 Codex 运行「恢复手机实时连接.command」。');
            process.exitCode = 1;
            return;
          }
          try {
            const current = status.gateway.running ? status : await adminCall(endpoint, '/api/start', {});
            console.error(current.gateway.chats.some(chat => chat.ready)
              ? '已复用现有连接，桌面已有就绪会话。'
              : '已复用现有网关。请在手机选中聊天，确认桌面会话就绪。');
          } catch {
            console.error('无法恢复已有连接，请在手机连接设置中检查网卡和已保存的配置。');
            process.exitCode = 1;
          }
          return;
        }
        console.error(status.foreground ? '已复用正在运行的前台实例。' :
          '已有独立后台在运行。切换到前台模式前，请先用「停止手机连接后台」退出原实例。');
        await openSettings(new URL(endpoint.origin).origin + '/#' + endpoint.token);
        return;
      }
      if (!status) break;
    }
    await wait(125);
  }
  console.error('已有手机连接进程，但暂时无法核实状态。请稍后重试。');
  process.exitCode = 1;
}
await protectDirectory(root);
const lock = join(root, 'manager.lock');
try { await mkdir(lock); }
catch (error) {
  if (error.code !== 'EEXIST') throw error;
  const owner = Number(await readFile(join(lock, 'pid'), 'utf8').catch(() => '0'));
  if ((!owner && Date.now() - (await stat(lock)).mtimeMs < 30000) ||
      (owner > 0 && await managerLockOwnerAlive(owner, (await stat(join(lock, 'pid'))).mtimeMs))) {
    await reuseManager();
    process.exit(process.exitCode || 0);
  }
  // Only this fixed lock directory, never a configurable recursive target.
  await rm(join(lock, 'pid'), { force: true }); await rmdir(lock); await mkdir(lock);
}
await writeFile(join(lock, 'pid'), String(process.pid), { mode: 0o600 });
let manager;
try {
  manager = await createManager({ root, foreground, hostPid, pluginOwned: mcpOwned, assets: join(here, 'web'), binDir: join(here, '..', 'vendor', 'easytier'), port: Number(process.env.CODEX_LAN_MANAGER_PORT || 19547), onShutdown: close, syncAutoStart: configureAutoStart });
  await atomicJson(endpointFile, { origin: new URL(manager.url).origin, token: manager.token, pid: process.pid });
  const config = await readJson(join(root, 'config.local.json'), null);
  if (mcpOwned || (supportsAutoStart() && config?.autoStart === true)) void manager.restore().catch(() => {});
  console.error(foreground ? '手机连接正在前台运行。请保留此窗口，按 Ctrl+C 退出。' : 'Codex 手机连接后台已启动（仅本机设置入口）');
} catch (error) {
  await rm(join(lock, 'pid'), { force: true }); await rmdir(lock);
  console.error('Codex 手机连接后台启动失败：' + error.message); process.exit(1);
}
let closing = false;
async function close(exitCode = 0) {
  if (closing) return; closing = true;
  await manager.close(); await rm(endpointFile, { force: true });
  await rm(join(lock, 'pid'), { force: true }); await rmdir(lock); process.exit(exitCode);
}
process.on('SIGINT', () => close()); process.on('SIGTERM', () => close());
if (foreground) {
  process.on('SIGHUP', () => close());
  if (mcpOwned) {
    process.once('disconnect', () => close());
    if (!process.connected) await close();
  }
  if (resume) {
    try {
      // Use the normal serialized start path without editing the saved
      // configuration, invoking the pairing API or enabling login auto-start.
      const status = await adminCall({ origin: new URL(manager.url).origin, token: manager.token }, '/api/start', {});
      console.error(status.gateway.running
        ? '手机连接网关已恢复，等待手机选择聊天并确认桌面实时连接。'
        : '正在恢复手机连接。');
    } catch {
      console.error('未能恢复连接，请在「打开手机连接设置.command」中核对已保存的网卡与端口。');
      await close(1);
    }
  }
  await openSettings(manager.url);
}
