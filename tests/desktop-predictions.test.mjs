import test from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import {setTimeout as wait} from 'node:timers/promises';
import {DesktopBridge} from '../server/desktop-bridge.mjs';
import {predictionAnchors, predictionText} from '../server/desktop-predictions.mjs';
import {mobileStateWindow} from '../server/state-sync.mjs';

const answer = '第一段可见的回复文本。\n第二段用于核对当前窗口。';
const offered = '继续检查两个平台的兼容性';
function turn(turnId = 'one', text = answer) {
  return {turnId,status:'completed',items:[
    {type:'userMessage',id:'input',content:[{type:'text',text:'Private prompt'}]},
    {type:'agentMessage',id:'reply',phase:'final_answer',text},
  ]};
}
function thread(id) {
  return {id,desktopTitle:'Desktop '+id,turns:[turn()],threadRuntimeStatus:{type:'idle'},requests:[]};
}
async function fixture(t, read, delays = [0], options = {}) {
  const client = new EventEmitter();
  let revision = 0;
  const publish = (id,changes = {}) => client.emit('threadState',{conversationId:id,change:{
    type:'snapshot',revision:++revision,conversationState:{...thread(id),...changes}
  }});
  Object.assign(client,{
    connectionMode:'native',initialized:true,capabilities:{start:true},
    async connect(){},close(){},async followThread(id){publish(id);},async startTurn(){},
  });
  const bridge = new DesktopBridge(['a','b'].map(id=>({id,name:'Desktop '+id})),{
    clientFactory:()=>client,predictions:{read,delays,...options},
  });
  t.after(()=>bridge.close());
  await bridge.connect();
  const get = id => bridge.snapshot(id).find(row=>row.id===id)?.promptSuggestion;
  return {bridge,client,publish,get};
}

test('identity anchors only include ordered visible fragments of the final answer',()=>{
  const t=turn('one',[
    '# This is a heading',
    '- **This is a visible sentence**',
    '1. [The link label](https://example.invalid/private)',
    '![Do not use this image](secret.png)',
    '<!-- hidden block -->',
    '```sh','ignore this fenced command','```',
    'repeated paragraph','repeated paragraph',
    '第三段是这次响应的内容。',
  ].join('\n'));
  t.items.unshift({type:'agentMessage',text:'previous reply'},
    {type:'commandExecution',command:'ignore this command'});
  assert.deepEqual(predictionAnchors(t),['This is a heading','This is a visible sentence',
    'The link label','第三段是这次响应的内容。']);
  assert.deepEqual(predictionAnchors({timeline:[{type:'message',text:answer}]}),answer.split('\n'));
  assert.deepEqual(predictionAnchors({agentMessages:['ignore me',answer]}),answer.split('\n'));
  assert.deepEqual(predictionAnchors(turn('one',answer.replace('\n',''))).slice(0,2),answer.split('\n'));
  const single='这一轮已经把手机与桌面之间的推荐指令同步功能完整地验证了一遍';
  const parts=predictionAnchors(turn('one',single));
  assert.equal(parts.length,2);
  assert.equal(parts.join(''),single);
  assert.equal(predictionAnchors(turn('one','同一个重复的短语反复出现'.repeat(2))).length,1);
  assert.deepEqual(predictionAnchors({items:[...t.items,{type:'contextCompaction'}]}),[]);
  for(const change of [{phase:'commentary'},{delivery:'async'},{questions:[{}]}]) {
    assert.deepEqual(predictionAnchors({items:[{type:'agentMessage',text:answer,...change}]}),[]);
  }
  const many = predictionAnchors(turn('one',Array.from({length:100},(_,n)=>'Paragraph number '+n).join('\n')));
  assert.equal(many.length,48);
  assert.equal(many.at(-1),'Paragraph number 99');
  assert.ok(many.every(s=>s.length>=8&&s.length<=160));
});

test('predictions strip the desktop key hint and reject placeholders, commands or truncated reads',()=>{
  assert.equal(predictionText('检查最终结果\n按 Tab 键接受'),'检查最终结果');
  assert.equal(predictionText('检查手\n机端，\n以及桌面端。'),'检查手机端，以及桌面端。');
  assert.equal(predictionText('Review both\nplatforms Press Tab to accept'),'Review both platforms');
  assert.equal(predictionText('Try again Space to accept'),'Try again');
  assert.equal(predictionText('  '+offered+'  '),offered);
  for (const raw of [null,{},'','\u0000hidden','按Tab键接受','Press Tab to accept','和 Codex 一起工作',
    'Working…','Work with Codex','输入\u202e文本','发送消息以唤醒 Codex','使用 ChatGPT 工作',
    '向 Codex 下达任意指令\u200b','/compact','$test','::run','<hidden>','x'.repeat(513),
    'Try again...','继续处理…','按 Tab 键接受 手动发送','Try again\n'.repeat(7)]) {
    assert.equal(predictionText(raw),undefined);
  }
});

test('selection-only probe changes idle mobile state even if no turn bytes change',async t=>{
  const calls=[];
  const {bridge}=await fixture(t,async input=>{calls.push(input);return {text:offered};});
  assert.equal(bridge.snapshot()[0].promptSuggestion,undefined);
  assert.equal(bridge.snapshot(null)[0].promptSuggestion,undefined);
  bridge.snapshot('unknown');
  await wait(8);
  assert.equal(calls.length,0);
  let changes=0;
  bridge.on('changed',()=>changes++);
  const first=mobileStateWindow(bridge.snapshot('b'),null,1,null);
  bridge.snapshot('b');
  bridge.snapshot();
  await wait(12);
  assert.deepEqual(calls,[{title:'Desktop b',anchors:answer.split('\n')}]);
  assert.equal(changes,1);
  const delta=mobileStateWindow(bridge.snapshot('b'),first.baseline,2,'1').payload;
  assert.equal(delta.sync,'delta');
  assert.deepEqual(delta.threads.map(t=>t.turns),[[],[]]);
  assert.deepEqual(delta.threads[1].promptSuggestion,{turnId:'one',text:offered});
  assert.equal(Object.hasOwn(delta.threads[0],'promptSuggestion'),false);
  assert.ok(bridge.snapshot().every(row=>!Object.hasOwn(row,'promptSuggestion')));
  assert.equal(calls.length,1);
});

test('never probe an ambiguous, inactive, incomplete, unowned or read-only target',async t=>{
  let calls=0;
  const {bridge,publish,get,client}=await fixture(t,async()=>{calls++;return {text:offered};});
  for (const changes of [
    {turns:[]},{id:'b'},{desktopTitle:'Desktop b'},{desktopTitle:' '},
    {threadRuntimeStatus:{type:'active'}},{requests:[{id:2}]},{latestCollaborationMode:{mode:'plan'}},
    {turns:[turn('one','too short')]},{turns:[{...turn(),automationKind:'cron'}]},
    ...['failed','interrupted','inProgress'].map(status=>({turns:[{...turn(),status}]}))
  ]) {
    publish('a',changes);
    assert.equal(get('a'),undefined);
    await wait(4);
  }
  publish('a');
  bridge.entries.get('a').writable=false;
  get('a');await wait(5);
  bridge.entries.get('a').writable=true;
  client.capabilities.start=false;
  get('a');await wait(5);
  client.capabilities.start=true;
  client.emit('threadUnavailable',{conversationId:'a'});
  get('a');await wait(5);
  assert.equal(calls,0);
});

test('switching chats or changing the source turn aborts stale reads even if a helper returns late',async t=>{
  const probes=[];
  const {bridge,publish,get}=await fixture(t,(input,signal)=>new Promise(resolve=>probes.push({signal,resolve})));
  let changes=0;
  bridge.on('changed',()=>changes++);
  get('a');await wait(8);
  get('b');await wait(8);
  assert.equal(probes[0].signal.aborted,true);
  probes[0].resolve({text:'previous selection'});
  publish('b',{turns:[turn('two')]});
  assert.equal(probes[1].signal.aborted,true);
  probes[1].resolve({text:'previous turn'});
  assert.equal(get('b'),undefined);await wait(8);
  probes[2].resolve({text:offered});await wait(3);
  assert.equal(changes,2);
  assert.deepEqual(get('b'),{turnId:'two',text:offered});
  assert.equal(get('a'),undefined);
  bridge.close();
  await wait(5);
  assert.equal(probes.length,3);
});

test('a queue, accepted start or lost connection revokes a previously visible prediction',async t=>{
  const {bridge,client,get,publish}=await fixture(t,async()=>({text:offered}));
  get('a');await wait(8);
  assert.equal(get('a').text,offered);
  client.emit('queuedMessages',{conversationId:'a',messages:[{id:'queued',prompt:'queued message'}]});
  assert.equal(get('a'),undefined);
  client.emit('queuedMessages',{conversationId:'a',messages:[]});
  get('a');await wait(8);
  assert.equal(get('a').text,offered);
  await bridge.command('a',{op:'start',text:'hello'});
  assert.equal(get('a'),undefined);await wait(8);
  assert.equal(get('a'),undefined);
  publish('a',{turns:[turn('two')]});
  get('a');await wait(8);
  assert.equal(get('a').turnId,'two');
  client.emit('disconnected');
  assert.equal(get('a'),undefined);
});

test('delayed retries are bounded across polling and a failed helper cannot break the gateway',async t=>{
  let calls=0;
  const {bridge,get,publish}=await fixture(t,async()=>{
    if (++calls===3) throw Error('tool unavailable');
    return {};
  },[0,2]);
  get('a');
  for(let i=0;i<6;i++){await wait(5);assert.equal(get('a'),undefined);}
  assert.equal(calls,2);
  publish('a',{turns:[turn('two')]});
  get('a');await wait(15);
  assert.equal(calls,3);
  assert.ok(bridge.snapshot()[0].ready);
});

test('an explicit resync retries the same idle turn after the desktop opens its editor',async t=>{
  let calls=0;
  const {bridge,get}=await fixture(t,async()=>++calls===1?{}:{text:offered});
  get('a');await wait(8);
  assert.equal(get('a'),undefined);
  assert.equal(calls,1);
  bridge.selectPrediction('a');
  assert.equal(get('a'),undefined);
  await wait(8);
  assert.deepEqual(get('a'),{turnId:'one',text:offered});
  assert.equal(calls,2);
  bridge.selectPrediction('a');
  assert.equal(get('a').text,offered);
  assert.equal(calls,2);
});

test('late desktop hint reaches the next eligible phone poll without a resync',async t=>{
  let clock=0, calls=0;
  const {bridge,get}=await fixture(t,async()=>{
    if (++calls===1) throw Error('desktop temporarily unavailable');
    return {text:calls===2?'和 Codex 一起工作':offered};
  },[0,2],{now:()=>clock,retryMs:10});
  get('a');await wait(12);
  assert.equal(calls,1);
  clock=10;
  bridge.snapshot();await wait(6);
  assert.equal(calls,1,'management never probes');
  for(let i=0;i<8;i++)assert.equal(get('a'),undefined);
  await wait(12);
  assert.equal(calls,2,'one probe per eligible interval');
  clock=29;get('a');await wait(6);
  assert.equal(calls,2);
  clock=30;get('a');await wait(8);
  assert.equal(calls,3);
  assert.deepEqual(get('a'),{turnId:'one',text:offered});
  clock=1000;get('a');await wait(8);
  assert.equal(calls,3);
});

test('a verified hint survives a brief chat switch, never a changed turn or a queue',async t=>{
  let calls=0;
  const {get,bridge,publish,client}=await fixture(t,async()=>++calls===1?{text:offered}:{});
  get('a');await wait(8);
  assert.equal(get('a').text,offered);
  bridge.selectPrediction('b');assert.equal(get('b'),undefined);
  bridge.selectPrediction('a');assert.equal(get('a').text,offered);
  assert.equal(calls,1);
  get('b');
  client.emit('queuedMessages',{conversationId:'a',messages:[{id:'queue',prompt:'another prompt'}]});
  client.emit('queuedMessages',{conversationId:'a',messages:[]});
  assert.equal(get('a'),undefined);
  publish('a',{turns:[turn('another')]});
  assert.equal(get('a'),undefined);
});

test('a background desktop chat retains only its verified reply across resync and metadata updates',async t=>{
  let calls=0,clock=0;
  const {get,publish,bridge}=await fixture(t,async()=>++calls===1?{text:offered}:{},[0],{now:()=>clock});
  get('a');await wait(8);
  assert.equal(get('a').text,offered);
  bridge.snapshot(null);
  clock=45*60*1000;
  publish('a',{latestModel:'new-model'});
  bridge.selectPrediction('a');
  assert.equal(get('a').text,offered);
  bridge.selectPrediction('a');
  assert.equal(get('a').text,offered);
  assert.equal(calls,1,'no screenshot when the desktop has moved to another chat');
  get('b');publish('a',{turns:[turn('one',answer+' corrected')]});
  assert.equal(get('a'),undefined);
  await wait(8);
  assert.equal(get('a'),undefined,'same turn ID with different reply must invalidate the hint');
});

test('a cached hint is not restored after permission, subscription, name or desktop changes',async t=>{
  for (const reset of ['permission','title','desktop','turn','unavailable']) {
    let calls=0;
    const {get,publish,client,bridge}=await fixture(t,async()=>++calls===1?{text:offered}:{});
    get('a');await wait(8);
    assert.equal(get('a').text,offered);
    bridge.snapshot(null);
    if(reset==='permission'){
      bridge.entries.get('a').writable=false;
      bridge.emit('changed');
      bridge.entries.get('a').writable=true;
    }
    if(reset==='desktop')client.emit('disconnected');
    if(reset==='unavailable')client.emit('threadUnavailable',{conversationId:'a'});
    if(reset==='title')publish('a',{desktopTitle:'Renamed'});
    if(reset==='turn')publish('a',{turns:[turn('new')]});
    publish('a');
    assert.equal(get('a'),undefined,reset);
    bridge.close();
  }
});

test('only unresolved requests for this or an unknown turn block an idle suggestion',async t=>{
  const {get,publish}=await fixture(t,async()=>({text:offered}));
  publish('a',{requests:[{id:1,turnId:'old'},{id:2,params:{turnId:'past'}},{id:3,completed:true}]});
  get('a');await wait(8);
  assert.equal(get('a').text,offered);
  for(const request of [{id:4,turnId:'one'},{id:5,params:{turnId:'one'}},{id:6}]){
    publish('a',{requests:[request]});
    assert.equal(get('a'),undefined);
    await wait(8);
    assert.equal(get('a'),undefined);
  }
});
