import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { join } from 'node:path';
const execute = promisify(execFile);

async function processStartedAt(pid) {
  if (process.platform === 'darwin') {
    // Only inspect the start time. Command lines can contain private links.
    const { stdout } = await execute('/bin/ps', ['-p', String(pid), '-o', 'lstart='],
      { env: { LC_ALL: 'C' }, timeout: 5000 });
    const value = Date.parse(stdout.trim());
    return Number.isFinite(value) ? value : null;
  }
  if (process.platform !== 'win32') return null;
  const script = '$p=Get-Process -Id ' + pid + ' -ErrorAction Stop;([DateTimeOffset]$p.StartTime.ToUniversalTime()).ToUnixTimeMilliseconds()';
  const { stdout } = await execute(join(process.env.SystemRoot || 'C:/Windows', 'System32/WindowsPowerShell/v1.0/powershell.exe'),
    ['-NoProfile', '-NonInteractive', '-Command', script], { windowsHide: true, timeout: 10000 });
  const value = Number(stdout.trim());
  if (!Number.isFinite(value) || value <= 0) throw Error('Invalid process creation time');
  return value;
}

// PIDs can be reused after reboot. A process born after the lock was written
// cannot own it. Inspection failures remain conservative and preserve the lock.
export async function managerLockOwnerAlive(pid, writtenAt, { kill = process.kill, startedAt = processStartedAt } = {}) {
  if (!Number.isSafeInteger(pid) || pid <= 0) return false;
  try { kill(pid, 0); } catch (error) { return error.code !== 'ESRCH'; }
  try {
    const began = await startedAt(pid);
    return began == null || !Number.isFinite(writtenAt) || began <= writtenAt + 1000;
  } catch { return true; }
}
