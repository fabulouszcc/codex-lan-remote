import test from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { chmod, mkdir, mkdtemp, rm, symlink, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { DesktopNativeClient, macDesktopSockets, windowsDesktopPipes } from '../server/desktop-native.mjs';
import { DesktopClient } from '../server/desktop-client.mjs';
import { FrameDecoder, encodeFrame } from '../server/desktop-ipc.mjs';
import { DesktopBridge } from '../server/desktop-bridge.mjs';

async function pollingFixture(t, {active = false} = {}) {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'] });
  const client = new DesktopNativeClient({controlThreadIds: ['chat']});
  t.after(() => client.close());
  client.initialized = client.capabilities.start = true;
  const view = {
    thread: { id:'chat', kind:'codex', hostId:'local', updatedAt:1, status:{type:active ? 'active' : 'idle'} },
    turns: [{id:'turn', status:active ? 'inProgress' : 'completed', items:[]}]
  };
  const reads = [], states = [], sends = [];
  client.call = async (method, args) => {
    if (method === 'send_message_to_thread') {
      sends.push(args.prompt);
      return {threadId:'chat'};
    }
    assert.equal(method, 'read_thread');
    reads.push(args.includeTurns);
    return structuredClone(args.includeTurns ? view : {thread:view.thread});
  };
  client.on('threadState', e => states.push(e.change.conversationState));
  await client.followThread('chat');
  const advance = async ms => {
    t.mock.timers.tick(ms);
    await new Promise(resolve => setImmediate(resolve));
  };
  return {client, view, reads, states, sends, advance};
}

test('foreground idle checks only metadata until activity or a full read is due', async t => {
  const {client, reads, view, states, advance} = await pollingFixture(t);
  const stop = client.watchThread('chat');
  await advance(900);
  assert.deepEqual(reads, [true,false]);
  assert.equal(states.length, 1);
  view.thread.status.type = 'active';
  view.turns[0].status = 'inProgress';
  await advance(900);
  assert.deepEqual(reads, [true,false,false,true]);
  assert.equal(states.at(-1).turns[0].status, 'inProgress');
  await advance(300);
  assert.equal(reads.length, 5);
  stop();
  await advance(1499);
  assert.equal(reads.length, 5);
  await advance(1);
  assert.equal(reads.length, 6);
});

test('an unchanged idle timestamp cannot hide updates past the normal full-read interval', async t => {
  const {client, reads, view, states, advance} = await pollingFixture(t);
  client.watchThread('chat');
  view.turns[0].items.push({id:'a',type:'agentMessage',text:'late completion'});
  for (let i=0; i<5; i++) await advance(900);
  assert.equal(states.length, 1);
  await advance(500);
  assert.deepEqual(reads, [true,false,false,false,false,false,true]);
  assert.equal(states.at(-1).turns[0].items[0].text, 'late completion');
});

test('backgrounding after a metadata probe preserves the original full refresh deadline', async t => {
  const {client, reads, advance} = await pollingFixture(t);
  const stop = client.watchThread('chat');
  await advance(900);
  stop();
  await advance(4099);
  assert.deepEqual(reads, [true,false]);
  await advance(1);
  assert.deepEqual(reads, [true,false,true]);
});

test('a manual refresh during an idle metadata probe waits for actual chat content', async t => {
  const {client, view, reads, states, advance} = await pollingFixture(t);
  const call = client.call.bind(client), gate = Promise.withResolvers();
  client.call = async (method, args) => {
    const result = await call(method, args);
    if (!args.includeTurns) await gate.promise;
    return result;
  };
  client.watchThread('chat');
  await advance(900);
  const refresh = client.refresh('chat');
  view.turns[0].id = 'changed';
  gate.resolve();
  await refresh;
  assert.deepEqual(reads, [true,false,true]);
  assert.equal(states.at(-1).turns[0].turnId, 'changed');
});

test('foreground watchers share reads and a reconnect does not postpone the next one', async t => {
  const {client, reads, advance} = await pollingFixture(t,{active:true});
  const first = client.watchThread('chat'), second = client.watchThread('chat');
  await advance(200);
  first(); first();
  await advance(100);
  assert.equal(reads.length, 2);
  second();
  await advance(250);
  const last = client.watchThread('chat');
  await advance(50);
  assert.equal(reads.length, 3);
  client.unfollowThread('chat');
  last();
  await advance(10000);
  assert.equal(reads.length, 3);
});

test('a send racing a slow pre-write read triggers only serial reads, never a second write', async t => {
  const {client, reads, view, states, sends, advance} = await pollingFixture(t);
  const call = client.call.bind(client);
  const gate = Promise.withResolvers();
  client.call = async (method, args) => {
    const result = await call(method, args);
    if (method === 'read_thread') await gate.promise;
    return result;
  };
  const stale = client.refresh('chat');
  await client.startTurn('chat', 'once');
  await advance(200);
  assert.deepEqual(reads, [true,true]);
  gate.resolve();
  await stale;
  await advance(1);
  assert.equal(reads.length, 3);
  view.turns[0].id = 'delayed';
  await advance(220);
  assert.equal(states.at(-1).turns[0].turnId, 'delayed');
  await advance(1000);
  assert.equal(reads.length, 4, 'new turn ends the temporary post-send boost');
  assert.deepEqual(sends, ['once']);
});

async function fixture(t, Client = DesktopNativeClient, { discover = false, writable = true, root, name = 'mock', sendFields } = {}) {
  let pipePath = '\\\\.\\pipe\\codex-lan-test-' + randomUUID();
  const ownRoot = !root && process.platform !== 'win32';
  if (process.platform !== 'win32') {
    // macOS has a 104-byte sun_path limit. Use a short private test root.
    if (!root) root = await mkdtemp('/tmp/lan-');
    const directory = join(root, 'codex-app-tools-' + name);
    await mkdir(directory, { mode: 0o700 });
    pipePath = join(directory, 'bridge.sock');
  }
  const requests = [], sockets = new Set();
  const view = { thread: { id: 'allowed', kind: 'codex', hostId: 'local', cwd: 'C:/project', status: { type: 'active' } },
    turns: [{ id: 'turn', status: 'inProgress', startedAt: 12, items: [{ id: 'u', type: 'userMessage', content: [{ type: 'text', text: 'hello' }] }, { id: 'a', type: 'agentMessage', text: 'working' }] }] };
  const server = net.createServer(socket => {
    sockets.add(socket); socket.on('close', () => sockets.delete(socket));
    const decoder = new FrameDecoder(message => {
      requests.push(message);
      let result;
      if (message.method === 'tools/list') result = { tools: (writable ? ['read_thread', 'send_message_to_thread'] : ['read_thread']).map(name => ({
        namespace: 'codex_app', name, ...(name === 'send_message_to_thread' && sendFields ? {inputSchema:{properties:sendFields}} : {})
      })) };
      else {
        const { tool, arguments: args } = message.params;
        assert.equal(message.params.callerSource, 'codex');
        assert.equal(message.params.threadId, 'allowed');
        const value = tool === 'read_thread' ? structuredClone(view) : { threadId: args.threadId };
        result = { success: true, contentItems: [{ type: 'inputText', text: JSON.stringify(value) }] };
      }
      socket.write(encodeFrame({ jsonrpc: '2.0', id: message.id, result }));
    });
    socket.on('data', chunk => decoder.push(chunk));
  });
  const paths = discover
    ? { platform: 'darwin', macSocketRoot: root }
    : { pipePath: Client === DesktopClient ? pipePath + '-missing' : pipePath, nativePipePath: pipePath };
  const client = new Client({ ...paths, controlThreadIds: ['allowed'], pollMs: 25, timeoutMs: 1000 });
  const shutdown = async () => {
    for (const socket of sockets) socket.destroy();
    if (server.listening) await new Promise(resolve => server.close(resolve));
  };
  t.after(async () => {
    client.close();
    await shutdown();
    if (ownRoot) await rm(root, { recursive: true, force: true });
  });
  server.listen(pipePath);
  await once(server, 'listening');
  if (process.platform !== 'win32') await chmod(pipePath, 0o600);
  return { client, requests, view, root, pipePath, shutdown };
}

test('new desktop snapshots come from the existing desktop bridge and update active status', async t => {
  const { client, view, requests } = await fixture(t);
  await client.connect();
  const states = [];
  client.on('threadState', event => states.push(event.change));
  await client.discoverOwner('allowed');
  await client.followThread('allowed');
  assert.equal(states[0].conversationState.turns[0].turnId, 'turn');
  assert.equal(states[0].conversationState.turns[0].turnStartedAtMs, 12000);
  assert.equal(states[0].conversationState.threadRuntimeStatus.type, 'active');
  view.turns[0].status = 'completed'; view.turns[0].items[1].text = 'done'; view.thread.status.type = 'idle';
  const updated = once(client, 'threadState');
  await updated;
  assert.equal(states.at(-1).conversationState.turns[0].items[1].text, 'done');
  assert.equal(states.at(-1).conversationState.threadRuntimeStatus.type, 'idle');
  assert.ok(states.at(-1).revision > states[0].revision);
  assert.ok(requests.every(request => ['tools/list', 'tools/call'].includes(request.method)));
});

test('303 items paginate in desktop order, cache prior pages and keep a mid-turn question across live edits', async t => {
  const client = new DesktopNativeClient({ pollMs: 60000 });
  client.connect = async () => { client.initialized = true; };
  const items = Array.from({ length: 303 }, (_, i) => ({
    id: 'row-' + i, type: 'commandExecution', status: 'completed', output: { text: 'ok' }
  }));
  const user = text => ({ type: 'userMessage', content: [{type:'text', text}] });
  Object.assign(items[0], user('start'));
  for (const tool of items.slice(1,8)) tool.output.text = 'x'.repeat(20000);
  Object.assign(items[23], { type: 'agentMessage', phase: 'commentary', text: 'progress' });
  Object.assign(items[124], { type: 'agentMessage', phase: 'final_answer', text: 'choose' });
  Object.assign(items[137], user('yes'));
  Object.assign(items[302], { type: 'agentMessage', phase: 'final_answer', text: 'par' });
  const requests = [];
  client.call = async (method, args) => {
    assert.equal(method, 'read_thread');
    assert.equal(args.itemLimit, 100);
    const end = Number(args.itemCursor || items.length);
    requests.push(end);
    const slice = { items: structuredClone(items.slice(Math.max(0, end-100), end)),
      ...(end > 100 ? {nextItemCursor: String(end-100)} : {}) };
    if (args.itemCursor) return {threadId:'active',turnId:'turn', ...slice};
    return {thread:{id:'active',kind:'codex',hostId:'local',model:'desktop-model',reasoningEffort:'high'},
      turns:[{ id:'turn', status:'inProgress', ...slice }]};
  };
  const historyReader = { close() {}, turns: async () => [{ id:'turn', status:'interrupted',
    timeline:[{id:'row-124',type:'message',delivery:'async',text:'choose',completedAtMs:345,
      questions:[{title:'choose',options:['yes','no']}]}] }] };
  const bridge = new DesktopBridge([{id:'active'}], {clientFactory: () => client,historyReader});
  t.after(() => bridge.close());
  await bridge.connect();
  const first = bridge.snapshot()[0];
  assert.deepEqual(requests, [303,203,103,3]);
  assert.equal(first.model, 'desktop-model');
  assert.equal(first.reasoningEffort, 'high');
  assert.equal(first.activeTurnId, 'turn');
  assert.equal(first.turns[0].input, 'start\n\nyes');
  const cached = client.subscriptions.get('active').previous.items;
  assert.ok(cached.reduce((n, item) => n + (item.type === 'commandExecution' ? item.output.text.length : 0), 0) <= 24000);
  assert.ok(first.turns[0].timeline[7].truncated);
  assert.deepEqual(first.turns[0].timeline.map(row => row.id), items.map(row => row.id));
  assert.equal(first.turns[0].timeline[124].delivery, 'async');
  assert.equal(first.turns[0].timeline[124].completedAtMs, 345);
  assert.deepEqual(first.turns[0].timeline[124].questions[0].options, ['yes', 'no']);
  assert.equal(first.turns[0].timeline[137].text, 'yes');
  items[302].text = 'partial answer';
  items.push({ ...user('yes'), id:'row-303' });
  await client.refresh('active');
  const [updated] = bridge.snapshot()[0].turns;
  assert.deepEqual(requests, [303,203,103,3,304]);
  assert.deepEqual(updated.timeline.map(row => row.id), items.map(row => row.id));
  assert.deepEqual(updated.agentMessages, ['progress','choose','partial answer']);
  assert.equal(updated.input,'start\n\nyes\n\nyes');
  assert.equal(first.turns[0].timeline[302].text, 'par');
  const reloaded = items.slice(0, 12);
  items.splice(0, items.length, ...reloaded);
  await client.refresh('active');
  assert.deepEqual(bridge.snapshot()[0].turns[0].timeline.map(row => row.id),items.map(row => row.id));
});

test('native item cursors reject loops and foreign thread / turn pages, never publish mixed content', async t => {
  for (const overrides of [{ threadId:'other' }, { turnId:'other' }, { nextItemCursor:'loop' }]) {
    const client = new DesktopNativeClient();
    t.after(() => client.close());
    client.call = async (_, args) => args.itemCursor
      ? {threadId:'active', turnId:'turn', items:[{type:'agentMessage',id:'old',text:'PRIVATE'}], ...overrides}
      : {thread:{id:'active',kind:'codex',hostId:'local'},turns:[{id:'turn',items:[],nextItemCursor:'loop'}]};
    client.on('threadState', () => assert.fail('unexpected state'));
    await assert.rejects(client.followThread('active'), /游标重复|分页不匹配/);
  }
});

test('native transport sends once to the authorized chat and rejects unavailable controls', async t => {
  const { client, requests } = await fixture(t);
  await client.connect();
  await assert.rejects(client.startTurn('other', 'no'), /not enabled/);
  await client.startTurn('allowed', 'phone instruction');
  const sent = requests.filter(request => request.params?.tool === 'send_message_to_thread');
  assert.equal(sent.length, 1);
  assert.deepEqual(sent[0].params.arguments, { threadId: 'allowed', hostId: 'local', prompt: 'phone instruction' });
  assert.throws(() => client.interruptTurn('allowed', 'turn'), /电脑处理/);
  assert.throws(() => client.replyCommandApproval('allowed', 1, 'accept'), /电脑处理/);
});

test('next-turn selection intersects the native tool schema and visible catalog, and never mutates the desktop model',async t=>{
  const sendFields={model:{type:'string'},thinking:{type:'string',enum:['low','high','ultra']}};
  const {client,view,requests}=await fixture(t,DesktopClient,{sendFields});
  Object.assign(view.thread,{model:'original',reasoningEffort:'low',status:{type:'idle'}});
  view.turns[0].status='completed';
  let catalog=[{model:'new',defaultEffort:'persistent',efforts:['high','ultra','persistent'],
    serviceTiers:[{id:'priority'}],effortOptions:[{effort:'ultra'},{effort:'persistent'}]},
    {model:'excluded',efforts:['persistent']}];
  const historyReader={close(){},turns:async()=>[],models:async()=>catalog};
  const bridge=new DesktopBridge([{id:'allowed'}],{clientFactory:()=>client,historyReader});
  t.after(()=>bridge.close());
  await bridge.connect();
  const [row]=bridge.snapshot();
  assert.equal(row.modelSelectionMode,'nextTurn');
  assert.equal(row.capabilities.model,true);
  const result=await bridge.modelOptions('allowed');
  assert.equal(result.modelSelectionMode,'nextTurn');
  assert.deepEqual(result.current,{model:'original',effort:'low',serviceTier:'default'});
  assert.deepEqual(result.models,[{model:'new',defaultEffort:'high',efforts:['high','ultra'],serviceTiers:[],effortOptions:[{effort:'ultra'}]}]);
  const start={op:'start',model:'new',effort:'ultra',text:'next'};
  for (const invalid of [{model:'wrong'},{effort:'persistent'},{effort:'low'},{model:null},{effort:undefined},
    {op:'model'},{op:'steer'},{op:'queue'},{serviceTier:'priority'},{thinking:'ultra'}]) {
    await assert.rejects(bridge.command('allowed',{...start,...invalid}));
  }
  const saved=catalog;
  catalog=[];
  await assert.rejects(bridge.command('allowed',start),/可用列表/);
  catalog=saved;
  assert.equal(requests.some(r=>r.params.tool==='send_message_to_thread'),false);
  await bridge.command('allowed',start);
  assert.deepEqual(requests.filter(r=>r.params.tool==='send_message_to_thread').map(r=>r.params.arguments),
    [{threadId:'allowed',hostId:'local',prompt:'next',model:'new',thinking:'ultra'}]);
  assert.equal(bridge.snapshot()[0].model,'original');
  view.thread.status.type='active';
  await assert.rejects(bridge.command('allowed',start),/处理|正在执行/);
  assert.equal(requests.filter(r=>r.params.tool==='send_message_to_thread').length,1);
});

test('a native send tool without both option fields cannot accept model overrides',async t=>{
  const {client,requests}=await fixture(t,DesktopNativeClient,{sendFields:{model:{type:'string'}}});
  await client.connect();
  assert.equal(client.capabilities.start,true);
  assert.equal(client.capabilities.model,false);
  await assert.rejects(client.startTurn('allowed','next',{model:'one',effort:'high'}),/未提供/);
  await assert.rejects(client.steerTurn('allowed','next',{model:'one',effort:'high'}),/不能切换/);
  assert.equal(requests.some(r=>r.params.tool==='send_message_to_thread'),false);
});

test('Windows discovers the desktop tools pipe without its companion MCP transport', () => {
  const base='codex-app-tools-'+randomUUID();
  assert.deepEqual(windowsDesktopPipes([base, base+'.mcp', base+'/other', 'codex-ipc', 'codex-app-tools-']),
    ['\\\\.\\pipe\\'+base]);
});

test('Windows lets the renderer finish discovery and recovers after a transient launch error', async () => {
  const client=new DesktopNativeClient({ platform:'win32', pipePath:'test' });
  let ready=false;
  client.open=async()=>{ client.socket={destroy(){this.destroyed=true;}}; };
  client.request=async(method,params,deadline)=>{
    assert.equal(method,'tools/list');
    assert.deepEqual(params,{threadStartKind:'all'});
    assert.ok(deadline>10000 && deadline<=12000);
    if(!ready) throw Error('private desktop failure');
    return {tools:[{namespace:'codex_app',name:'read_thread'}]};
  };
  await assert.rejects(client.connect(), /private desktop failure/);
  assert.equal(client.initialized===true,false);
  assert.match(client.connectionNotice,/Codex 窗口/);
  assert.doesNotMatch(client.connectionNotice,/private/);
  assert.equal(client.capabilities.start,false);
  ready=true;
  await client.connect();
  assert.equal(client.initialized,true);
  assert.match(client.connectionNotice,/仅支持读取/);
  client.close();
});

test('Windows drops a stale legacy handshake and only reads on the replacement native transport', async t => {
  const { client,requests }=await fixture(t,DesktopClient);
  const old=net.createServer(socket=>socket.once('data',()=>socket.end()));
  old.listen(client.options.pipePath);
  await once(old,'listening');
  t.after(()=>new Promise(resolve=>old.close(resolve)));
  await client.connect();
  assert.equal(client.connectionMode,'native');
  await client.discoverOwner('allowed');
  assert.deepEqual(requests.map(r=>r.params.tool||r.method),['tools/list','read_thread']);
});

test('Windows never treats an explicit legacy rejection as a stale endpoint', async t => {
  const { client, requests } = await fixture(t, DesktopClient);
  const legacy = net.createServer(socket => {
    const decoder = new FrameDecoder(message => {
      assert.equal(message.method, 'initialize');
      socket.end(encodeFrame({ type:'response', requestId:message.requestId,
        method:'initialize', resultType:'error', error:'not-allowed' }));
    });
    socket.on('data', chunk => decoder.push(chunk));
  });
  legacy.listen(client.options.pipePath);
  await once(legacy, 'listening');
  t.after(() => new Promise(resolve => legacy.close(resolve)));
  await assert.rejects(client.connect(), {reason:'not-allowed'});
  assert.equal(client.connectionMode, 'offline');
  assert.equal(requests.length, 0);
});

test('legacy pipe missing falls back to native and makes the phone bridge ready', async t => {
  const { client } = await fixture(t, DesktopClient);
  const bridge = new DesktopBridge([{ id: 'allowed' }], { clientFactory: () => client });
  t.after(() => bridge.close());
  await bridge.connect();
  const snapshot = bridge.snapshot()[0];
  assert.equal(snapshot.ready, true);
  assert.equal(snapshot.activeTurnId, 'turn');
  assert.equal(snapshot.queueSupported, false);
  assert.equal(snapshot.connectionMode, 'native');
  assert.equal(snapshot.writable, true);
  assert.equal(snapshot.historyReady, false);
  assert.deepEqual(snapshot.capabilities, { start:true, steer:true, queue:false, interrupt:false, approvals:false, model:false, answer:false,
    attachments:true, skills:false, queueAttachments:false, queueSkills:false, compact:false });
  for (const op of ['interrupt', 'queue', 'queue-remove', 'approve', 'answer', 'model']) {
    await assert.rejects(bridge.command('allowed', { op }), /电脑处理/);
  }
  assert.match(snapshot.connectionNotice, /审批/);
  assert.equal(snapshot.turns[0].input, 'hello');
  assert.deepEqual(snapshot.turns[0].agentMessages, ['working']);
});

test('native disconnection clears readiness and unfollow stops polling', async t => {
  const { client, requests } = await fixture(t);
  await client.connect(); await client.followThread('allowed');
  client.unfollowThread('allowed');
  const count = requests.length;
  await new Promise(resolve => setTimeout(resolve, 65));
  assert.equal(requests.length, count);
  const disconnected = once(client, 'disconnected');
  client.socket.destroy(); await disconnected;
  assert.equal(client.initialized, false);
});

test('Mac socket discovery ignores shared paths, symlinks, ordinary files and MCP sockets', { skip: process.platform === 'win32' }, async t => {
  const { client, root, pipePath, requests } = await fixture(t, DesktopClient, { discover: true });
  const dir = join(root, 'codex-app-tools-mock');
  await symlink(dir, join(root, 'codex-app-tools-link'));
  await symlink(pipePath, join(dir, 'link.sock'));
  await writeFile(join(dir, 'file.sock'), '', { mode: 0o600 });
  const mcp = net.createServer(socket => socket.destroy());
  mcp.listen(pipePath + '.mcp');
  await once(mcp, 'listening');
  t.after(() => mcp.close());
  await chmod(pipePath + '.mcp', 0o600);
  assert.deepEqual(await macDesktopSockets(root), [pipePath]);
  await chmod(dir, 0o755);
  assert.deepEqual(await macDesktopSockets(root), []);
  await chmod(dir, 0o700);
  await chmod(pipePath, 0o660);
  assert.deepEqual(await macDesktopSockets(root), []);
  await chmod(pipePath, 0o600);
  await client.connect();
  assert.equal(client.connectionMode, 'native');
  assert.deepEqual(requests.map(r => r.method), ['tools/list']);
});

test('Mac reports a failed desktop handshake separately from a missing chat', { skip: process.platform === 'win32' }, async t => {
  const f = await fixture(t, DesktopClient, { discover: true });
  await f.shutdown();
  const rejected = net.createServer(socket => socket.destroy());
  rejected.listen(f.pipePath);
  await once(rejected, 'listening');
  t.after(() => rejected.close());
  await chmod(f.pipePath, 0o600);
  await assert.rejects(f.client.connect());
  assert.equal(f.client.initialized, false);
  assert.match(f.client.connectionNotice, /Codex 桌面/);
  assert.doesNotMatch(f.client.connectionNotice, /打开聊天/);
});

test('Mac retries stale sockets and discovers a replacement after disconnect', { skip: process.platform === 'win32' }, async t => {
  const f = await fixture(t, DesktopClient, { discover: true });
  const stale = net.createServer(socket => socket.destroy());
  const stalePath = join(f.root, 'codex-app-tools-mock', 'expired.sock');
  stale.listen(stalePath);
  await once(stale, 'listening');
  t.after(() => stale.close());
  await chmod(stalePath, 0o600);
  await f.client.connect();
  assert.equal(f.client.initialized, true);
  const disconnected = once(f.client, 'disconnected');
  await f.shutdown();
  await disconnected;
  assert.equal(f.client.connectionMode, 'offline');
  const replacement = await fixture(t, DesktopClient, { root: f.root, name: 'next' });
  await f.client.connect();
  assert.equal(f.client.initialized, true);
  assert.equal(replacement.requests[0].method, 'tools/list');
});

test('read-only desktop does not advertise controls or send despite local authorization', async t => {
  const { client, requests } = await fixture(t, DesktopClient, { writable: false });
  const bridge = new DesktopBridge([{ id: 'allowed' }], { clientFactory: () => client });
  t.after(() => bridge.close());
  await bridge.connect();
  const [snapshot] = bridge.snapshot();
  assert.equal(snapshot.ready, true);
  assert.equal(snapshot.writable, false);
  assert.equal(snapshot.capabilities.start, false);
  assert.match(snapshot.connectionNotice, /仅支持读取/);
  await assert.rejects(bridge.command('allowed', { op: 'steer', text: 'blocked' }), /电脑处理/);
  await assert.rejects(client.startTurn('allowed', 'blocked'), /电脑处理/);
  assert.deepEqual(requests.map(r => r.params.tool || r.method), ['tools/list', 'read_thread']);
});

test('native read failure removes controls and an unchanged valid snapshot restores readiness', async t => {
  const {client, view, requests} = await fixture(t);
  const bridge = new DesktopBridge([{id: 'allowed'}], {clientFactory: () => client});
  t.after(() => bridge.close());
  await bridge.connect();
  assert.equal(bridge.snapshot()[0].ready, true);
  view.thread.hostId = 'another-host';
  await assert.rejects(client.refresh('allowed'), /不匹配/);
  assert.equal(bridge.snapshot()[0].ready, false);
  assert.equal(bridge.snapshot()[0].writable, false);
  await assert.rejects(bridge.command('allowed', {op: 'steer', text: 'blocked'}), /尚未就绪/);
  view.thread.hostId = 'local';
  await client.refresh('allowed');
  assert.equal(bridge.snapshot()[0].ready, true);
  assert.equal(requests.some(r => r.params.tool === 'send_message_to_thread'), false);
});

test('native attachments and skill mentions use the existing thread and supported prompt field',async t=>{
  const {client,requests}=await fixture(t);
  await client.connect();
  const attachments=[{name:'photo 1.png',path:'/desktop/photo 1.png',kind:'image'}];
  const skill={name:'design',path:'/desktop/my skill/SKILL.md'};
  await client.startTurn('allowed','',{attachments});
  await client.steerTurn('allowed','/design check',{attachments,skill});
  const sent=requests.filter(request=>request.params?.tool==='send_message_to_thread').map(request=>request.params.arguments);
  assert.equal(sent.length,2);
  for (const args of sent) {
    assert.deepEqual(Object.keys(args).sort(),['hostId','prompt','threadId']);
    assert.equal(args.threadId,'allowed');
    assert.ok(args.prompt.includes('## photo 1.png: /desktop/photo 1.png'));
  }
  assert.ok(sent[1].prompt.endsWith('[$design](</desktop/my skill/SKILL.md>) check'));
});

test('native final send check binds a steer to its original turn and never replays an ambiguous send', async t => {
  const {client,view,requests}=await fixture(t, DesktopNativeClient);
  await client.connect();
  view.turns[0].id='B'; view.turns[0].status='inProgress';
  view.thread.status={type:'active'};
  const sent=()=>requests.filter(r=>r.params?.tool==='send_message_to_thread');
  const refused=err=>err.notDelivered===true;
  await assert.rejects(client.steerTurn('allowed','original',{expectedTurnId:'A'}),refused);
  await assert.rejects(client.startTurn('allowed','next',{expectIdle:true}),refused);
  assert.equal(sent().length,0);
  await client.steerTurn('allowed','original',{expectedTurnId:'B'});
  assert.deepEqual(sent().map(r=>r.params.arguments),[{threadId:'allowed',hostId:'local',prompt:'original'}]);
  view.turns[0].status='completed';
  await assert.rejects(client.steerTurn('allowed','original',{expectedTurnId:'B'}),refused);
  const call=client.call.bind(client);
  client.call=async (method,...args)=>{if(method==='send_message_to_thread')throw Error('lost ack');return call(method,...args);};
  await assert.rejects(client.startTurn('allowed','test'),err=>!err.notDelivered&&err.message==='lost ack');
});
