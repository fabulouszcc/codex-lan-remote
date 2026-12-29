import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import http from 'node:http';
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { once } from 'node:events';
import { setTimeout as wait } from 'node:timers/promises';
import { adminCall, dataRoot, ensureManager, followManager, restoreAutoStart } from '../desktop/client.mjs';
import { setFollowCodex } from '../desktop/autostart.mjs';
import { desktopVersion } from '../desktop/version.mjs';

test('macOS stores its own identity under Application Support and honors an explicit data root', () => {
  const home = join(tmpdir(), 'mac-home');
  const options = {platform:'darwin', home, env:{LOCALAPPDATA:'windows'}};
  assert.equal(dataRoot(options),join(home,'Library','Application Support','CodexLAN'));
  assert.equal(dataRoot({...options,env:{CODEX_LAN_DATA_DIR:'custom-root'}}),'custom-root');
});

test('Windows background entry does not launch a daemon when auto-start is disabled', async () => {
  const root=await mkdtemp(join(tmpdir(),'codex-lan-disabled-task-'));
  await writeFile(join(root,'config.local.json'),'{"autoStart":false}');
  const child=spawn(process.execPath,[fileURLToPath(new URL('../desktop/background.mjs',import.meta.url)),'--data',root],{windowsHide:true,stdio:['ignore','ignore','ignore']});
  const [code]=await once(child,'exit');assert.equal(code,0);
  const status=JSON.parse(await readFile(join(root,'background-status.local.json'),'utf8'));
  assert.equal(status.enabled,false);
  await assert.rejects(readFile(join(root,'manager.local.json')),{code:'ENOENT'});
});

async function fixture(t) {
  const root = await mkdtemp(join(tmpdir(), 'codex-lan-bootstrap-'));
  let requests = 0;
  const server = http.createServer((request, response) => {
    requests++;
    assert.equal(request.headers.authorization, 'Bearer fixture-only');
    setTimeout(() => { response.writeHead(200, {'content-type':'application/json'}); response.end('{"kind":"codex-lan-manager"}'); }, 150);
  });
  await new Promise((resolve,reject) => {
    server.once('error',reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  t.after(() => new Promise(resolve => { server.closeAllConnections(); server.close(resolve); }));
  const endpoint = {origin:`http://127.0.0.1:${server.address().port}`,token:'fixture-only'};
  await writeFile(join(root,'manager.local.json'),JSON.stringify(endpoint));
  return {root,endpoint,requests:()=>requests};
}

test('automatic restore honors the saved opt-in and shares concurrent startup checks', async t => {
  const f=await fixture(t);
  assert.equal(await restoreAutoStart(f.root,'win32'),null); assert.equal(f.requests(),0);
  for(const autoStart of [false,'true',1]) {
    await writeFile(join(f.root,'config.local.json'),JSON.stringify({autoStart}));
    assert.equal(await restoreAutoStart(f.root,'win32'),null);
  }
  assert.equal(f.requests(),0);
  await writeFile(join(f.root,'config.local.json'),'{"autoStart":true}');
  assert.equal(await restoreAutoStart(f.root,'darwin'),null); assert.equal(f.requests(),0);
  const values=await Promise.all([restoreAutoStart(f.root,'win32'),ensureManager(f.root),ensureManager(f.root)]);
  assert.ok(values.every(value=>value.origin===f.endpoint.origin)); assert.equal(f.requests(),1);
});

test('MCP initialize reports the manifest version and only restores an opted-in manager on supported platforms', async t => {
  const f=await fixture(t);
  await writeFile(join(f.root,'config.local.json'),'{"autoStart":true}');
  const child=spawn(process.execPath,[fileURLToPath(new URL('../desktop/mcp.mjs',import.meta.url))],{windowsHide:true,env:{...process.env,CODEX_LAN_DATA_DIR:f.root},stdio:['pipe','pipe','pipe']});
  t.after(()=>child.kill()); child.stderr.resume();
  const lines=createInterface({input:child.stdout}); t.after(()=>lines.close());
  const replies=[];lines.on('line',line=>replies.push(JSON.parse(line)));
  child.stdin.write(JSON.stringify({jsonrpc:'2.0',id:1,method:'initialize',params:{protocolVersion:'2024-11-05'}})+'\n');
  const deadline=Date.now()+5000;
  const expectedRequests=process.platform==='win32'?1:0;
  while((!replies.length||f.requests()<expectedRequests)&&Date.now()<deadline)await new Promise(resolve=>setTimeout(resolve,10));
  assert.equal(replies[0]?.result.serverInfo.name,'codex-lan-desktop'); assert.equal(f.requests(),expectedRequests);
  assert.ok(desktopVersion);assert.equal(replies[0]?.result.serverInfo.version,desktopVersion);
  child.stdin.write('{"jsonrpc":"2.0","id":2,"method":"initialize"}\n');
  while(replies.length<2&&Date.now()<deadline)await new Promise(resolve=>setTimeout(resolve,10));
  assert.equal(replies.length,2);assert.equal(f.requests(),expectedRequests);
  // Allow bootstrap to finish before closing its parent. No extra protocol frames.
  await new Promise(resolve=>setTimeout(resolve,200));assert.equal(replies.length,2);
  child.stdin.end();await once(child,'exit');
});

async function macStatusClient(t, root, initializeOnly = false) {
  const child = spawn(process.execPath, [fileURLToPath(new URL('../desktop/mcp.mjs', import.meta.url))], {
    env: { ...process.env, CODEX_LAN_DATA_DIR:root, CODEX_LAN_MANAGER_PORT:'0' },
    stdio: ['pipe', 'pipe', 'ignore']
  });
  const exited = once(child, 'exit');
  const lines = createInterface({ input:child.stdout });
  t.after(() => {
    lines.close();
    if (child.exitCode === null && !child.signalCode) child.kill();
  });
  const reply = once(lines, 'line');
  child.stdin.write(JSON.stringify({ jsonrpc:'2.0', id:1, ...(initializeOnly
    ? { method:'initialize',params:{protocolVersion:'2024-11-05'} }
    : { method:'tools/call', params:{name:'phone_connection_status'} }) }) + '\n');
  const response = JSON.parse((await reply)[0]);
  assert.equal(response.id, 1);
  assert.ok(!response.result.isError);
  if (initializeOnly) assert.equal(response.result.serverInfo.name,'codex-lan-desktop');
  else assert.equal(JSON.parse(response.result.content[0].text).gateway.running, false);
  return {child, exited};
}

const mac = { skip:process.platform !== 'darwin', timeout:15000 };
test('Mac bootstrap requires an explicit opt-in, a saved profile and an attached MCP host', async t => {
  const f = await fixture(t);
  const options = {mcpChildren:new Set()};
  await setFollowCodex(f.root,true);
  assert.equal(await restoreAutoStart(f.root,'darwin',options),null);
  await writeFile(join(f.root,'config.local.json'),'{"autoStart":false}');
  assert.equal(await restoreAutoStart(f.root,'darwin'),null);
  for (const invalid of ['{"enabled":"true"}','{','{"enabled":false}']) {
    await writeFile(join(f.root,'codex-start.local.json'),invalid);
    assert.equal(await restoreAutoStart(f.root,'darwin',options),null);
  }
  assert.equal(f.requests(),0);
  await setFollowCodex(f.root,true);
  assert.equal((await restoreAutoStart(f.root,'darwin',options)).origin,f.endpoint.origin);
  assert.equal(f.requests(),1);
});

test('Mac MCP initialize alone retries an offline adapter, respects pause, and hands off on owner exit', mac, async t => {
  const prior = process.env.CODEX_LAN_MANAGER_PORT;
  process.env.CODEX_LAN_MANAGER_PORT='0';
  t.after(()=>{ if(prior===undefined) delete process.env.CODEX_LAN_MANAGER_PORT; else process.env.CODEX_LAN_MANAGER_PORT=prior; });
  const root = await mkdtemp(join(tmpdir(),'codex-lan-mcp-restore-'));
  t.after(() => rm(root, {recursive:true, force:true}));
  const saved = '{"mode":"external","host":"192.0.2.24","port":9443,"lanHost":"192.0.2.25","autoStart":false}';
  await writeFile(join(root,'config.local.json'),saved);
  await setFollowCodex(root,true);
  const file = join(root,'manager.local.json');
  async function waitForOwner() {
    for (let i=0;i<100;i++) {
      const endpoint=await readFile(file,'utf8').then(JSON.parse).catch(()=>null);
      if (endpoint) {
        const state = await adminCall(endpoint,'/api/status').catch(()=>null);
        if (state?.recovery.state === 'waiting') return endpoint;
      }
      await wait(35);
    }
    assert.fail('no plugin-owned manager waiting for its adapter');
  }
  const owner = await macStatusClient(t,root,true);
  const first = await waitForOwner();
  assert.equal((await adminCall(first,'/api/status')).pluginOwned,true);
  await adminCall(first,'/api/stop',{});
  const mcpChildren=new Set();
  const stop = followManager({root,mcpChildren,interval:40});
  t.after(async()=>{ await stop(); for (const child of mcpChildren) if (child.connected) child.disconnect(); });
  await wait(180);
  assert.equal((await adminCall(first,'/api/status')).recovery.state,'idle');
  assert.equal(mcpChildren.size,0);
  owner.child.stdin.end();
  await owner.exited;
  await wait(250);
  await assert.rejects(stat(file), {code:'ENOENT'});
  assert.equal(mcpChildren.size,0);
  // Even explicitly opening the settings/status tool must preserve a pause.
  const settings = await macStatusClient(t,root);
  const pausedEndpoint = JSON.parse(await readFile(file,'utf8'));
  const state = await adminCall(pausedEndpoint,'/api/status');
  assert.equal(state.paused,true);
  assert.equal(state.recovery.state,'idle');
  settings.child.stdin.end();
  await settings.exited;
  // Simulate a terminated desktop host without ever killing a real process.
  await writeFile(join(root,'codex-pause.local.json'),JSON.stringify({pid:0,at:0}));
  const second = await waitForOwner();
  assert.notEqual(second.pid,first.pid);
  assert.equal((await adminCall(second,'/api/status')).followCodex,true);
  assert.equal(await readFile(join(root,'config.local.json'),'utf8'),saved);
  await adminCall(second,'/api/follow-codex',{enabled:false});
  await stop();
  for (const child of mcpChildren) {
    const exited=once(child,'exit');
    child.disconnect();
    assert.equal((await exited)[0],0);
  }
  await assert.rejects(stat(file),{code:'ENOENT'});
  await assert.rejects(stat(join(root,'secrets')),{code:'ENOENT'});
});
test('Mac MCP status owns a foreground manager and closing a second client leaves it intact', mac, async t => {
  const root = await mkdtemp(join(tmpdir(),'codex-lan-mcp-owner-'));
  t.after(() => rm(root, {recursive:true, force:true}));
  const file = join(root, 'manager.local.json');
  const owner = await macStatusClient(t, root);
  const endpoint = JSON.parse(await readFile(file, 'utf8'));
  const state = await adminCall(endpoint, '/api/status');
  assert.equal(state.foreground, true);
  assert.equal(state.gateway.running, false);
  assert.equal(state.config, null);
  const guest = await macStatusClient(t, root);
  guest.child.stdin.end();
  assert.equal((await guest.exited)[0], 0);
  assert.equal(JSON.parse(await readFile(file, 'utf8')).pid, endpoint.pid);
  assert.equal((await adminCall(endpoint, '/api/status')).gateway.running, false);
  owner.child.stdin.end();
  assert.equal((await owner.exited)[0], 0);
  for (const item of ['manager.local.json','manager.lock','config.local.json'])
    await assert.rejects(stat(join(root,item)), {code:'ENOENT'});
});

test('Mac manager removes its own endpoint and lock when its MCP owner terminates without EOF', mac, async t => {
  const root = await mkdtemp(join(tmpdir(),'codex-lan-mcp-loss-'));
  t.after(() => rm(root, {recursive:true, force:true}));
  const owner = await macStatusClient(t, root);
  const file = join(root,'manager.local.json');
  await stat(file);
  owner.child.kill('SIGTERM');
  assert.equal((await owner.exited)[1], 'SIGTERM');
  const lock = join(root,'manager.lock');
  for (let i = 0; i < 100 && await stat(lock).catch(() => null); i++) await wait(50);
  await assert.rejects(stat(file), {code:'ENOENT'});
  await assert.rejects(stat(lock), {code:'ENOENT'});
});
