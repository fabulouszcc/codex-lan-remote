import test from 'node:test';
import { Readable } from 'node:stream';
import assert from 'node:assert/strict';
import { EventEmitter, once } from 'node:events';
import https from 'node:https';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { mkdtemp, readFile, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { X509Certificate } from 'node:crypto';
import { createGateway } from '../server/gateway.mjs';
import { MobileAttachments } from '../server/mobile-attachments.mjs';
import { DesktopBridge } from '../server/desktop-bridge.mjs';
import { gunzipSync } from 'node:zlib';
import { fileReference } from '../server/chat-files.mjs';



async function loopbackIdentity() {
  const directory = await mkdtemp(join(tmpdir(), 'codex-lan-tls-'));
  const run = promisify(execFile);
  const certPath = join(directory, 'test.crt');
  try {
    // On macOS the system keytool stub needs a separately installed JDK.
    // The desktop runtime already uses the system OpenSSL executable.
    if (process.platform === 'darwin' && !process.env.CODEX_LAN_TEST_KEYTOOL) {
      const keyPath = join(directory, 'test.key');
      await run('/usr/bin/openssl', ['req', '-x509', '-batch', '-newkey', 'rsa:2048', '-nodes', '-days', '2',
        '-subj', '/CN=localhost', '-addext', 'subjectAltName=IP:127.0.0.1', '-keyout', keyPath, '-out', certPath]);
      const cert = await readFile(certPath);
      return { tls: { key: await readFile(keyPath), cert }, certificate: new X509Certificate(cert) };
    }
    const keytool = process.env.CODEX_LAN_TEST_KEYTOOL || (process.platform === 'win32'
      ? 'C:\\Program Files\\Android\\Android Studio\\jbr\\bin\\keytool.exe' : 'keytool');
    const pfxPath = join(directory, 'test.p12');
    await run(keytool, ['-genkeypair', '-alias', 'test', '-keyalg', 'RSA', '-validity', '2', '-dname', 'CN=localhost', '-ext', 'SAN=ip:127.0.0.1', '-storetype', 'PKCS12', '-keystore', pfxPath, '-storepass', 'test-password'], { windowsHide: true });
    await run(keytool, ['-exportcert', '-alias', 'test', '-keystore', pfxPath, '-storepass', 'test-password', '-file', certPath], { windowsHide: true });
    const tls = { pfx: await readFile(pfxPath), passphrase: 'test-password' };
    return { tls, certificate: new X509Certificate(await readFile(certPath)) };
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
}
const { tls, certificate } = await loopbackIdentity();

class FakeBridge extends EventEmitter {
  count = 0;
  snapshot() { return [{ id: 'allowed-chat', ready: true, turns: [] }]; }
  async catalog() { return [{ id: 'allowed-chat', name: 'Test chat' }]; }
  async openThread(id) { if (id !== 'allowed-chat') throw Error('Unknown chat'); }
  async modelOptions(){return {models:[{model:'available',efforts:['high']}],current:{model:'available',effort:'high'}};}
  async command(id, command) { this.count++; await new Promise(resolve => setTimeout(resolve, 20)); return { accepted: true, text: command.text }; }
}

test('missing chat selection is distinct from a transport or permission failure',async t=>{
  const f=await fixture(t),token=await f.pair(),headers={authorization:'Bearer '+token};
  f.bridge.openThread=async()=>{const error=Error('Missing chat');error.code='THREAD_NOT_FOUND';throw error;};
  assert.equal((await f.request('POST','/v1/select',{threadId:'gone'},headers)).status,404);
  assert.equal((await f.request('GET','/v1/threads',undefined,headers)).status,200);
  assert.equal((await f.request('GET','/v1/state',undefined,headers)).status,200);
  f.bridge.openThread=async()=>{throw Error('Permission denied');};assert.equal((await f.request('POST','/v1/select',{threadId:'private'},headers)).status,403);
});

test('an initial catalog failure returns 503 until the desktop can confirm the list', async t => {
  const historyReader={async list(){throw Error('unavailable');}, close(){}};
  const bridge=new DesktopBridge([{id:'configured',name:'Configured chat'}],{allowSelectedChats:true,historyReader});
  t.after(()=>bridge.close());
  const f=await fixture(t,{bridge}), token=await f.pair(), headers={authorization:'Bearer '+token};
  const list=()=>f.request('GET','/v1/threads',undefined,headers);
  const select=()=>f.request('POST','/v1/select',{threadId:'unknown'},headers);
  assert.equal((await list()).status,503);
  assert.equal((await select()).status,503);
  historyReader.list=async()=>[];
  // In all-chats mode an old startup selection cannot override a confirmed empty catalog.
  assert.deepEqual((await list()).data.threads,[]);
  assert.equal((await f.request('POST','/v1/select',{threadId:'configured'},headers)).status,404);
  assert.equal((await select()).status,404);
});

test('chat creation retries share one operation and require pairing',async t=>{
  const f=await fixture(t);let calls=0;f.bridge.createThread=async()=>{calls++;await new Promise(resolve=>setTimeout(resolve,15));return{id:'created',name:'new'};};
  const body={baseThreadId:'allowed-chat',name:'new'},key='new-chat-request-001';assert.equal((await f.request('POST','/v1/threads/new',body,{'idempotency-key':key})).status,401);
  const token=await f.pair(),headers={authorization:'Bearer '+token,'idempotency-key':key};const responses=await Promise.all([f.request('POST','/v1/threads/new',body,headers),f.request('POST','/v1/threads/new',body,headers)]);
  assert.deepEqual(responses.map(row=>row.status),[200,200]);assert.equal(calls,1);assert.equal((await f.request('POST','/v1/threads/new',{...body,name:'other'},headers)).status,409);assert.equal(calls,1);
});

test('desktop style new chat does not require a title',async t=>{
  const f=await fixture(t);let received;f.bridge.createThread=async input=>{received=input;return{id:'new',name:'新聊天'};};
  const token=await f.pair();const response=await f.request('POST','/v1/threads/new',{baseThreadId:'allowed-chat'},{authorization:'Bearer '+token,'idempotency-key':'untitled-chat-request-001'});
  assert.equal(response.status,200);assert.equal(received.name,undefined);assert.equal(response.data.name,'新聊天');
});
test('installed desktop version is advertised separately from sync revision',async t=>{
  const f=await fixture(t,{desktopVersion:'0.5.0'});const info=await f.request('GET','/v1/info');assert.equal(info.data.desktopVersion,'0.5.0');const token=await f.pair();const state=await f.request('GET','/v1/state',undefined,{authorization:'Bearer '+token});assert.equal(state.data.desktopVersion,'0.5.0');assert.equal(typeof state.data.version,'number');
});
test('model discovery requires pairing and a known chat',async t=>{
  const {request,pair}=await fixture(t);assert.equal((await request('GET','/v1/models?threadId=allowed-chat')).status,401);
  const token=await pair(),headers={authorization:`Bearer ${token}`};
  assert.equal((await request('GET','/v1/models?threadId=unknown',undefined,headers)).status,403);
  const response=await request('GET','/v1/models?threadId=allowed-chat',undefined,headers);assert.equal(response.status,200);assert.equal(response.data.models[0].model,'available');
});

test('gateway forwards a complete next-turn model selection once, rejecting unrelated operations',async t=>{
  const f=await fixture(t),token=await f.pair();
  const headers={authorization:'Bearer '+token,'idempotency-key':'selected-next-turn-once'};
  const body={op:'start',threadId:'allowed-chat',text:'test',model:'one',effort:'high'};
  const received=[];
  f.bridge.command=async(id,command)=>{received.push({id,command});return {accepted:true};};
  for (const invalid of [{model:[]},{effort:null},{effort:undefined},{op:'steer'},{op:'queue'},
    {op:'interrupt'},{thinking:'high'},{serviceTier:'priority'}]){
    assert.equal((await f.request('POST','/v1/command',{...body,...invalid},headers)).status,400);
  }
  assert.equal((await f.request('POST','/v1/command',body,headers)).status,200);
  assert.equal((await f.request('POST','/v1/command',body,headers)).status,200);
  assert.equal((await f.request('POST','/v1/command',{...body,effort:'low'},headers)).status,409);
  assert.deepEqual(received,[{id:'allowed-chat',command:body}]);
});

test('account quota is available only to paired clients',async t=>{
  const f=await fixture(t);f.bridge.usage=async()=>({available:true,primary:{remainingPercent:60,windowDurationMins:300,resetsAt:12345},secondary:null,updatedAt:1,stale:false});
  assert.equal((await f.request('GET','/v1/usage')).status,401);
  const token=await f.pair();const response=await f.request('GET','/v1/usage',undefined,{authorization:'Bearer '+token});
  assert.equal(response.status,200);assert.equal(response.data.primary.remainingPercent,60);
});
async function fixture(t, options = {}) {
  const bridge = new FakeBridge(); const saved = [];
  const gateway = createGateway({ tls, bridge, deviceId: 'test-device', pairingCode: 'test-pairing-code', saveDevices: async value => saved.push(structuredClone(value)), ...options });
  gateway.server.listen(0, '127.0.0.1'); await once(gateway.server, 'listening');
  t.after(async () => { gateway.server.closeAllConnections(); await new Promise(resolve => gateway.server.close(resolve)); });
  const request = (method, path, value, headers = {}, trust = true) => new Promise((resolve, reject) => {
    const payload = value === undefined ? null : Buffer.isBuffer(value) ? value : Buffer.from(JSON.stringify(value));
    const req = https.request({ hostname: '127.0.0.1', port: gateway.server.address().port, path, method,
      ca: trust ? certificate.toString() : undefined,
      headers: { ...(payload ? { 'content-type': 'application/json', 'content-length': payload.length } : {}), ...headers } }, response => {
      const chunks = []; response.on('data', chunk => chunks.push(chunk)); response.on('end', () => {
        try { const raw=Buffer.concat(chunks);resolve({ status: response.statusCode, data: response.headers['content-type']==='application/octet-stream'?raw:JSON.parse(response.headers['content-encoding']==='gzip'?gunzipSync(raw):raw), encoding:response.headers['content-encoding'],wireBytes:raw.length }); } catch (error) { reject(error); }
      });
    }); req.on('error', reject); req.end(payload);
  });
  const pair = async () => {
    const response = await request('POST', '/v1/pair', { code: 'test-pairing-code', name: '小米测试' });
    assert.equal(response.status, 200); return response.data.token;
  };
  return { bridge, saved, gateway, request, pair };
}

test('negotiated compression and sparse snapshots retain order, repairs and session authorization',async t=>{
  const f=await fixture(t),token=await f.pair(),headers={authorization:`Bearer ${token}`,'accept-encoding':'gzip'};
  let rows=[{id:'one',input:'a'.repeat(10000)},{id:'two',input:'b'.repeat(10000)}];
  f.bridge.snapshot=()=>[{id:'allowed-chat',ready:true,turns:rows}];
  const full=await f.request('GET','/v1/state?delta=1',undefined,headers);assert.equal(full.encoding,'gzip');assert.equal(full.data.sync,'full');assert.equal(full.data.threads[0].turns.length,2);assert.ok(full.wireBytes<1000);
  rows=[rows[1],{id:'three',input:'new'}];f.bridge.emit('changed');
  const delta=await f.request('GET','/v1/state?delta=1&after='+full.data.version,undefined,headers);
  assert.equal(delta.data.sync,'delta');assert.equal(delta.data.baseVersion,full.data.version);assert.deepEqual(delta.data.threads[0].turnOrder,['two','three']);assert.deepEqual(delta.data.threads[0].turns,[rows[1]]);
  const repair=await f.request('GET','/v1/state?delta=1&after=-1',undefined,headers);assert.equal(repair.data.sync,'full');assert.equal(repair.data.threads[0].turns.length,2);
  const plain=await f.request('GET','/v1/state',undefined,{...headers,'accept-encoding':'gzip;q=0'});assert.equal(plain.encoding,undefined);assert.equal(plain.data.threads[0].turns.length,2);
  await f.gateway.revokeDevice(f.gateway.listDevices()[0].id);assert.equal((await f.request('GET','/v1/state?delta=1&after=-1',undefined,headers)).status,401);
});

test('TLS and pairing protect private chat state; persisted credentials contain hashes only', async t => {
  const f = await fixture(t);
  await assert.rejects(f.request('GET', '/v1/info', undefined, {}, false));
  const info = await f.request('GET', '/v1/info');
  assert.equal(info.data.protocol, 1); assert.equal(info.data.threads, undefined);
  assert.equal((await f.request('GET', '/v1/state')).status, 401);
  assert.equal((await f.request('POST', '/v1/pair', { code: 'wrong' })).status, 403);
  const token = await f.pair();
  assert.equal(token.length, 64); assert.equal(JSON.stringify(f.saved).includes(token), false);
  const state = await f.request('GET', '/v1/state', undefined, { authorization: `Bearer ${token}` });
  assert.equal(state.status, 200); assert.equal(state.data.threads[0].id, 'allowed-chat');
});

test('LAN listener shares pairing, session revocation and authorization with overlay listener', async t => {
  const f=await fixture(t);const token=await f.pair();const lan=f.gateway.createListener();lan.listen(0,'127.0.0.1');await once(lan,'listening');
  t.after(async()=>{lan.closeAllConnections();await new Promise(resolve=>lan.close(resolve));});
  const get=authorization=>new Promise((resolve,reject)=>{const req=https.get({hostname:'127.0.0.1',port:lan.address().port,path:'/v1/state',ca:certificate.toString(),headers:authorization?{authorization:`Bearer ${authorization}`}:{ }},res=>{res.resume();res.on('end',()=>resolve(res.statusCode));});req.on('error',reject);});
  assert.equal(await get(),401);assert.equal(await get(token),200);
  await f.gateway.revokeDevice(f.gateway.listDevices()[0].id);
  assert.equal(await get(token),401);
});
test('local management rotates pairing without dropping existing devices and revokes a selected device', async t => {
  const f = await fixture(t); const token = await f.pair();
  const before = f.gateway.listDevices(); assert.equal(before.length, 1);
  assert.ok(!JSON.stringify(before).includes('tokenHash')); assert.ok(!JSON.stringify(before).includes(token));
  const rotated = f.gateway.rotatePairing(); assert.notEqual(rotated.code, 'test-pairing-code');
  assert.equal((await f.request('POST', '/v1/pair', { code: 'test-pairing-code' })).status, 403);
  const auth = { authorization: 'Bearer ' + token };
  assert.equal((await f.request('GET', '/v1/state', undefined, auth)).status, 200);
  assert.equal((await f.request('POST', '/v1/pair', { code: rotated.code })).status, 200);
  await f.gateway.revokeDevice(before[0].id);
  assert.equal((await f.request('GET', '/v1/state', undefined, auth)).status, 401);
  assert.equal(f.gateway.listDevices().length, 1);
});

test('browser-origin pairing is rejected and pairing expires/rate-limits', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('POST', '/v1/pair', { code: 'test-pairing-code' }, { origin: 'https://example.com' })).status, 403);
  for (let i = 0; i < 5; i++) assert.equal((await f.request('POST', '/v1/pair', { code: 'wrong' })).status, 403);
  assert.equal((await f.request('POST', '/v1/pair', { code: 'test-pairing-code' })).status, 429);
  const expired = await fixture(t, { pairingTtlMs: 0 });
  assert.equal((await expired.request('POST', '/v1/pair', { code: 'test-pairing-code' })).status, 403);
});

test('duplicate and concurrent command retries execute once; changed payload cannot reuse an ID', async t => {
  const f = await fixture(t); const token = await f.pair();
  const headers = { authorization: `Bearer ${token}`, 'idempotency-key': 'test-operation-00001' };
  const command = { threadId: 'allowed-chat', op: 'start', text: 'hello' };
  const [a, b] = await Promise.all([f.request('POST', '/v1/command', command, headers), f.request('POST', '/v1/command', command, headers)]);
  assert.equal(a.status, 200); assert.deepEqual(a, b); assert.equal(f.bridge.count, 1);
  assert.equal((await f.request('POST', '/v1/command', { ...command, text: 'changed' }, headers)).status, 409);
  assert.equal((await f.request('POST', '/v1/command', { ...command, threadId: 'private-chat' }, headers)).status, 403);
  assert.equal((await f.request('POST', '/v1/command', { ...command, op: 'shell' }, headers)).status, 400);
  assert.equal(f.bridge.count, 1);
});

test('uncertain failures are cached and never replayed automatically', async t => {
  const f = await fixture(t); const token = await f.pair();
  f.bridge.command = async () => { f.bridge.count++; throw new Error('uncertain transport timeout'); };
  const headers = { authorization: `Bearer ${token}`, 'idempotency-key': 'test-operation-00002' };
  const command = { threadId: 'allowed-chat', op: 'start', text: 'hello' };
  assert.equal((await f.request('POST', '/v1/command', command, headers)).status, 409);
  assert.equal((await f.request('POST', '/v1/command', command, headers)).status, 409);
  assert.equal(f.bridge.count, 1);
});

test('only paired foreground waiters accelerate the selected chat, including cancellation', {timeout:6000}, async t => {
  const f=await fixture(t),token=await f.pair(),headers={authorization:'Bearer '+token};
  const watches=[], starts=new EventEmitter();
  f.bridge.watchThread=id=>{
    const watch={id,released:0};
    watches.push(watch);
    starts.emit('watch');
    return ()=>{watch.released++; starts.emit('released');};
  };
  assert.equal((await f.request('GET','/v1/state?live=1&after=0')).status,401);
  await f.request('POST','/v1/select',{threadId:'allowed-chat'},headers);
  const first=await f.request('GET','/v1/state?delta=1&live=1',undefined,headers);
  assert.equal(watches.length,0);
  const path='/v1/state?delta=1&live=1&threadId=other&after=';
  const started=once(starts,'watch');
  const waiting=f.request('GET',path+first.data.version,undefined,headers);
  await started;
  assert.deepEqual(watches,[{id:'allowed-chat',released:0}]);
  f.bridge.emit('changed');
  const second=await waiting;
  assert.equal(second.data.sync,'delta');
  assert.equal(watches[0].released,1);

  const watching=once(starts,'watch'),released=once(starts,'released');
  const aborted=https.get({hostname:'127.0.0.1',port:f.gateway.server.address().port,
    path:path+second.data.version,ca:certificate.toString(),headers});
  aborted.on('error',()=>{});
  await watching;
  aborted.destroy();
  await released;
  assert.equal(watches[1].released,1);
  const background=f.request('GET','/v1/state?delta=1&after='+second.data.version,undefined,headers);
  setTimeout(()=>f.bridge.emit('changed'),30);
  await background;
  assert.equal(watches.length,2);
});

test('long poll wakes on state changes; revoked sessions lose access', async t => {
  const f = await fixture(t); const token = await f.pair(); const headers = { authorization: `Bearer ${token}` };
  const state = await f.request('GET', '/v1/state', undefined, headers);
  const waiting = f.request('GET', `/v1/state?after=${state.data.version}`, undefined, headers);
  await new Promise(resolve => setTimeout(resolve, 50)); f.bridge.emit('changed');
  const next = await waiting; assert.equal(next.data.version, state.data.version + 1);
  assert.equal((await f.request('DELETE', '/v1/session', undefined, headers)).status, 200);
  assert.equal((await f.request('GET', '/v1/state', undefined, headers)).status, 401);
});

test('bridge enforces live approval identity, offered choices, and single submission', async () => {
  const bridge = new DesktopBridge([{ id: 'allowed-chat' }]);
  let count = 0;
  bridge.client = { initialized: true, replyCommandApproval: async () => { count++; } };
  const entry = bridge.entries.get('allowed-chat'); entry.ready = true; entry.owner = 'owner';
  entry.store.apply({ type: 'snapshot', revision: 1, conversationState: { turns: [{ turnId: 'turn-1', status: 'inProgress', items: [] }],
    requests: [{ id: 15, type: 'commandExecutionApproval', params: { availableDecisions: ['accept', 'cancel'], command: 'echo hello' } }] } });
  await assert.rejects(bridge.command('private-chat', { op: 'approve', requestId: 15, decision: 'accept' }), /未就绪/);
  await assert.rejects(bridge.command('allowed-chat', { op: 'approve', requestId: 14, decision: 'accept' }), /失效/);
  await assert.rejects(bridge.command('allowed-chat', { op: 'approve', requestId: 15, decision: 'decline' }), /选项/);
  await assert.rejects(bridge.command('allowed-chat', { op: 'approve', turnId: 'previous-turn', requestId: 15, decision: 'accept' }), /轮次/);
  await bridge.command('allowed-chat', { op: 'approve', requestId: 15, decision: 'accept' });
  await assert.rejects(bridge.command('allowed-chat', { op: 'approve', requestId: 15, decision: 'cancel' }), /已提交/);
  assert.equal(count, 1);
  await assert.rejects(bridge.command('allowed-chat', { op: 'interrupt', turnId: 'old-turn' }), /变化/);
});

test('catalog and selection require pairing and never accept an arbitrary thread ID', async t => {
  const f = await fixture(t);
  assert.equal((await f.request('GET', '/v1/threads')).status, 401);
  assert.equal((await f.request('POST', '/v1/select', { threadId: 'allowed-chat' })).status, 401);
  const token = await f.pair(), headers = { authorization: `Bearer ${token}` };
  assert.equal((await f.request('GET', '/v1/threads', undefined, headers)).data.threads[0].id, 'allowed-chat');
  assert.equal((await f.request('POST', '/v1/select', { threadId: 'arbitrary-private-id' }, headers)).status, 403);
  assert.equal((await f.request('POST', '/v1/select', { threadId: 'allowed-chat' }, headers)).status, 200);
  assert.equal(f.bridge.count, 0);
});

test('background chat history requires pairing and validates catalog membership',async t=>{
  const f=await fixture(t);f.bridge.history=async id=>{if(id!=='allowed-chat')throw Error('聊天不在可同步列表中');return {id,ready:false,historyReady:true,turns:[]};};
  assert.equal((await f.request('GET','/v1/history?threadId=allowed-chat')).status,401);
  const token=await f.pair(),headers={authorization:'Bearer '+token};
  assert.equal((await f.request('GET','/v1/history?threadId=allowed-chat',undefined,headers)).data.thread.historyReady,true);
  assert.equal((await f.request('GET','/v1/history?threadId=unknown',undefined,headers)).status,403);
});

test('file bytes require pairing and an exact file reference in the authorized chat',async t=>{
  const root=await mkdtemp(join(tmpdir(),'gateway-file-'));t.after(()=>rm(root,{recursive:true,force:true}));await writeFile(join(root,'result.txt'),'preview');
  const f=await fixture(t),ref=fileReference(join(root,'result.txt'));
  f.bridge.snapshot=()=>[{id:'allowed-chat',turns:[{timeline:[{files:[ref]}]}]}];
  const route='/v1/file?threadId=allowed-chat&id='+ref.id;
  assert.equal((await f.request('GET',route)).status,401);
  const token=await f.pair(),headers={authorization:'Bearer '+token};
  assert.equal((await f.request('GET',route,undefined,headers)).data.toString(),'preview');
  assert.equal((await f.request('GET','/v1/file?threadId=other&id='+ref.id,undefined,headers)).status,403);
  assert.equal((await f.request('GET','/v1/file?threadId=allowed-chat&id=unknown&path='+encodeURIComponent(join(root,'result.txt')),undefined,headers)).status,403);
  await f.gateway.revokeDevice(f.gateway.listDevices()[0].id);assert.equal((await f.request('GET',route,undefined,headers)).status,401);
});

test('uploads are authenticated, file handles never cross devices or chats and retries send only once',async t=>{
  const root = await mkdtemp(join(tmpdir(),'codex-mobile-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const f = await fixture(t,{uploads:new MobileAttachments(root)});
  const auth = {authorization:'Bearer '+await f.pair()}, other = {authorization:'Bearer '+await f.pair()};
  const url = '/v1/attachments?threadId=allowed-chat&name='+encodeURIComponent('测试 1.pdf');
  const bytes = Buffer.from('sample'), headers = {...auth,'content-type':'application/octet-stream'};
  const commands = '/v1/commands?threadId=allowed-chat';
  assert.equal((await f.request('GET',commands)).status,401);
  assert.equal((await f.request('POST',url,bytes)).status,401);
  assert.equal((await f.request('POST',url,bytes,headers)).status,403);
  f.bridge.snapshot=()=>['allowed-chat','other-chat'].map(id=>({id,ready:true,writable:true}));
  f.bridge.commands=async()=>({commands:[{name:'status'}],skills:[]});
  assert.deepEqual((await f.request('GET',commands,undefined,auth)).data,await f.bridge.commands());
  assert.equal((await f.request('POST',url,bytes,auth)).status,415);
  const file=await f.request('POST',url,bytes,headers);
  assert.equal(file.status,200);
  const {id}=file.data;
  assert.deepEqual(file.data,{id,name:'测试 1.pdf',kind:'file',size:bytes.length});
  const base = {threadId:'allowed-chat',op:'start',text:'',attachmentIds:[id]};
  const send = (value,key,session=auth)=>f.request('POST','/v1/command',value,{...session,'idempotency-key':'attachment-request-'+key});
  assert.equal((await send({...base,attachments:[{path:'/private'}]},'path')).status,400);
  assert.equal((await send({...base,skill:{path:'/private'}},'skill')).status,400);
  assert.equal((await send({...base,localImage:'/private'},'unknown')).status,400);
  assert.equal((await send({...base,skillId:'../x'},'invalid')).status,400);
  assert.equal((await send({...base,attachmentIds:[id,id]},'dup')).status,400);
  assert.equal((await send(base,'device',other)).status,403);
  assert.equal((await send({...base,threadId:'other-chat'},'thread')).status,403);
  const delivered=[];
  f.bridge.command=async(threadId,command)=>{delivered.push(command);return {accepted:true};};
  const results = await Promise.all([send(base,'same'),send(base,'same')]);
  assert.deepEqual(results.map(row=>row.status),[200,200]);
  assert.equal(delivered.length,1);
  assert.deepEqual(await readFile(delivered[0].attachments[0].path),bytes);
  assert.equal((await send(base,'again')).status,403);
  const second = (await f.request('POST',url,bytes,headers)).data;
  const remove = session=>f.request('DELETE',url+'&id='+second.id,undefined,session);
  assert.equal((await remove(other)).status,403);
  assert.equal((await remove(auth)).status,200);
  assert.equal((await remove(auth)).status,403);
});

test('paired devices can verify delivery without exposing prompts or another phone’s operations', async t => {
  const f = await fixture(t), token = await f.pair(), other = await f.pair();
  const id='phone-receipt-test-0001', path='/v1/receipt?id='+id;
  const headers={authorization:'Bearer '+token,'idempotency-key':id};
  const command={op:'start',text:'must not appear in receipt',threadId:'allowed-chat'};
  let finish,entered;
  const started=new Promise(resolve=>{entered=resolve;});
  f.bridge.command=async()=>{entered();return new Promise(resolve=>{finish=resolve;});};
  const post=f.request('POST','/v1/command',command,headers);
  await started;
  const get=async (hdr=headers)=> (await f.request('GET',path,undefined,hdr)).data;
  assert.equal((await f.request('GET',path)).status,401);
  assert.deepEqual(await get({authorization:'Bearer '+other}),{status:'unknown'});
  assert.deepEqual(await get(),{status:'pending',op:'start',threadId:'allowed-chat'});
  finish({accepted:true,text:command.text});assert.equal((await post).status,200);
  assert.deepEqual(await get(),{status:'accepted',op:'start',threadId:'allowed-chat'});
  await f.gateway.revokeDevice(f.gateway.listDevices()[0].id);
  assert.equal((await f.request('GET',path,undefined,headers)).status,401);
});

test('gateway keeps explicit refusals distinct from lost acknowledgements and validation errors', async t => {
  const f=await fixture(t),token=await f.pair();
  const command={threadId:'allowed-chat',op:'steer',text:'demo',turnId:'old'};
  const headers={authorization:'Bearer '+token};
  for (const [id,reason,expected] of [['mock-operation-refusal',true,'failed'],['mock-operation-timeout',false,'unknown']]) {
    f.bridge.command=async()=>{throw Object.assign(Error('test-only'),{notDelivered:reason});};
    const result=await f.request('POST','/v1/command',command,{...headers,'idempotency-key':id});
    assert.equal(result.data.notDelivered===true,reason);
    const receipt=await f.request('GET','/v1/receipt?id='+id,undefined,headers);
    assert.equal(receipt.data.status,expected);
  }
  const invalid=await f.request('POST','/v1/command',{...command,text:''},{...headers,'idempotency-key':'mock-operation-validate'});
  assert.equal(invalid.data.notDelivered,true);
});

test('long-lived gateway continues after 2000 operations, with per-device deduplication and protected uncertain receipts', async t => {
  let now=1000;
  const f=await fixture(t,{now:()=>now}),a=await f.pair(),b=await f.pair();
  f.bridge.command=async(_id,cmd)=>{f.bridge.count++;if(cmd.text==='timeout')throw Error('unknown');return {accepted:true};};
  const handle=f.gateway.server.listeners('request')[0];
  const post=async (token,key,text='demo')=>{
    const req=Readable.from([Buffer.from(JSON.stringify({op:'start',threadId:'allowed-chat',text}))]);
    Object.assign(req,{method:'POST',url:'/v1/command',headers:{authorization:'Bearer '+token,
      'idempotency-key':'test-operation-'+key,'content-type':'application/json'}});
    let status;await handle(req,{writeHead(code){status=code;},end(){}});return status;
  };
  assert.equal(await post(a,'uncertain','timeout'),409);
  assert.equal(await post(b,'device2'),200);
  for(let index=0;index<2100;index++) assert.equal(await post(a,index),200);
  assert.equal(await post(a,2099),200);
  assert.equal(await post(a,'uncertain','timeout'),409);
  assert.equal(await post(b,'device2'),200);
  assert.equal(f.bridge.count,2102);
  now+=25*60*60*1000;
  const receipt=await f.request('GET','/v1/receipt?id=test-operation-2099',undefined,{authorization:'Bearer '+a});
  assert.equal(receipt.data.status,'unknown');
  assert.equal(await post(a,'uncertain','timeout'),409);
  assert.equal(f.bridge.count,2102);
});

test('verified re-pair keeps the device slot and never merges two phones by name, even at capacity', async t => {
  const f=await fixture(t),first=await f.pair(),other=await f.pair();
  const again=async (replaceToken)=>{
    const {code}=f.gateway.rotatePairing();
    return f.request('POST','/v1/pair',{code,name:'小米测试',replaceToken});
  };
  assert.equal((await again(first)).data.token,first);
  assert.equal(f.gateway.listDevices().length,2);
  assert.ok(f.gateway.listDevices()[0].pairedAt);
  assert.equal((await f.request('GET','/v1/state',undefined,{authorization:'Bearer '+other})).status,200);
  for(let n=2;n<16;n++)assert.equal((await again()).status,200);
  assert.equal((await again()).status,409);
  assert.equal((await again(first)).status,200);
  assert.equal(f.gateway.listDevices().length,16);
  assert.equal(JSON.stringify(f.saved).includes(first),false);
});
