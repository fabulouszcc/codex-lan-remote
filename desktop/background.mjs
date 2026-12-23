import { join } from 'node:path';
import { dataRoot } from './client.mjs';
import { readJson, atomicJson } from './config.mjs';
import { supportsAutoStart } from './autostart.mjs';
const index = process.argv.indexOf('--data');
const root = index < 0 ? dataRoot() : process.argv[index + 1];
const config = await readJson(join(root, 'config.local.json'), null);
const enabled = supportsAutoStart() && config?.autoStart === true;
await atomicJson(join(root,'background-status.local.json'),{phase:'configured',enabled});
if (enabled) {
  await import('./daemon.mjs');
  await atomicJson(join(root,'background-status.local.json'),{phase:'ready',pid:process.pid});
}
