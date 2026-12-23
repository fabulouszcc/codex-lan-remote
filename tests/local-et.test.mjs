import test from 'node:test';
import assert from 'node:assert/strict';
import { LocalEasyTier } from '../desktop/local-et.mjs';
import { createManager } from '../desktop/manager.mjs';
import { addresses, validateConfig } from '../desktop/config.mjs';
import { pairingInfo } from '../desktop/pairing.mjs';

const host = '10.15.17.1';
const network = `[network_identity]
network_name = "example"
network_secret = "fixture-only"
[[peer]]
uri = "tcp://example.test:11010"
[flags]
enable_encryption = true`;
const instance = (config=network, address=host, inst_id='A') => ({
  inst_id, ipv4_addr:address+'/24', config, otherPrivateData:'must-not-export'
});
function service(value, address=host) {
  return new LocalEasyTier({
    interfaces:()=>[{name:'utun3',address,cidr:address+'/24'}],
    cli:async()=>'/fixture/easytier-cli',
    execute:async (path,args)=>{
      assert.equal(path,'/fixture/easytier-cli');
      assert.match(args[1],/^127\.0\.0\.1:\d+$/);
      assert.deepEqual(args.slice(2),['--output','json','node']);
      return {stdout:JSON.stringify(value())};
    }
  });
}
const selection = row => ({mode:'external',localEasyTier:true,localAddress:row.address,localNetworkId:row.id});

test('existing ET only exposes a network summary until the selected instance is explicitly exported',async()=>{
  const et=service(()=>[ {result:instance()}, {result:instance(network,'10.15.17.2','B')} ]);
  const list=await et.list();
  assert.equal(list.networks.length,1);
  assert.doesNotMatch(JSON.stringify(list),/fixture-only|example\.test|must-not-export|network_secret/);
  const [row]=list.networks;
  assert.equal(row.canImport,true);
  const base={address:'https://'+host+':9443',code:'fixture'}, config={mode:'external',host};
  const plain=await pairingInfo(base,config,{mode:'external'});
  assert.equal(plain.networkMode,'existing');
  assert.ok(!('easytier' in plain));
  const input=selection(row);
  const profile=await et.forPairing(host,input);
  const qr=await pairingInfo(base,config,input,undefined,undefined,profile);
  assert.equal(qr.networkMode,'easytier');
  assert.deepEqual(qr.easytier,{name:'example',secret:'fixture-only',peers:'tcp://example.test:11010',dhcp:true,networkCidr:host+'/24'});
  assert.doesNotMatch(JSON.stringify(qr),/must-not-export|inst_id|localNetworkId|rpc_portal/);
  await assert.rejects(et.forPairing('10.0.0.1',input));
  await assert.rejects(et.forPairing(host,{...input,mode:'existing'}));
});

test('duplicate IPs, changed networks and unsupported secrets cannot be exported',async()=>{
  let current=instance();
  const et=service(()=>current);
  const [row]=(await et.list()).networks;
  current=instance(network.replace('fixture-only','different'));
  await assert.rejects(et.forPairing(host,selection(row)),/配置已变化/);
  current=[{result:instance()},{result:instance(network,host,'another')}];
  assert.ok((await et.list()).networks.every(item=>!item.canImport));
  await assert.rejects(et.forPairing(host,selection(row)));
  for(const toml of ['',network.replace('fixture-only','****'),network.replace('network_secret','removed'),
    network+'\n[secure_mode]\nenabled = true',network+'\npeer_public_key = "unsupported"',
    network.replace('tcp://','tcp://user:password@'),network.replace('example.test',host)]) {
    current=instance(toml);
    assert.equal((await et.list()).networks[0].canImport,false);
  }
  current=instance(network.replace('fixture-only',''));
  assert.equal((await et.list()).networks[0].canImport,true);
});

test('CLI errors leak no output and support a manual fallback',async()=>{
  const et=service(()=>{throw Error('fixture-only must-not-export');});
  const list=await et.list();
  assert.deepEqual(list.networks,[]);
  assert.doesNotMatch(JSON.stringify(list),/fixture-only|must-not-export/);
  assert.deepEqual((await new LocalEasyTier({cli:async()=>null}).list()).networks,[]);
});

test('local ET endpoints require manager auth and recheck before rotating the pairing code',async t=>{
  const address=addresses()[0]?.address;
  if(!address)return t.skip('No IPv4');
  let current=instance(network,address), saves=0, rotates=0;
  const config={host:address,mode:'external',port:9443,threads:[],allowSelectedChats:true};
  const store={load:async()=>config,public:async()=>config,save:async input=>{
    assert.equal(input.localEasyTier,undefined);
    assert.doesNotMatch(JSON.stringify(input),/fixture-only/);
    saves++;
  }};
  const localEt=service(()=>current,address);
  const runtime={start:async active=>{
    runtime.active={config:active};
    current=instance(network.replace('fixture-only','new'),address);
  },status:()=>({running:true}),stop:async()=>{},pairing:rotate=>{if(rotate)rotates++;return {address:'https://'+address+':9443'};}};
  const manager=await createManager({platform:'darwin',detectBinary:async()=>'',root:'fixture',port:0,store,runtime,localEt});
  t.after(()=>manager.close());
  const url=new URL('/api/local-et',manager.url);
  assert.equal((await fetch(url)).status,401);
  const headers={authorization:'Bearer '+manager.token,'content-type':'application/json'};
  const [row]=(await (await fetch(url,{headers})).json()).networks;
  const post=input=>fetch(new URL('/api/pairing',url),{method:'POST',headers,body:JSON.stringify(input)});
  const input={...selection(row),apply:true,rotate:true,config};
  assert.equal((await post({...input,localNetworkId:'wrong'})).status,400);
  assert.equal(saves,0);
  if (!row.canImport) return t.skip('Interface not suitable for a virtual subnet');
  assert.equal((await post(input)).status,400);
  assert.equal(saves,1);assert.equal(rotates,0);
  runtime.active={config:{...validateConfig(config),secretCipher:undefined}};
  assert.equal((await post({mode:'external',rotate:true})).status,200);
  assert.equal(rotates,1);
});
