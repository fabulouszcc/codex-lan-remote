import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { adminCall, dataRoot } from '../desktop/client.mjs';
import { readJson } from '../desktop/config.mjs';

// Never call ensureManager here. Stopping must not start a new daemon.
async function shutdown() {
  const file = join(dataRoot(), 'manager.local.json');
  const endpoint = await readJson(file, null);
  if (!endpoint) return '手机连接后台未运行。';
  const status = await adminCall(endpoint, '/api/status', undefined, 3000);
  if (status.kind !== 'codex-lan-manager' || status.platform !== 'darwin') throw Error();
  if (status.pluginOwned) {
    await adminCall(endpoint, '/api/stop', {}, 10000);
    return '手机连接已暂停。插件仍可打开设置，如需取消下次自动恢复，请关闭「随 Codex 启动」。';
  }
  const response = await adminCall(endpoint, '/api/shutdown', {}, 10000);
  if (!response.stopping) throw Error();
  for (let i = 0; i < 80; i++) {
    await delay(125);
    const current = await readJson(file, null);
    if (!current) return '手机连接服务和本机设置后台已退出。';
    if (current.token !== endpoint.token) return '原后台已退出，新的后台仍在运行。';
  }
  throw Error();
}

try { console.log(await shutdown()); }
catch {
  console.error('无法确认本机后台已退出，请打开设置核对状态。');
  process.exitCode = 1;
}
