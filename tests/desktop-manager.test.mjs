import test from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { mkdtemp, mkdir, rm, readdir, stat, writeFile, readFile } from 'node:fs/promises';
import { connect, createSecureContext, createServer } from 'node:tls';
import { X509Certificate } from 'node:crypto';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import http from 'node:http';
import { createManager } from '../desktop/manager.mjs';
import { ConfigStore, validateConfig, chatScope, assertNoSubnetConflict, dpapi, addresses } from '../desktop/config.mjs';
import { EasyTierManager } from '../desktop/easytier.mjs';
import { managerLockOwnerAlive } from '../desktop/manager-lock.mjs';
import { GatewayRuntime } from '../desktop/runtime.mjs';
test('manager lock rejects a reused PID without killing its unrelated process', async () => {
  const calls=[];
  assert.equal(await managerLockOwnerAlive(123,1000,{kill:(pid,signal)=>calls.push([pid,signal]),startedAt:async()=>5000}),false);
  assert.deepEqual(calls,[[123,0]]);
  assert.equal(await managerLockOwnerAlive(123,5000,{kill:()=>{},startedAt:async()=>1000}),true);
  assert.equal(await managerLockOwnerAlive(123,1000,{kill:()=>{},startedAt:async()=>{throw Error('denied');}}),true);
  assert.equal(await managerLockOwnerAlive(123,1000,{kill:()=>{throw Object.assign(Error('gone'),{code:'ESRCH'});}}),false);
});
const assets = new URL('../desktop/web/', import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1');

async function recoveryFixture(t, { failCount = 2, autoStart = true } = {}) {
  const host = addresses()[0]?.address;
  if (!host) { t.skip('No IPv4 interface'); return; }
  const root = await mkdtemp(join(tmpdir(), 'codex-lan-recovery-'));
  let calls = 0, running = false;
  const saved = { mode: 'existing', host, port: 9443, allowSelectedChats: true, autoStart };
  const runtime = { status: () => ({ running }), stop: async () => { running = false; }, start: async () => { if (++calls <= failCount) throw Error('network not ready'); running = true; } };
  const easytier = { status: () => ({ owned: false }), stop: async () => {} };
  const store = { load: async () => saved, public: async () => saved, save: async input => Object.assign(saved, input) };
  const manager = await createManager({ root, platform:'win32', assets: decodeURIComponent(assets), port: 0, runtime, easytier, store, restoreDelays: [20] });
  t.after(() => manager.close());
  const post = (path, body = {}) => fetch(new URL(path, manager.url), { method: 'POST', headers: { authorization: 'Bearer ' + manager.token, 'content-type': 'application/json' }, body: JSON.stringify(body) });
  return { manager, calls: () => calls, post };
}

test('login restore retries a late network until the gateway is listening', async t => {
  const f = await recoveryFixture(t); if (!f) return;
  await f.manager.restore();
  assert.equal((await f.manager.status()).recovery.state, 'waiting');
  const deadline = Date.now() + 2000;
  while (!(await f.manager.status()).gateway.running && Date.now() < deadline) await new Promise(resolve => setTimeout(resolve, 10));
  const state = await f.manager.status();
  assert.equal(state.gateway.running, true); assert.equal(state.recovery.state, 'ready'); assert.equal(f.calls(), 3);
  await new Promise(resolve => setTimeout(resolve, 60)); assert.equal(f.calls(), 3);
});

test('manual stop cancels a pending login retry instead of restarting the connection', async t => {
  const f = await recoveryFixture(t, { failCount: 1000 }); if (!f) return;
  await f.manager.restore(); assert.equal((await f.post('/api/stop')).status, 200);
  const calls = f.calls(); await new Promise(resolve => setTimeout(resolve, 80));
  assert.equal(f.calls(), calls); assert.equal((await f.manager.status()).gateway.running, false);
  assert.equal((await f.manager.status()).recovery.nextRetryAt, null);
});

test('saving disabled auto-start cancels pending recovery and does not start a gateway', async t => {
  const f = await recoveryFixture(t, { failCount: 1000 }); if (!f) return;
  await f.manager.restore(); assert.equal((await f.post('/api/config', { autoStart: false })).status, 200);
  const calls = f.calls(); await new Promise(resolve => setTimeout(resolve, 80)); await f.manager.restore();
  assert.equal(f.calls(), calls); assert.equal((await f.manager.status()).recovery.state, 'idle');
});

test('an opted-out login never starts the saved connection', async t => {
  const f = await recoveryFixture(t, { autoStart: false }); if (!f) return;
  await f.manager.restore(); await new Promise(resolve => setTimeout(resolve, 50)); assert.equal(f.calls(), 0);
});

test('saving auto-start synchronizes only the explicitly configured manager integration', async t => {
  const root=await mkdtemp(join(tmpdir(),'codex-lan-auto-save-'));let saved=null;const calls=[];
  const runtime={status:()=>({running:false}),stop:async()=>{}};
  const easytier={status:()=>({owned:false}),stop:async()=>{}};
  const store={load:async()=>saved,public:async()=>saved,save:async value=>{saved=value;return value;}};
  const manager=await createManager({root,platform:'win32',assets:decodeURIComponent(assets),port:0,runtime,easytier,store,syncAutoStart:async path=>{assert.equal(path,root);calls.push(saved.autoStart);}});t.after(()=>manager.close());
  for(const autoStart of [true,false]) {
    const response=await fetch(new URL('/api/config',manager.url),{method:'POST',headers:{authorization:'Bearer '+manager.token,'content-type':'application/json'},body:JSON.stringify({autoStart})});
    assert.equal(response.status,200);
  }
  assert.deepEqual(calls,[true,false]);
});

test('automatic start failures remain visible in bounded manager events', async t => {
  const host=addresses()[0]?.address;if(!host)return;
  const root=await mkdtemp(join(tmpdir(),'codex-lan-start-error-')),saved={mode:'existing',host,port:9443,allowSelectedChats:true};
  const runtime={status:()=>({running:false}),stop:async()=>{},start:async()=>{throw Error('fixture startup failure');}};
  const easytier={status:()=>({owned:false}),stop:async()=>{}};
  const manager=await createManager({root,assets:decodeURIComponent(assets),port:0,runtime,easytier,store:{load:async()=>saved,public:async()=>saved}});t.after(()=>manager.close());
  await assert.rejects(manager.start(),/fixture startup failure/);assert.equal((await manager.status()).events.at(-1).message,'连接启动失败：fixture startup failure');
});

test('generate-and-apply validates mobile CIDR before changing LAN, then starts bundled ET and returns its QR', async t => {
  const host=addresses().find(row=>!row.address.endsWith('.0')&&!row.address.endsWith('.255'))?.address;if(!host)return;
  const root=await mkdtemp(join(tmpdir(),'codex-lan-pair-apply-')),store=new ConfigStore(root);
  await store.save({mode:'existing',host,port:9443,allowSelectedChats:true});let starts=0,rotations=0;
  const runtime={active:{config:{...validateConfig(await store.load()),secretCipher:undefined}},status:()=>({running:true}),stop:async()=>{},start:async config=>{starts++;runtime.active={config};},pairing:rotate=>{if(rotate)rotations++;return{address:`https://${runtime.active.config.host}:9443`,fingerprint:'a'.repeat(64),code:`test_${rotations}`,expiresAt:'2100-01-01T00:00:00Z'};}};
  const easytier={child:null,status:()=>({owned:false}),start:async()=>{easytier.child={};},stop:async()=>{easytier.child=null;}};
  const manager=await createManager({root,platform:'win32',assets:decodeURIComponent(assets),port:0,runtime,easytier,store});t.after(()=>manager.close());
  const input={mode:'bundled',apply:true,rotate:true,phoneCidr:'invalid',config:{mode:'bundled',host,port:9443,allowSelectedChats:true,easytier:{name:'fixture',cidr:host+'/24',peers:['tcp://example.invalid:11010'],listenPort:11011,rpcPort:15899}}};
  const request=()=>fetch(new URL('/api/pairing',manager.url),{method:'POST',headers:{authorization:'Bearer '+manager.token,'content-type':'application/json'},body:JSON.stringify(input)});
  assert.equal((await request()).status,400);assert.equal(starts,0);assert.equal((await store.load()).mode,'existing');assert.equal(rotations,0);
  input.phoneCidr=host.split('.').slice(0,3).join('.')+(host.endsWith('.2')?'.3/24':'.2/24');
  const response=await request();assert.equal(response.status,200);const info=await response.json();assert.equal(info.networkMode,'easytier');assert.equal(info.easytier.cidr,input.phoneCidr);assert.equal(starts,1);assert.equal(rotations,1);
  delete input.phoneCidr;input.apply=false;delete input.config;
  const dhcp=await request();assert.equal(dhcp.status,200);assert.equal((await dhcp.json()).easytier.dhcp,true);assert.equal(starts,1);
});

test('pairing API follows the applied mode and rejects stale settings before rotating', async t => {
  const host=addresses().find(row=>!/easytier|^et_|tun|tap|vpn|wireguard|vmnet/i.test(row.name))?.address;if(!host)return;
  let saved={mode:'existing',host,port:9443,allowSelectedChats:true},rotations=0;
  const runtime={active:{config:{...validateConfig(saved),secretCipher:undefined}},status:()=>({running:true}),stop:async()=>{},pairing:rotate=>{
    if(rotate)rotations++;return{address:`https://${host}:9443`,fingerprint:'a'.repeat(64),code:`test_${rotations}`,expiresAt:'2100-01-01T00:00:00Z'};
  }};
  const store={load:async()=>saved,public:async()=>saved};
  const easytier={status:()=>({owned:false}),stop:async()=>{}};
  const root=await mkdtemp(join(tmpdir(),'codex-lan-pair-'));
  const manager=await createManager({root,assets:decodeURIComponent(assets),port:0,runtime,easytier,store});t.after(()=>manager.close());
  const request=body=>fetch(new URL('/api/pairing',manager.url),{method:'POST',headers:{authorization:'Bearer '+manager.token,'content-type':'application/json'},body:JSON.stringify(body)});
  assert.equal((await request({mode:'bundled',rotate:true})).status,400);assert.equal(rotations,0);
  const response=await request({mode:'existing',rotate:true});assert.equal(response.status,200);
  const info=await response.json();assert.equal(info.networkMode,'lan');assert.equal(info.code,'test_1');assert.equal(info.easytier,undefined);
  saved={...saved,port:9444};assert.equal((await request({mode:'existing',rotate:true})).status,400);assert.equal(rotations,1);
});
test('local admin rejects missing token, hostile origin, rebinding and oversized mutation', async t => {
  const root = await mkdtemp(join(tmpdir(), 'codex-lan-manager-'));
  const runtime = { status: () => ({ running: false }), stop: async () => {} };
  const easytier = { status: () => ({ state: 'stopped' }), stop: async () => {} };
  const manager = await createManager({ root, assets: decodeURIComponent(assets), port: 0, runtime, easytier }); t.after(() => manager.close());
  const origin = new URL(manager.url).origin;
  const auth = { authorization: 'Bearer ' + manager.token };
  assert.equal((await fetch(origin + '/api/status')).status, 401);
  assert.equal((await fetch(origin + '/api/status', { headers: { ...auth, origin: 'https://evil.example' } })).status, 403);
  const rebinding = await new Promise((resolve, reject) => {
    const request = http.get(origin + '/api/status', { headers: { ...auth, host: 'evil.example' } }, response => { response.resume(); resolve(response.statusCode); }); request.on('error', reject);
  });
  assert.equal(rebinding, 403);
  const status = await (await fetch(origin + '/api/status', { headers: auth })).json();
  assert.equal(status.kind, 'codex-lan-manager'); assert.equal(status.config, null);
  assert.equal((await fetch(origin + '/api/config', { method: 'POST', headers: { ...auth, 'content-type': 'application/json' }, body: JSON.stringify({ data: 'x'.repeat(66000) }) })).status, 413);
  assert.equal((await fetch(origin + '/api/anything', { method: 'POST', headers: { ...auth, 'content-type': 'application/json' }, body: '{}' })).status, 404);
  const html = await fetch(origin + '/'); assert.equal(html.status, 200); assert.ok(html.headers.get('content-security-policy').includes("script-src 'self'"));
  assert.ok(!(await html.text()).includes(manager.token));
});
test('paired phones get all chats by default while older explicit lists stay restricted', () => {
  const defaults = { allowSelectedChats: true, threads: [] };
  assert.deepEqual(chatScope({}), defaults);
  assert.deepEqual(chatScope({ threads: [] }), defaults);
  const threads = [{ id: 'desktop-chat', name: 'Fixture' }];
  assert.deepEqual(chatScope({ threads }), { allowSelectedChats: false, threads });
  assert.equal(chatScope({ threads, allowSelectedChats: true }).allowSelectedChats, true);
  for (const bad of [{ allowSelectedChats: false }, { allowSelectedChats: 'false' }, { threads: {} }, { threads: [{}] }]) {
    assert.throws(() => chatScope(bad), /聊天/);
  }
});
test('new LAN profiles persist all chats without requiring IDs', async t => {
  const host = addresses()[0]?.address;
  if (!host) return t.skip('No IPv4 interface');
  const root = await mkdtemp(join(tmpdir(), 'codex-lan-scope-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  const store = new ConfigStore(root);
  await store.save({ mode: 'existing', host, port: 9443 });
  const saved = await store.load();
  assert.equal(saved.allowSelectedChats, true);
  assert.deepEqual(saved.threads, []);
  const threads = [{ id: 'project-chat', name: 'Fixture' }];
  await store.save({ mode: 'existing', host, port: 9443, threads });
  const edited = await store.save({ mode: 'existing', host, port: 9444 });
  assert.equal(edited.allowSelectedChats, false);
  assert.deepEqual(edited.threads, threads);
  const all = await store.save({ mode: 'existing', host, port: 9444, allowSelectedChats: true, threads: [] });
  assert.equal(all.allowSelectedChats, true);
  assert.deepEqual(all.threads, []);
});
test('existing network config never needs EasyTier binaries or credentials and does not persist unknown fields', async () => {
  const host = addresses()[0]?.address; if (!host) return;
  const root = await mkdtemp(join(tmpdir(), 'codex-lan-config-')); const store = new ConfigStore(root);
  await store.save({ mode: 'existing', host, port: 9443, allowSelectedChats: true, arbitrary: 'not-saved', networkSecret: '' });
  const value = await store.load(); assert.equal(value.host, host); assert.equal(value.arbitrary, undefined); assert.equal(value.networkSecret, undefined);
  assert.throws(() => validateConfig({ mode: 'existing', host: '0.0.0.0', port: 9443, allowSelectedChats: true }));
  assert.throws(() => validateConfig({ mode: 'existing', host, port: 9443, allowSelectedChats: false, threads: [] }), /聊天/);
});
test('subnet overlap and bundled port collisions fail before launching an instance', () => {
  assert.throws(() => assertNoSubnetConflict('192.168.250.2/24', [{ name: 'existing-et', cidr: '192.168.250.1/24' }]), /冲突/);
  assert.throws(() => assertNoSubnetConflict('10.2.0.2/16', [{ name: 'existing-et', cidr: '10.2.3.4/24' }]), /冲突/);
  assert.doesNotThrow(() => assertNoSubnetConflict('192.168.101.2/24', [{ name: 'existing-et', cidr: '192.168.250.1/24' }]));
  assert.throws(() => validateConfig({ mode: 'bundled', host: '192.168.101.2', port: 9443, allowSelectedChats: true, easytier: { name: 'test', cidr: '192.168.101.2/24', peers: ['tcp://example.com:11010'], listenPort: 9443, rpcPort: 15899 } }), /重复/);
});
test('owned EasyTier hides secret arguments, discards raw logs, whitelists RPC and only kills its child', async () => {
  const root = await mkdtemp(join(tmpdir(), 'codex-lan-et-')); await writeFile(join(root, 'easytier-core.exe'), 'test'); await writeFile(join(root, 'Packet.dll'), 'test');
  let captured, killed = 0; const child = new EventEmitter(); child.pid = 42; child.kill = () => { killed++; child.emit('exit', 0); };
  const manager = new EasyTierManager(root, { spawnChild: (...args) => { captured = args; return child; }, checkSubnet: () => {}, checkPort: async () => {}, decrypt: async () => 'private-test-secret',
    runCommand: async () => ({ stdout: JSON.stringify({ virtual_ipv4: '192.168.101.2', peer_id: 1, network_secret: 'never-return' }) }) });
  const config = { secretCipher: 'cipher', easytier: { name: 'test', cidr: '192.168.101.2/24', peers: ['tcp://example.com:11010'], listenPort: 11011, rpcPort: 15899, devName: 'codex-lan-et' } };
  await manager.start(config);
  assert.ok(!JSON.stringify(captured[1]).includes('private-test-secret'));
  assert.equal(captured[2].env.ET_NETWORK_SECRET, 'private-test-secret'); assert.equal(captured[2].stdio, 'ignore');
  assert.ok(captured[1].includes('127.0.0.1:15899'));
  assert.deepEqual(await manager.node(), { virtualIpv4: '192.168.101.2', peerId: 1 });
  await assert.rejects(manager.start({ ...config, secretCipher: 'changed' }), /先停止/);
  await manager.stop(); await manager.stop(); assert.equal(killed, 1); assert.equal(manager.status().owned, false);
});
test('Windows DPAPI keeps Unicode secret out of config and public state', { skip: process.platform !== 'win32' }, async () => {
  const secret = '测试密钥-DPAPI-🦊'; const cipher = await dpapi(secret);
  assert.ok(!cipher.includes(secret)); assert.equal(await dpapi(cipher, true), secret);
  const host = addresses()[0].address, root = await mkdtemp(join(tmpdir(), 'codex-lan-secret-')), store = new ConfigStore(root);
  await store.save({ mode: 'bundled', host:'10.90.0.1', port: 9443, allowSelectedChats: true, networkSecret: secret, easytier:{name:'test',cidr:'10.90.0.1/24',peers:['tcp://example.invalid:11010'],listenPort:11011,rpcPort:15899} });
  assert.ok(!(await readFile(store.path, 'utf8')).includes(secret)); assert.equal((await store.public()).secretCipher, undefined); assert.equal((await store.public()).hasSecret, true);
});

test('LAN and external profiles preserve bundled parameters and encrypted secret across saves', async () => {
  const host=addresses()[0]?.address;if(!host)return;
  const root=await mkdtemp(join(tmpdir(),'codex-lan-separated-')),store=new ConfigStore(root);
  const et={name:'saved-network',cidr:'10.90.0.1/24',peers:['tcp://example.invalid:11010'],listenPort:11011,rpcPort:15899,devName:'codex-lan-et'};
  const legacy={mode:'bundled',host:'10.90.0.1',port:9443,allowSelectedChats:true,easytier:et,secretCipher:'opaque-test-cipher',profiles:{existing:{host,port:9445,secretCipher:'must-be-dropped'}}};
  await writeFile(store.path,JSON.stringify(legacy));const before=await readFile(store.path,'utf8');
  const migrated=await store.public();assert.equal(migrated.profiles.bundled.host,'10.90.0.1');assert.equal(migrated.profiles.existing.secretCipher,undefined);assert.equal(await readFile(store.path,'utf8'),before);
  await store.save({mode:'existing',host,port:9446,allowSelectedChats:true,networkSecret:'ignored',clearSecret:true,easytier:{name:'must-not-overwrite'}});
  let value=await store.load();assert.deepEqual(value.easytier,et);assert.equal(value.secretCipher,'opaque-test-cipher');assert.equal(value.profiles.bundled.port,9443);assert.equal(value.profiles.existing.port,9446);
  await store.save({mode:'external',host,port:9447,allowSelectedChats:true});value=await store.load();
  assert.equal(value.profiles.existing.port,9446);assert.equal(value.profiles.external.port,9447);assert.deepEqual(value.easytier,et);assert.equal(value.secretCipher,'opaque-test-cipher');
  await store.save({mode:'bundled',host:'10.90.0.1',port:9448,allowSelectedChats:true,easytier:et,networkSecret:''});value=await store.load();
  assert.equal(value.profiles.existing.port,9446);assert.equal(value.profiles.external.port,9447);assert.equal(value.profiles.bundled.port,9448);assert.equal(value.secretCipher,'opaque-test-cipher');assert.equal((await store.public()).secretCipher,undefined);
});

test('macOS saves the selected desktop binary and rejects unsupported operations before they take effect', async t => {
  const root = await mkdtemp(join(tmpdir(),'codex-lan-darwin-'));
  t.after(() => rm(root,{recursive:true,force:true}));
  const binary = join(root,'ChatGPT.app/Contents/Resources/codex');
  const store = new ConfigStore(root);
  let started = 0;
  const runtime = {
    status: () => ({ running:false }), stop: async () => {},
    start: async config => { started++; runtime.active = {config}; },
    pairing: () => ({address:'https://example.invalid:9443', fingerprint:'a'.repeat(64), code:'fixture'})
  };
  const unexpected = () => assert.fail('no bundled EasyTier or login integration on macOS');
  const manager = await createManager({
    root, platform:'darwin', assets:decodeURIComponent(assets), port:0, runtime, store,
    easytier:{status:unexpected,stop:unexpected,start:unexpected}, syncAutoStart:unexpected,
    detectBinary: async configured => configured || binary
  });
  t.after(() => manager.close());
  const post = (path, body = {}) => fetch(new URL('/api/' + path,manager.url), {
    method:'POST', headers:{authorization:'Bearer '+manager.token,'content-type':'application/json'}, body:JSON.stringify(body)
  });
  const state = await manager.status();
  assert.equal(state.platform,'darwin');
  assert.deepEqual(state.capabilities,{bundledEasyTier:false,elevate:false,autoStart:false});
  assert.equal(state.easytier.owned,false);
  assert.equal(state.detectedCodexBinary,binary);
  for (const route of ['elevate','easytier-stop']) assert.equal((await post(route)).status,400);
  assert.equal((await post('config',{autoStart:true})).status,400);
  assert.equal((await post('config',{mode:'bundled'})).status,400);
  assert.equal((await post('pairing',{mode:'bundled',apply:true,config:{mode:'bundled'}})).status,400);
  assert.equal(await store.load(),null);
  await writeFile(store.path,JSON.stringify({mode:'bundled',autoStart:true}));
  await assert.rejects(manager.start(),/仅支持局域网/);
  await manager.restore();
  assert.equal(started,0);
  const qr = await fetch(new URL('/qrcode.js', manager.url));
  assert.equal(qr.status,200); assert.match(await qr.text(),/qrcode/);
  const host = addresses()[0]?.address;
  if (!host) return;
  const config = {mode:'existing',host,port:9443,allowSelectedChats:true,codexBinary:''};
  assert.equal((await post('config',config)).status,200);
  assert.equal((await store.load()).codexBinary,binary);
  const result = await post('pairing',{mode:'existing',apply:true,config});
  assert.equal(result.status,200);
  assert.equal(started,1); assert.equal(runtime.active.config.codexBinary,binary);
  assert.equal((await result.json()).easytier,undefined);
  assert.equal((await post('stop')).status,200);
});

test('macOS generates a private Node-compatible PKCS#12 identity once', {skip:process.platform!=='darwin'},async t=>{
  const root=await mkdtemp(join(tmpdir(),'codex-lan-mac-cert-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const first=new GatewayRuntime(root);
  await first.prepareIdentity();
  const secrets=join(root,'secrets');
  const files=await readdir(secrets);
  assert.deepEqual(files.sort(),['gateway-identity.local.json','gateway.crt','gateway.p12']);
  assert.equal((await stat(secrets)).mode & 0o777,0o700);
  for (const file of files) assert.equal((await stat(join(secrets,file))).mode & 0o777,0o600);
  assert.doesNotThrow(()=>createSecureContext(first.tls));
  assert.throws(()=>createSecureContext({...first.tls,passphrase:'wrong'}));
  const cert=new X509Certificate(await readFile(join(secrets,'gateway.crt')));
  assert.equal(first.identity.fingerprint,cert.fingerprint256.replaceAll(':','').toLowerCase());
  // The certificate seen by the phone must be the exact one advertised by the QR.
  const listener=createServer(first.tls,socket=>socket.end());
  await new Promise((resolve,reject)=>{
    listener.once('error',reject);
    listener.listen(0,'127.0.0.1',resolve);
  });
  try {
    const remoteFingerprint=await new Promise((resolve,reject)=>{
      const client=connect({host:'127.0.0.1',port:listener.address().port,servername:'codex-lan.local',ca:cert.toString()});
      client.once('error',reject);
      client.once('secureConnect',()=>{
        resolve(client.getPeerCertificate().fingerprint256);
        client.end();
      });
    });
    assert.equal(remoteFingerprint,cert.fingerprint256);
  } finally { await new Promise(resolve=>listener.close(resolve)); }
  const reopened=new GatewayRuntime(root);
  await reopened.prepareIdentity();
  assert.equal(reopened.identity.deviceId,first.identity.deviceId);
  assert.equal(reopened.identity.fingerprint,first.identity.fingerprint);
  assert.ok(reopened.tls.pfx.equals(first.tls.pfx));
});

test('an orphaned certificate is never silently overwritten during identity creation',async t=>{
  const root=await mkdtemp(join(tmpdir(),'codex-lan-incomplete-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const secrets=join(root,'secrets');await mkdir(secrets);
  const crt=join(secrets,'gateway.crt');await writeFile(crt,'previous certificate');
  await assert.rejects(new GatewayRuntime(root).prepareIdentity(),/身份配置缺失/);
  assert.equal(await readFile(crt,'utf8'),'previous certificate');
});

test('gateway status distinguishes cached history from a writable live chat without disclosing message text',()=>{
  const runtime=new GatewayRuntime('unused');
  const chat={id:'fixture',name:'test',ready:false,writable:false,historyReady:true,connectionMode:'offline',connectionNotice:'history only'};
  runtime.active={config:{mode:'existing',host:'192.0.2.1',port:9443},bridge:{snapshot:()=>[{...chat,turns:['private']}]},gateway:{listDevices:()=>[]}};
  assert.deepEqual(runtime.status().chats,[chat]);
});
