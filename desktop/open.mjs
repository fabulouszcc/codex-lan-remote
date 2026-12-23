import { spawn } from 'node:child_process';
import { ensureManager } from './client.mjs';
import { run } from './config.mjs';
const endpoint = await ensureManager(); const url = endpoint.origin + '/#' + endpoint.token;
if (process.argv.includes('--print')) console.log(url);
else if (process.platform === 'darwin') {
  // Avoid echoing a failed command containing the management token.
  await run('/usr/bin/open', [url], { timeout: 15000 }).catch(() => { throw Error('无法打开浏览器，请通过插件入口打开手机连接设置'); });
}
else { const child = spawn('rundll32.exe', ['url.dll,FileProtocolHandler', url], { windowsHide: true, stdio: 'ignore' }); child.unref(); }
