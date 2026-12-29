// Usage: node scripts/mobile-tests/peer.mjs <fixture pair.local.json>
// Start only the locally built no-TUN test peer. All bootstrap and gateway
// connections terminate on loopback. No persistent or real ET configuration.
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { readFile, realpath, lstat, writeFile, rm } from 'node:fs/promises';
import { createServer } from 'node:net';
import { resolve, dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const repo = fileURLToPath(new URL('../../', import.meta.url));
const source = process.argv[2];
if (!/^\.local\/codex-lan-mobile-test-[a-zA-Z0-9]{6}\/pair\.local\.json$/.test(source)) throw Error('Invalid fixture');
const file = resolve(repo, source);
const stat = await lstat(file);
if (!stat.isFile() || stat.uid !== process.getuid() || (stat.mode & 0o077) || await realpath(file) !== file) throw Error('Invalid fixture');
const qr = JSON.parse(await readFile(file, 'utf8'));
if (!/^https:\/\/127\.0\.0\.1:\d{4,5}$/.test(qr.address) || qr.networkMode !== 'lan' ||
    !/^[0-9a-f]{32}$/.test(qr.code) || !/^[0-9a-f]{64}$/.test(qr.fingerprint) ||
    !(Date.parse(qr.expiresAt)>Date.now())) throw Error('Invalid fixture');
const testFile = join(dirname(file),'et.local.json');
const listener = createServer();
listener.listen(0,'127.0.0.1');
await once(listener, 'listening');
const port = listener.address().port;
const network = { name:'codex-test-' + randomBytes(5).toString('hex'),secret:randomBytes(20).toString('hex'),
  peers:'tcp://127.0.0.1:' + port,dhcp:true,networkCidr:'10.231.94.1/24' };
const cfg = [
  'instance_name = "codex-lan-test-peer"', 'hostname = "codex-test"', 'dhcp = false', 'ipv4 = "10.231.94.1/24"',
  'listeners = ["' + network.peers + '"]', '[network_identity]',
  'network_name = "' + network.name + '"','network_secret = "' + network.secret + '"',
  '[flags]', 'private_mode = true', 'no_tun = true', 'use_smoltcp = true', 'enable_ipv6 = false',
  'disable_tcp_hole_punching = true', 'disable_udp_hole_punching = true', 'disable_p2p = true',
  'disable_relay_data = true', 'enable_encryption = true', ''
].join('\n');
listener.close();
await once(listener,'close');
const host = spawn(join(repo,'.local/et-target/peer'),[],{stdio:['pipe','pipe','ignore']});
const closed = once(host,'close');
const quit = new Promise(resolve => {
  for (const sig of ['SIGINT','SIGTERM','SIGHUP']) process.once(sig,resolve);
});
let wrote = false;
try {
  host.stdin.write(cfg+'\0');
  const started = await Promise.race([once(host.stdout,'data'),closed]);
  if (String(started[0]).trim()!=='ready') throw Error('Test peer failed');
  const invitation = {...qr,networkMode:'easytier',address:qr.address.replace('127.0.0.1','10.231.94.1'),easytier:network};
  await writeFile(testFile,JSON.stringify(invitation),{flag:'wx',mode:0o600});
  wrote = true;
  console.log(JSON.stringify({port}));
  await Promise.race([quit,closed]);
} finally {
  host.stdin.end();
  if (wrote) await rm(testFile,{force:true});
  await closed;
}
