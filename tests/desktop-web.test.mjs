import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import { readFile } from 'node:fs/promises';
import { setImmediate } from 'node:timers/promises';
import qrcode from 'qrcode-generator';
import { createManager } from '../desktop/manager.mjs';
import { pairingInfo } from '../desktop/pairing.mjs';

const html = await readFile(new URL('../desktop/web/index.html', import.meta.url), 'utf8');
const source = await readFile(new URL('../desktop/web/app.js', import.meta.url), 'utf8');
const lan = '192.168.9.2', virtual = '10.1.1.8';

// Run the shipped event handlers with local fixture data. No real profiles,
// system settings, permissions, desktop sessions or mobile clients are used.
async function page({ windows = false, config = null, detectedCodexBinary = 'fixture', localEt,
  confirm = () => true, pairingResponse = info => info } = {}) {
  const calls = [], controls = {};
  const state = {
    platform: windows ? 'win32' : 'darwin', config, detectedCodexBinary,
    capabilities: { bundledEasyTier: windows, autoStart: windows, elevate: windows },
    gateway: { running: false, devices: [], chats: [] }, easytier: { state: '未启动' }, events: [],
    addresses: [{ name: 'utun3', address: '10.3.3.1' }, { name: 'et_1', address: virtual }, { name: 'en0', address: lan }]
  };
  const element = () => ({
    textContent: '', value: '', hidden: false, disabled: false, dataset: {}, children: [],
    classList: { toggle() {}, remove() {} },
    append(...items) { this.children.push(...items); },
    replaceChildren(...items) { this.children = items; this.innerHTML = ''; },
    addEventListener(type, handler) { this['on' + type] = handler; },
    setCustomValidity(value) { this.error = value; },
    scrollIntoView() {}, focus() { this.focused = true; }
  });
  for (const [tag, id] of html.matchAll(/<[^>]*\sid="([^"]+)"[^>]*>/g)) {
    assert.ok(!controls[id], 'duplicate control ' + id);
    controls[id] = { ...element(), hidden: tag.includes(' hidden'), disabled: tag.includes(' disabled') };
  }
  const network = [...html.matchAll(/name="network" value="(\w+)"/g)].map(match => ({value:match[1]}));
  controls.settings.elements = { network };
  controls.settings.querySelectorAll = () => [];
  controls.bundledChoice.querySelector = () => network.find(input => input.value === 'bundled');
  const document = { ...element(), getElementById:id => controls[id], createElement:element };
  const api = async (path, options) => {
    if (path === '/api/status') return Response.json(state);
    if (path === '/api/local-et') {
      calls.push([path,options.method]);
      return localEt ? Response.json(localEt) : Response.json({error:'unavailable'}, {status:503});
    }
    const body = JSON.parse(options.body);
    calls.push([path,body]);
    if (path === '/api/pairing') {
      if (body.apply) {
        state.config = body.config;
        const { mode, host, port } = state.config;
        Object.assign(state.gateway, { running:true, mode, address:'https://' + host + ':' + port });
      }
      // A stored phone may become visible only after the gateway starts.
      if (!state.gateway.devices.length) state.gateway.devices.push({id:'prior',name:'older',createdAt:1});
      const profile = body.localEasyTier ? {
        name:localEt.networks.find(n => n.id === body.localNetworkId)?.name,
        networkCidr:body.localAddress + '/24', secret:'fixture-only', peers:'tcp://example.test:11010'
      } : undefined;
      const info = await pairingInfo({ address:state.gateway.address, fingerprint:'f'.repeat(64), code:'fixture',
        expiresAt:new Date(Date.now()+60000) },state.config,body,undefined,state.addresses,profile);
      return Response.json(pairingResponse(info));
    }
    return Response.json({});
  };
  const context = vm.createContext({
    qrcode, document, fetch:api, confirm, sessionStorage:{setItem() {}},
    location:{hash:'#fixture',pathname:'/'}, history:{replaceState() {}},
    Option:class { constructor(text,value){ Object.assign(this,{text,value}); } },
    setInterval() {}, setTimeout() {}, clearTimeout() {}
  });
  vm.runInContext(source, context);
  await setImmediate();
  assert.equal(controls.feedback.textContent,'');
  function choose(value) {
    network.value = value;
    controls.settings.oninput();
    network.find(radio => radio.value === value).onchange();
  }
  return { ui:controls, calls, state, choose, document, refresh:context.refresh, draft:context.draft };
}

test('fresh Mac pairing uses private LAN, accepts a single click and closes the code only for a newly paired phone', async () => {
  const { ui, calls, state, refresh } = await page();
  assert.equal(ui.lanAdapter.value,lan);
  assert.equal(ui.bundledChoice.hidden,true);
  assert.equal(ui.adminRow.hidden,true);
  assert.equal(ui.permissionRow.hidden,false);
  assert.equal(ui.resume.hidden,true);
  assert.equal(calls.length,0);
  await ui.pair.onclick();
  assert.equal(calls.length,1);
  const [[path,request]] = calls;
  assert.equal(path,'/api/pairing');
  assert.equal(request.apply,true);
  assert.equal(request.config.host,lan);
  assert.equal(request.config.allowSelectedChats,true);
  assert.deepEqual(request.config.threads,[]);
  assert.equal(request.config.easytier,undefined);
  assert.match(ui.qr.innerHTML,/<svg/);
  assert.equal(ui.pairing.hidden,false);
  assert.equal(ui.paired.hidden,true);
  state.gateway.devices.push({id:'new',name:'Android fixture',createdAt:Date.now()});
  await refresh();
  assert.equal(ui.qr.innerHTML,'');
  assert.equal(ui.pairingJson.value,'');
  assert.equal(ui.pairing.hidden,true);
  assert.match(ui.paired.textContent,/配对成功.*Android fixture/);
  await ui.pair.onclick();
  assert.equal(calls[1][1].apply,false);
  assert.equal(calls[1][1].config,undefined);
});

test('Windows built-in network shows the administrator action and never mixes credentials into LAN or external profiles', async () => {
  const { ui, calls, choose, draft } = await page({ windows:true });
  assert.equal(ui.adminRow.hidden,true);
  assert.equal(ui.bundled.hidden,true);
  ui.lanPort.value = 9449;
  choose('external');
  assert.equal(ui.lanAdapter.value,virtual);
  ui.lanPort.value = 9450;
  choose('bundled');
  assert.equal(ui.adminRow.hidden,false);
  assert.equal(ui.bundled.disabled,false);
  assert.equal(ui.lanSettings.disabled,true);
  assert.equal(calls.length,0);
  await ui.restartAdmin.onclick();
  assert.deepEqual(calls,[['/api/elevate',{}]]);
  ui.networkSecret.value = 'fake';
  ui.cidr.value = '10.254.0.1/24';
  assert.equal(draft().host,'10.254.0.1');
  assert.equal(draft().networkSecret,'fake');
  choose('existing');
  assert.equal(draft().host,lan);
  assert.equal(draft().port,9449);
  assert.equal(draft().networkSecret,undefined);
  choose('external');
  assert.equal(draft().host,virtual);
  assert.equal(draft().port,9450);
  assert.equal(draft().easytier,undefined);
  assert.equal(ui.adminRow.hidden,true);
  await ui.permissions.onclick();
  assert.deepEqual(calls.at(-1),['/api/permissions',{}]);
});

test('a saved offline address stays explicit, legacy chat scope persists and history alone never indicates a live desktop', async () => {
  const config = { mode:'existing', host:'192.168.9.9', port:9555, threads:[{id:'fixture'}] };
  const { ui, state, draft, refresh } = await page({ config });
  assert.equal(ui.lanAdapter.value,config.host);
  assert.match(ui.lanAdapter.error,/不可用/);
  assert.equal(draft().allowSelectedChats,false);
  assert.equal(ui.resume.hidden,false);
  state.addresses.push({name:'en4',address:config.host});
  state.gateway.running = true;
  state.gateway.chats = [{ historyReady:true, ready:false }];
  await refresh();
  assert.equal(ui.lanAdapter.error,'');
  assert.match(ui.desktopStatus.textContent,/历史可读/);
  assert.doesNotMatch(ui.desktopStatus.textContent,/个可发送/);
  state.gateway.chats = [{historyReady:true,ready:true,writable:true,connectionMode:'native'}];
  await refresh();
  assert.match(ui.desktopStatus.textContent,/定时刷新.*1 个可发送/);
});

test('existing computers can resume and switch networks from the main view without rotating the pairing code', async () => {
  const config = { mode:'existing', host:lan, port:9443, profiles:{external:{host:virtual,port:9555}} };
  const { ui, calls, choose } = await page({ config });
  assert.equal(ui.resume.hidden,false);
  await ui.resume.onclick();
  assert.deepEqual(calls,[['/api/start',{}]]);
  choose('external');
  assert.equal(ui.resume.hidden,false);
  assert.match(ui.resume.textContent,/切换/);
  await ui.resume.onclick();
  assert.deepEqual(calls.map(([path]) => path),['/api/start','/api/config','/api/start']);
  assert.equal(calls[1][1].host,virtual);
  assert.equal(calls[1][1].port,9555);
});

test('a single local ET network auto-selects its adapter, sharing is opt-in and never stored in the profile', async () => {
  const address = '10.3.3.1';
  const localEt = {networks:[{id:'lab',name:'Lab',address,prefix:24,canImport:true}]};
  const { ui, calls, choose, refresh, document } = await page({localEt});
  assert.equal(ui.localEtRow.hidden,true);
  assert.equal(ui.pairWithEt.hidden,true);
  choose('external');
  assert.equal(ui.localEtRow.hidden,false);
  assert.equal(ui.pairWithEt.hidden,false);
  assert.equal(ui.pair.textContent,'仅配对');
  assert.equal(calls.length,0);
  await ui.readLocalEt.onclick();
  assert.deepEqual(calls,[['/api/local-et','GET']]);
  assert.equal(ui.lanAdapter.value,address);
  assert.match(ui.lanAdapter.children[1].text,/Lab.*10\.3\.3\.1\/24/);
  await ui.pair.onclick();
  assert.equal(calls.at(-1)[1].config.host,address);
  assert.equal(calls.at(-1)[1].localEasyTier,undefined);
  assert.equal(calls.at(-1)[1].localNetworkId,undefined);
  assert.equal(calls.at(-1)[1].localAddress,undefined);
  assert.match(ui.qrTitle.textContent,/不含组网配置/);
  assert.equal(JSON.parse(ui.pairingJson.value).networkMode,'existing');
  assert.doesNotMatch(ui.pairingJson.value,/fixture-only|easytier/);
  assert.match(ui.pairHint.textContent,/密钥/);
  await refresh();
  await ui.pairWithEt.onclick();
  assert.deepEqual(calls.at(-1),['/api/pairing',{mode:'external',apply:false,rotate:true,
    localEasyTier:true,localAddress:address,localNetworkId:'lab'}]);
  assert.match(ui.expires.textContent,/密钥/);
  assert.match(ui.qrTitle.textContent,/入网并配对.*Lab/);
  assert.match(ui.qrInstructions.textContent,/扫码导入组网配置/);
  const data = JSON.parse(ui.pairingJson.value);
  assert.equal(data.networkMode,'easytier');
  assert.deepEqual(data.easytier,{name:'Lab',secret:'fixture-only',peers:'tcp://example.test:11010',
    networkCidr:address+'/24',dhcp:true});
  assert.match(ui.qr.innerHTML,/<svg/);
  document.hidden = true;
  document.onvisibilitychange();
  assert.equal(ui.pairing.hidden,true);
  assert.equal(ui.pairingJson.value,'');
  assert.equal(ui.qrTitle.textContent,'');
  document.hidden = false;
  await refresh();
  await ui.pairWithEt.onclick();
  assert.equal(calls.at(-1)[1].localEasyTier,true);
  ui.hideQr.onclick();
  assert.equal(ui.pairingJson.value,'');
  await ui.pair.onclick();
  assert.equal(calls.at(-1)[1].localEasyTier,undefined);
});

test('direct onboarding discovers the network and needs explicit confirmation before exporting or enabling', async () => {
  const localEt = {networks:[{id:'one',address:virtual,name:'共享测试',canImport:true}]};
  let approve = false;
  const notices = [];
  const { ui, calls, choose } = await page({localEt,confirm:text=>{notices.push(text);return approve;}});
  choose('external');
  await ui.pairWithEt.onclick();
  assert.deepEqual(calls,[['/api/local-et','GET']]);
  assert.match(notices[0],/共享测试.*[\s\S]+组网密钥/);
  assert.equal(ui.pairing.hidden,true);
  approve = true;
  await ui.pairWithEt.onclick();
  assert.equal(calls.at(-1)[1].localEasyTier,true);
  assert.equal(JSON.parse(ui.pairingJson.value).easytier.name,'共享测试');
  assert.doesNotMatch(JSON.stringify([notices,calls]),/fixture-only/);
});

test('explicit onboarding cannot silently downgrade to a QR without a usable ET profile', async () => {
  const localEt = {networks:[{id:'lab',name:'Lab',address:virtual,canImport:true}]};
  for (const invalid of [undefined,{}, {name:'Lab',peers:'tcp://example.test:11010',secret:'fixture-only',dhcp:true,networkCidr:'10.3.3.1/24'}]) {
    const { ui, choose } = await page({localEt,pairingResponse:info => info.easytier ?
      {...info,networkMode:invalid ? 'easytier':'existing',easytier:invalid} : info});
    choose('external');
    await ui.pair.onclick();
    assert.equal(ui.pairing.hidden,false);
    await ui.pairWithEt.onclick();
    assert.match(ui.feedback.textContent,/未取得完整组网配置/);
    assert.equal(ui.pairing.hidden,true);
    assert.equal(ui.pairingJson.value,'');
    assert.equal(ui.qr.innerHTML,'');
  }
});

test('multiple local networks retain separate export capability and changing adapters resets consent', async () => {
  const localEt = {networks:[
    {id:'one',address:virtual,name:'One',canImport:true},
    {id:'two',address:'10.3.3.1',name:'Two',canImport:false,note:'仅支持普通配对'}
  ]};
  const { ui, calls, choose, refresh, state } = await page({localEt});
  choose('external');
  await ui.readLocalEt.onclick();
  assert.match(ui.localEtNote.textContent,/2 个网络/);
  await refresh();
  await ui.pairWithEt.onclick();
  assert.equal(calls.at(-1)[1].localEasyTier,true);
  assert.equal(calls.at(-1)[1].localAddress,virtual);
  assert.equal(calls.at(-1)[1].localNetworkId,'one');
  assert.equal(calls.at(-1)[1].config.localEasyTier,undefined);
  assert.equal(calls.at(-1)[1].config.easytier,undefined);
  ui.lanAdapter.value = '10.3.3.1';
  ui.lanAdapter.onchange();
  assert.equal(ui.pairingJson.value,'');
  assert.match(ui.modeHint.textContent,/仅支持普通配对/);
  const before = calls.length;
  await ui.pairWithEt.onclick();
  assert.equal(calls.length,before);
  assert.match(ui.feedback.textContent,/仅支持普通配对/);
  await ui.pair.onclick();
  assert.equal(calls.at(-1)[1].localEasyTier,undefined);
  ui.lanAdapter.value = virtual;
  ui.lanAdapter.onchange();
  await ui.pairWithEt.onclick();
  assert.equal(ui.pairing.hidden,false);
  state.addresses = state.addresses.filter(row => row.address !== virtual);
  await refresh();
  assert.equal(ui.pairing.hidden,true);
  assert.equal(ui.pairingJson.value,'');
  await ui.pairWithEt.onclick();
  assert.equal(ui.pairing.hidden,true);
  choose('existing');
  assert.equal(ui.localEtRow.hidden,true);
  assert.equal(ui.pairWithEt.hidden,true);
});

test('local discovery failure allows ordinary pairing with the existing virtual adapter', async () => {
  const { ui, calls, choose } = await page();
  choose('external');
  await ui.readLocalEt.onclick();
  assert.match(ui.localEtNote.textContent,/手动选择/);
  await ui.pairWithEt.onclick();
  assert.ok(calls.every(([path]) => path === '/api/local-et'));
  assert.equal(ui.pairing.hidden,true);
  await ui.pair.onclick();
  assert.equal(calls.at(-1)[1].config.host,virtual);
  assert.equal(calls.at(-1)[1].localEasyTier,undefined);
});

test('network permission button requires local admin auth and can only request a fixed platform panel', async t => {
  const calls = [];
  const manager = await createManager({
    root:'fixture', platform:'darwin', port:0,
    openPermissions:async platform => calls.push(platform),
    runtime:{stop:async () => {}}, store:{}
  });
  t.after(() => manager.close());
  const request = (body, token = manager.token) => fetch(new URL('/api/permissions', manager.url), {
    method:'POST', headers:{authorization:'Bearer ' + token,'content-type':'application/json'}, body:JSON.stringify(body)
  });
  assert.equal((await request({}, 'wrong')).status,401);
  assert.equal((await request({command:'other'})).status,400);
  assert.deepEqual(calls,[]);
  assert.equal((await request({})).status,200);
  assert.deepEqual(calls,['darwin']);
});
