import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import { rm } from 'node:fs/promises';
import { atomicJson, run, readJson } from './config.mjs';
import { managerLockOwnerAlive } from './manager-lock.mjs';
const script = fileURLToPath(new URL('../scripts/configure-desktop-autostart.ps1', import.meta.url));
export function supportsAutoStart(platform = process.platform) { return platform === 'win32'; }
// Independent of Windows login tasks and of the saved LAN/ET profile. In
// particular, a preference change must still work if the adapter is offline.
const followFile = root => join(root, 'codex-start.local.json');
export async function shouldFollowCodex(root) {
  try { return (await readJson(followFile(root), null))?.enabled === true; }
  catch (error) { if (error instanceof SyntaxError) return false; throw error; }
}
export async function setFollowCodex(root, enabled) {
  if (typeof enabled !== 'boolean') throw Error('请指定是否随 Codex 启动');
  await atomicJson(followFile(root), { enabled });
}
// A plugin host can be replaced while another chat is still open. Anchor a
// pause to the desktop process, falling back to the MCP client for CLI hosts.
// Inspect only ancestor executable names, never their command lines.
const pauseFile = root => join(root, 'codex-pause.local.json');
async function desktopOwner(fallback) {
  if (process.platform === 'darwin') {
    let pid = fallback;
    for (let i = 0; i < 12 && Number.isSafeInteger(pid) && pid > 1; i++) {
      const info = await run('/bin/ps', ['-p', String(pid), '-o', 'ppid=,comm='], {timeout:1000}).catch(() => null);
      const match = info?.stdout.trim().match(/^(\d+)\s+(.+)$/);
      if (!match) break;
      if (/(?:^|\/)(?:ChatGPT|Codex)$/.test(match[2])) return pid;
      pid = Number(match[1]);
    }
  }
  return fallback;
}
export async function pauseForCodex(root, hostPid) {
  await atomicJson(pauseFile(root), { pid:await desktopOwner(hostPid), at:Date.now() });
}
export async function pausedForCodex(root) {
  const pause = await readJson(pauseFile(root), null);
  return !!pause && await managerLockOwnerAlive(pause.pid, pause.at);
}
export const clearCodexPause = root => rm(pauseFile(root), { force:true });
async function invoke(root, flags) {
  await run(join(process.env.SystemRoot || 'C:/Windows', 'System32/WindowsPowerShell/v1.0/powershell.exe'),
    ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', script, '-DataDirectory', root, ...flags],
    {windowsHide:true, timeout:20000, maxBuffer:65536});
}
export async function configureAutoStart(root) {
  if (!supportsAutoStart()) return;
  try { await invoke(root, []); }
  catch { throw Error('配置已保存，但 Windows 自动恢复任务未能更新；请在设置中请求管理员启动后重新保存'); }
}
export async function startBackgroundTask(root) {
  if (!supportsAutoStart()) return false;
  const state = await readJson(join(root, 'autostart.local.json'), null);
  if (state?.kind !== 'windows-task' || state.configured !== true) return false;
  try { await invoke(root, ['-StartOnly']); return true; } catch { return false; }
}
