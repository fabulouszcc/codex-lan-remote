import test from 'node:test';
import assert from 'node:assert/strict';
import { ThreadState, getTurns, summarizeThread, activeTurn } from '../server/thread-state.mjs';
import { turnTimeline } from '../server/turn-timeline.mjs';
import { pendingQuestions } from '../server/user-questions.mjs';
import { HistoryReader } from '../server/history-reader.mjs';

test('only the latest canonical turn determines live activity',()=>{
  const old={turnId:'old',status:'inProgress',items:[]},last={turnId:'latest',status:'completed',items:[]};
  const state={turnHistory:{kind:'canonical',history:{islands:[{entries:[{value:'old'},{value:'latest'}]}],entitiesByKey:{old,latest:last}}}};
  assert.equal(activeTurn(state),null);assert.equal(summarizeThread(state).activity,undefined);last.status='inProgress';assert.equal(activeTurn(state).turnId,'latest');assert.ok(summarizeThread(state).activity);
});
test('streaming patches preserve old snapshots and share untouched large branches',()=>{
  const store=new ThreadState();store.apply({type:'snapshot',revision:1,conversationState:{large:{payload:'x'.repeat(1000000)},turns:[{text:'before'}]}});
  const before=store.state;store.apply({type:'patches',baseRevision:1,revision:2,patches:[{op:'replace',path:['turns',0,'text'],value:'after'}]});
  assert.equal(before.turns[0].text,'before');assert.equal(store.state.turns[0].text,'after');assert.equal(store.state.large,before.large);assert.notEqual(store.state.turns,before.turns);
  const valid=store.state;assert.throws(()=>store.apply({type:'patches',baseRevision:2,revision:3,patches:[{op:'replace',path:['large','payload'],value:'changed'},{op:'replace',path:['missing'],value:'invalid'}]}));
  assert.equal(store.state,valid);assert.equal(valid.large.payload.length,1000000);
});
test('live activity exposes only visible reasoning summary and disappears when the turn completes',()=>{
  const state={turns:[{turnId:'t',status:'inProgress',items:[{type:'reasoning',summary:[{text:'Visible progress'}],content:[{text:'PRIVATE'}],encryptedContent:'PRIVATE'}]}]};
  const activity=summarizeThread(state).activity;assert.equal(activity.summary,'Visible progress');assert.ok(!JSON.stringify(activity).includes('PRIVATE'));assert.match(activity.label,/思考/);
  state.turns[0].status='completed';assert.equal(summarizeThread(state).activity,undefined);
});

test('desktop follow-up messages and tools retain chronological placement in live and stored projections', async () => {
  const items=[{type:'userMessage',id:'u1',content:[{type:'text',text:'first'}]}, {type:'agentMessage',id:'a1',text:'checking'},
    {type:'commandExecution',id:'c1',command:'echo ok',status:'completed',aggregatedOutput:'ok'},
    {type:'userMessage',id:'u2',content:[{type:'text',text:'desktop follow-up'}]},
    {type:'agentMessage',id:'a2',text:'adjusting'}, {type:'mcpToolCall',id:'m1',tool:'read',status:'completed',result:{content:[{type:'text',text:'result'}],_meta:{secret:'never-forward'}}},
    {type:'agentMessage',id:'a3',text:'done'}];
  const live=summarizeThread({turns:[{turnId:'t',params:{input:[{type:'text',text:'first'}]},items}]}).turns[0];
  assert.equal(live.input,'first\n\ndesktop follow-up');
  assert.deepEqual(live.timeline.map(i=>i.id),['u1','a1','c1','u2','a2','m1','a3']);
  assert.deepEqual(live.timeline.map(i=>i.type),['user','message','tool','user','message','tool','message']);
  assert.equal(live.timeline[5].output,'result');assert.ok(!JSON.stringify(live).includes('never-forward'));
  const reader=new HistoryReader('unused');reader.connect=async()=>{};reader.request=async()=>({data:[{id:'t',items}]});
  assert.deepEqual((await reader.turns('thread'))[0].timeline,live.timeline);
});
test('accepted desktop steering input remains visible and canonical replacement does not duplicate it', () => {
  const first={type:'userMessage',id:'u1',content:[{type:'text',text:'first'}]};
  const steer={type:'steeringUserMessage',id:'s1',status:'accepted',clientUserMessageId:'client2',serverUserMessageId:'u2',input:[{type:'text',text:'follow-up'},{type:'input_image',image_url:'PRIVATE'}],restoreMessage:{secret:'PRIVATE'}};
  const turn={params:{input:first.content},items:[first,{type:'agentMessage',id:'a',text:'working'},steer]};
  const summary=summarizeThread({turns:[turn]}).turns[0];
  assert.equal(summary.input,'first\n\nfollow-up');
  assert.equal(summary.timeline.find(item=>item.id==='s1').clientMessageId,'client2');
  assert.deepEqual(summary.timeline.map(i=>i.id),['u1','a','s1']);
  assert.ok(!JSON.stringify(summary).includes('PRIVATE'));
  turn.items.push({type:'userMessage',id:'u2',clientId:'client2',content:[{type:'text',text:'follow-up'}]});
  assert.equal(turnTimeline(turn.items).find(item=>item.id==='u2').clientMessageId,'client2');
  assert.deepEqual(turnTimeline(turn.items).filter(i=>i.type==='user').map(i=>i.text),['first','follow-up']);
});

test('native phone prompt appears once, in order, on both the live and history paths', async () => {
  const prompt = 'First line\nSecond <input> & 中文';
  const text = '<codex_delegation>\n  <source_thread_id>own</source_thread_id>\n  <input>' + prompt + '</input>\n</codex_delegation>';
  const item = { type: 'functionCallOutput', id: 'f', name: 'send_message_to_thread', namespace: 'codex_app' };
  const reply = { type: 'agentMessage', id: 'a', text: 'OK' };
  const live = summarizeThread({ id: 'own', turns: [{ turnId: 't', items: [
    { ...item, output: { text, truncated: false } }, reply
  ] }] }).turns[0];
  assert.equal(live.input, prompt);
  assert.deepEqual(live.timeline.map(row => [row.type, row.text]), [['user', prompt], ['message', 'OK']]);
  assert.ok(!JSON.stringify(live).includes('source_thread_id'));
  const reader = new HistoryReader('unused');
  reader.connect = async () => {};
  reader.request = async () => ({ data: [{ id: 't', items: [{ ...item, kind: 'delegation', output: text }, reply] }] });
  const [stored] = await reader.turns('own');
  assert.equal(stored.input, live.input);
  assert.deepEqual(stored.timeline, live.timeline);
});

test('native input requires a complete matching self-delegation and never exposes foreign envelopes', () => {
  const output = '<codex_delegation><source_thread_id>own</source_thread_id><input>PRIVATE</input></codex_delegation>';
  const item = { type: 'functionCallOutput', id: 'f', name: 'send_message_to_thread', namespace: 'codex_app', output };
  for (const [id, value] of [['other', item], [undefined, item], ['own', { ...item, output: { text: output, truncated: true } }],
    ['own', { ...item, output: output.slice(0, -1) }], ['own', { ...item, kind: 'other' }]]) {
    const [turn] = summarizeThread({ id, turns: [{ turnId: 't', items: [value] }] }).turns;
    assert.equal(turn.input, '');
    assert.equal(turn.timeline[0].type, 'tool');
    assert.ok(!JSON.stringify(turn).includes('PRIVATE'));
  }
  assert.equal(turnTimeline([{ ...item, namespace: 'other' }], 'own')[0].type, 'tool');
});

test('timeline bounds tool detail and excludes hidden reasoning and media data', () => {
  const items=[{type:'reasoning',content:['HIDDEN']},{type:'functionCallOutput',id:'f',name:'test',output:[{type:'input_text',text:'visible'},{type:'encrypted_content',encrypted_content:'HIDDEN'},{type:'input_image',image_url:'HIDDEN'}]},
    ...Array.from({length:10},(_,i)=>({type:'dynamicToolCall',id:String(i),tool:'test',arguments:'x'.repeat(10000),contentItems:[{type:'inputText',text:'y'.repeat(10000)}]}))];
  const rows=turnTimeline(items);assert.equal(rows[0].output,'visible');assert.ok(!JSON.stringify(rows).includes('HIDDEN'));
  assert.ok(rows.reduce((size,row)=>size+row.input.length+row.output.length,0)<=24000);assert.ok(rows.some(row=>row.truncated));
});

test('desktop context and response annotations become only the request and bounded quote text', async () => {
  const annotations = [{ id: 'PRIVATE', text: 'selected', source: { messageId:'PRIVATE' } },
    { text: 'A'.repeat(2000) }, ...Array.from({length:12}, () => ({ text:'another' }))];
  const context = '<in-app-browser-context source="ambient-ui-state">[PRIVATE](/tmp/PRIVATE.md)</in-app-browser-context>\n## My request:\n'
    + '<external_codex_apps_open_page>PRIVATE</external_codex_apps_open_page>\n'
    + '# Response annotations:\nPRIVATE\n<response-annotations>\n' + JSON.stringify(annotations)
    + '\n</response-annotations>\n\n## My request:\n';
  const item = { type:'userMessage', id:'user', content:[{ type:'text', text:context + 'please change' }] };
  const [row] = summarizeThread({turns:[{turnId:'turn',items:[item]}]}).turns;
  assert.equal(row.input, 'please change');
  assert.equal(row.timeline[0].text, 'please change');
  assert.equal(row.timeline[0].quotes[0], 'selected');
  assert.equal(row.timeline[0].quotes[1].length, 1200);
  assert.equal(row.timeline[0].quotes.length, 8);
  assert.deepEqual(row.timeline[0].files, []);
  assert.ok(!JSON.stringify(row).includes('PRIVATE'));
  const sample = 'example\n```xml\n' + context + '\n```';
  assert.equal(turnTimeline([{...item,content:[{type:'text',text:sample}]}])[0].text, sample);
  const reader = new HistoryReader('unused');
  reader.connect = async () => {};
  reader.request = async () => ({ data:[{id:'turn',items:[item],startedAt:123,completedAt:456,durationMs:333000}] });
  const [saved] = await reader.turns('thread');
  assert.deepEqual(saved.timeline, row.timeline);
  assert.equal(saved.completedAtMs, 456000);
  assert.equal(saved.durationMs, 333000);
});

test('native output wrapper, async questions and subagent events expose only visible fields', () => {
  const items = [
    {type:'commandExecution',id:'tool',output:{text:'stream',truncated:true,metadata:'PRIVATE'}},
    {type:'agentMessage',id:'async',phase:'final_answer',delivery:'async',questions:[
      {title:'question',options:['one','two',{metadata:'PRIVATE'}],secret:'PRIVATE'}
    ],completedAtMs:345},
    {type:'subAgentActivity',id:'sub',kind:'completed',agentPath:'PRIVATE',agentThreadId:'PRIVATE'},
  ];
  const [turn] = summarizeThread({turns:[{turnId:'turn',items,completedAtMs:678}]}).turns;
  assert.equal(turn.completedAtMs,678);
  assert.equal(turn.timeline[0].output,'stream');
  assert.equal(turn.timeline[0].truncated,true);
  assert.equal(turn.timeline[1].text,'question');
  assert.equal(turn.timeline[1].delivery,'async');
  assert.deepEqual(turn.timeline[1].questions,[{title:'question',options:['one','two']}]);
  assert.equal(turn.timeline[1].completedAtMs,345);
  assert.equal(turn.timeline[2].toolType,'subAgentActivity');
  assert.equal(turn.timeline[2].title,'子代理已完成');
  assert.ok(!JSON.stringify(turn).includes('PRIVATE'));
});

test('only a uniform desktop command classification becomes the action label', () => {
  const read = {type:'read',path:'PRIVATE',command:'PRIVATE'};
  const [reads,mixed,other] = turnTimeline([[read,read],[read,{type:'search'}],[{type:'unknown'}]]
    .map(commandActions => ({type:'commandExecution',commandActions})));
  assert.equal(reads.action, 'read');
  assert.equal(reads.title, '读取文件');
  assert.equal(mixed.action, undefined);
  assert.equal(other.action, undefined);
  assert.ok(!JSON.stringify([reads,mixed,other]).includes('PRIVATE'));
});

test('rebuilds state from a snapshot and ordered object/array changes', () => {
  const store = new ThreadState();
  store.apply({ type: 'snapshot', revision: 1, conversationState: { id: 'test', turns: [{ text: 'a' }], requests: [] } });
  store.apply({ type: 'patches', baseRevision: 1, revision: 2, patches: [
    { op: 'replace', path: ['turns', 0, 'text'], value: 'b' },
    { op: 'add', path: ['turns', 1], value: { text: 'c' } },
    { op: 'add', path: ['requests', 0], value: { id: 7 } },
  ] });
  store.apply({ type: 'patches', baseRevision: 2, revision: 3, patches: [{ op: 'remove', path: ['requests', 0] }] });
  assert.deepEqual(store.state, { id: 'test', turns: [{ text: 'b' }, { text: 'c' }], requests: [] });
  assert.equal(store.revision, 3);
});

test('gaps and invalid batches cannot partially mutate state or revision', () => {
  const store = new ThreadState();
  store.apply({ type: 'snapshot', revision: 3, conversationState: { id: 'test', turns: [] } });
  assert.throws(() => store.apply({ type: 'patches', baseRevision: 2, revision: 4, patches: [] }), /gap/);
  assert.throws(() => store.apply({ type: 'patches', baseRevision: 3, revision: 4, patches: [
    { op: 'replace', path: ['id'], value: 'changed' },
    { op: 'replace', path: ['missing', 'text'], value: 'invalid' },
  ] }), /parent/);
  assert.equal(store.state.id, 'test');
  assert.equal(store.revision, 3);
});

test('rejects prototype pollution and invalid array offsets', () => {
  const store = new ThreadState();
  store.apply({ type: 'snapshot', revision: 1, conversationState: { values: [] } });
  for (const path of [['__proto__', 'polluted'], ['constructor', 'prototype', 'polluted'], ['values', -1]]) {
    assert.throws(() => store.apply({ type: 'patches', baseRevision: 1, revision: 2, patches: [{ op: 'add', path, value: true }] }));
  }
  assert.equal({}.polluted, undefined);
  assert.equal(store.revision, 1);
});

test('canonical history order is independent of object insertion order and duplicated entries', () => {
  const state = { turns: [], turnHistory: { kind: 'canonical', history: {
    entitiesByKey: { b: { turnId: 'second' }, a: { turnId: 'first' } },
    islands: [{ entries: [{ value: 'a' }, { value: 'b' }] }, { entries: [{ value: 'b' }] }],
  } } };
  assert.deepEqual(getTurns(state).map(turn => turn.turnId), ['first', 'second']);
});

test('tool summaries retain action counts and activity boundaries without exposing identifiers', () => {
  const items = [
    {type:'commandExecution',activityPhase:{id:'PRIVATE'},commandActions:[{type:'read',path:'a'},{type:'read',path:'b'}]},
    {type:'commandExecution',activityPhase:{id:'PRIVATE'},commandActions:[{type:'search'}]},
    {type:'fileChange',pendingObjectiveId:'PRIVATE2',changes:[{path:'a'},{path:'b'}]}
  ];
  const rows=turnTimeline(items);
  assert.deepEqual(rows.map(row=>row.actionCount),[2,1,2]);
  assert.deepEqual(rows.map(row=>row.activityGroup??0),[0,0,1]);
  assert.ok(!JSON.stringify(rows).includes('PRIVATE'));
});

test('public running summaries only label the associated activity and omit internal calls', () => {
  const update = {type:'mcpToolCall',tool:'update_running_summary',arguments:{summary:'  查看文件  ',other:'PRIVATE'}};
  const command = {type:'commandExecution',activityPhase:{id:'PRIVATE'}};
  const rows = turnTimeline([command,update,command,command,{type:'agentMessage',text:'OK'},command,
    {type:'dynamicToolCall',tool:update.tool,argumentsPreview:'{"summary":"测试"}'},command,
    {...command,activityPhase:{id:'PRIVATE2'}},{...update,arguments:'{"summary":"PRIVATE'},command]);
  assert.deepEqual(rows.map(row=>row.activityLabel),[undefined,'查看文件','查看文件',undefined,undefined,'测试',undefined,undefined]);
  assert.notEqual(rows[0].activityGroup, rows[1].activityGroup);
  assert.ok(!JSON.stringify(rows).includes('PRIVATE'));
});

test('activity labels only use public phase text and structured command details', () => {
  const activityPhase = {id:'PRIVATE', summary:'Reading files', past:'Read files', objective:'PRIVATE'};
  const rows = turnTimeline([
    {type:'commandExecution', activityPhase, status:'inProgress', commandActions:[{type:'read', path:'C:\\PRIVATE\\README.md'}]},
    {type:'commandExecution', activityPhase, status:'completed', commandActions:[{type:'search', query:'word\n'.repeat(100)}]},
    {type:'commandExecution', commandActions:[{type:'listFiles', path:'/PRIVATE/folder/'}]},
    {type:'commandExecution', activityPhase:{id:'PRIVATE',summary:{past:'PRIVATE'}}, commandActions:[{type:'search', command:'PRIVATE'}]},
  ]);
  assert.deepEqual(rows.map(row=>row.activityLabel), ['Reading files','Read files',undefined,undefined]);
  assert.deepEqual(rows.map(row=>row.actionLabel), ['README.md','word '.repeat(16), 'folder',undefined]);
  assert.ok(!JSON.stringify(rows).includes('PRIVATE'));
});

test('subagent events use separate turn-local indexes and allowlisted actions', () => {
  const rows = turnTimeline(['started','interacted','completed','PRIVATE'].map((kind,index)=>({
    type:'subAgentActivity',kind,agentThreadId:index===1?'PRIVATE-B':'PRIVATE-A',agentPath:'PRIVATE'
  })));
  assert.deepEqual(rows.map(row=>row.action),['started','interacted','completed',undefined]);
  assert.deepEqual(rows.map(row=>row.agentIndex),[1,2,1,1]);
  assert.equal(turnTimeline([{type:'subAgentActivity',kind:'started',agentPath:'PRIVATE-B'}])[0].agentIndex,1);
  assert.ok(!JSON.stringify(rows).includes('PRIVATE'));
});

test('subagent activity shares the desktop leaf label and badge without its path or thread identity', () => {
  const event={type:'subAgentActivity',agentPath:'/root/parent_secret/verify__issues',agentThreadId:'agent-private'};
  const [start,end,other,invalid]=turnTimeline([
    {...event,kind:'started'}, {...event,kind:'completed'},
    {...event,agentPath:'/root/BUILD-check',kind:'interrupted'},
    {...event,agentPath:'/Users/parent_secret/session',kind:'completed'}
  ]);
  assert.equal(start.agentName,'Verify issues');
  assert.equal(start.agentAvatar,end.agentAvatar);
  assert.equal(start.agentAvatar,'agent-private'.split('').reduce((n,c)=>(n*31+c.charCodeAt(0))%2147483647,0)%28);
  assert.equal(other.agentName,'Build check');
  assert.equal(other.action,'interrupted');
  assert.equal(invalid.agentName,undefined);
  assert.doesNotMatch(JSON.stringify([start,end,other,invalid]),/agent-private|parent_secret|verify__issues/);
});

test('desktop running labels retain both tenses across commentary, never label agents or images',()=>{
  const update={type:'dynamicToolCall',namespace:'codex_app',tool:'update_running_summary'};
  const read={type:'commandExecution',status:'inProgress'};
  const done={...read,status:'completed'};
  const rows=turnTimeline([
    {...update,arguments:{labels:['正在核对','已核对','Issue']}},read,
    {type:'agentMessage',phase:'commentary',text:'进度'},
    {type:'subAgentActivity',kind:'completed'},{type:'imageView'},done,
    {...update,arguments:{summary:'正在检查',past:'已检查'}},done,
    {type:'userMessage',content:[]},done,
    {...update,arguments:{labels:['标题','标题','bad\nline']}},read,
    {...update,arguments:{summary:'x'.repeat(51)}},done
  ]);
  assert.deepEqual(rows.map(row=>row.activityLabel),
    ['正在核对 Issue',undefined,undefined,undefined,'已核对 Issue','已检查',undefined,undefined,undefined,undefined]);
});

test('live activity uses only the last public heading, never the body, hidden output or previous activity', () => {
  const items = [{type:'reasoning',summary:['Old title', {type:'summary_text',text:
    '## Getting started\nPRIVATE\n**Checking files**\nPRIVATE\n<!-- PRIVATE -->\n~~~\n# PRIVATE\n~~~'}],
    content:[{text:'PRIVATE'}], encryptedContent:'PRIVATE'}];
  const state = {turns:[{turnId:'t',status:'inProgress',items}]};
  const activity = () => summarizeThread(state).activity;
  assert.equal(activity().summary,'Checking files');
  items.push({type:'reasoning', summary:[], content:'PRIVATE'});
  assert.equal(activity().summary,'Checking files');
  assert.ok(!JSON.stringify(activity()).includes('PRIVATE'));
  for (const type of ['userMessage','steeringUserMessage','agentMessage','commandExecution',
    'mcpToolCall','fileChange','dynamicToolCall','imageView','subAgentActivity']) {
    items.push({type},{type:'reasoning',summary:[{type:'reasoning_text',text:'PRIVATE'}]});
    assert.equal(activity().summary,'');
    items.splice(-2);
  }
  items.push({type:'reasoning',summary:'### Next step\r\nDescription'});
  assert.equal(activity().summary,'Next step');
  state.requests=[{id:'r'}];
  assert.equal(activity().summary,'');
});

test('persistent activity reflects the current turn and desktop timestamps without synthesizing status', () => {
  const turn = {turnId:'t', status:'inProgress', items:[], firstTurnWorkItemStartedAtMs:456};
  const state = {turns:[turn],latestReasoningEffort:'persistent'};
  const activity = () => summarizeThread(state).activity;
  assert.equal(activity().startedAtMs,456);
  assert.equal(summarizeThread(state).turns[0].startedAtMs,456);
  assert.equal(activity().persistent,true);
  turn.params={effort:'low'};
  assert.equal(activity().persistent,false);
  turn.requestedReasoningEffort='persistent';
  turn.turnStartedAtMs=123;
  assert.equal(activity().persistent,true);
  assert.equal(activity().startedAtMs,123);
  turn.items.push({type:'sleep',id:'s'});
  turn.itemTimingsById={s:{startedAtMs:789}};
  assert.equal(activity().startedAtMs,789);
  turn.items[0].completedAtMs=890;
  assert.equal(activity().startedAtMs,123);
  turn.requestedReasoningEffort='high';
  assert.equal(activity().persistent,false);
  delete turn.status;
  assert.equal(activity(),undefined);
  assert.equal(summarizeThread(state).turns[0].status,undefined);
  const unknown = summarizeThread({turns:[{status:'inProgress',items:[]}]}).activity;
  assert.equal(unknown.persistent,false);
  assert.equal(unknown.startedAtMs,undefined);
  assert.equal(unknown.status,undefined);
});

test('native XML-escaped replies close the matching question and appear once in live and stored history', async () => {
  const question = {id:'call_123',type:'agentMessage',text:'请选择',questions:[{title:'A & B?'}]};
  const turn = {turnId:'turn',status:'inProgress',items:[question]};
  const state = {id:'own',turns:[turn]};
  const questionItemId = pendingQuestions(state)[0].questions[0].id;
  const answer = "A & B < > \"quoted\" 'single' \\path\n保留 &lt; &amp; &unknown;";
  const body = JSON.stringify([{questionItemId,question:'A & B?',answer}]);
  const encoded = body.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')
    .replaceAll('"','&quot;').replaceAll("'","&apos;");
  const output = '<codex_delegation>\n  <source_thread_id>own</source_thread_id>\n  <input>' +
    '&lt;send_user_message_question_reply&gt;\n' + encoded +
    '\n&lt;/send_user_message_question_reply&gt;</input>\n</codex_delegation>';
  const reply = {id:'reply',type:'functionCallOutput',kind:'delegation',namespace:'codex_app',
    name:'send_message_to_thread',output:{text:output,truncated:false}};
  turn.items.push(reply);
  const expected='<send_user_message_question_reply>\n'+body+'\n</send_user_message_question_reply>';
  const live=summarizeThread(state).turns[0];
  assert.deepEqual(pendingQuestions(state),[]);
  assert.equal(live.input,expected);
  assert.deepEqual(live.timeline.filter(row=>row.type==='user').map(row=>row.text),[expected]);
  const reader = new HistoryReader('unused');
  reader.connect = async()=>{};
  reader.request = async()=>({data:[{id:'turn',items:[question,{...reply,output}]}]});
  const [stored] = await reader.turns('own');
  assert.equal(stored.input,expected);
  assert.deepEqual(stored.timeline,live.timeline);
  for (const invalid of [{text:output,truncated:true},{text:output.replace('own','other')},
    {text:output.replaceAll('&lt;','&amp;lt;')},{text:output.slice(0,-1)}]) {
    reply.output=invalid;
    assert.equal(pendingQuestions(state).length,1);
  }
});

import {activityAnchors, readActivitySections, applyActivitySections} from '../server/desktop-activities.mjs';

test('a verified Mac activity group follows desktop order and preserves all tool details',()=>{
  const items=[
    {type:'agentMessage',id:'start',text:'I will check the updates.',phase:'commentary'},
    {type:'commandExecution',id:'cmd',command:'test',status:'completed',aggregatedOutput:'log'},
    {type:'subAgentActivity',id:'a',agentPath:'/root/verify_issues',agentThreadId:'agent',kind:'started'},
    {type:'subAgentActivity',id:'b',agentPath:'/root/verify_issues',agentThreadId:'agent',kind:'completed'},
    {type:'imageView',id:'i1',path:'/tmp/test.png'},
    {type:'imageView',id:'i2',path:'/tmp/test2.png'},
    {type:'commandExecution',id:'cmd2',command:'test2',status:'failed'},
    {type:'agentMessage',id:'end',text:'I have checked the updates.',phase:'commentary'}
  ];
  const timeline=turnTimeline(items), {indices}=activityAnchors(timeline);
  const events=[{anchor:0},{label:'Verify issues 已完成'},{label:'已查看 2 张图像'},
    {label:'正在核对项目进度'},{anchor:1}];
  const sections=readActivitySections(timeline,indices,events);
  const projected=applyActivitySections({timeline},sections).timeline;
  assert.deepEqual(projected.map(row=>row.id),['start','a','b','i1','i2','cmd','cmd2','end']);
  assert.equal(projected[5].desktopLabel,'正在核对项目进度');
  assert.equal(projected[5].desktopIcon,'book');
  assert.equal(projected[5].output,'log');
  assert.equal(projected[6].status,'failed');
  assert.equal(timeline[1].id,'cmd');
  assert.equal(timeline[1].desktopLabel,undefined);
  const changed=turnTimeline(items.map(item=>item.id==='cmd2'?{...item,id:'new'}:item));
  assert.deepEqual(applyActivitySections({timeline:changed},sections).timeline,changed);
  for(const invalid of [events.slice(0,-1),events.slice().reverse(),[...events,{anchor:1}],
    [...events.slice(0,-1),{label:'another group'},{anchor:1}],
    [{anchor:0},{label:'PRIVATE'},{anchor:1}]]){
    assert.equal(readActivitySections(timeline,indices,invalid).size,0);
  }
});

test('desktop labels never jump over an unmatched message, repeated anchors or a generated image',()=>{
  const a={type:'message',text:'Starting this unique task'};
  const b={type:'user',text:'# Files mentioned by the user:\n\n## screenshot.png: /tmp/a.png\n\n## My request:\nPlease try the updated task'};
  const tool={type:'tool',toolType:'commandExecution',id:'foo'};
  const events=[{anchor:0},{label:'Reviewing the task'},{anchor:1}];
  assert.deepEqual(activityAnchors([a,a,b]).anchors,['Please try the updated task']);
  for(const other of [{type:'user',text:'next'}, {...tool,toolType:'imageGeneration'}]){
    const rows=[a,tool,other,b];
    assert.equal(readActivitySections(rows,[0,3],events).size,0);
  }
});
