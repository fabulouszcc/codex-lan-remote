import test from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { setTimeout as pause } from 'node:timers/promises';
import { DesktopNativeClient } from '../server/desktop-native.mjs';
import { DesktopBridge } from '../server/desktop-bridge.mjs';
import { HistoryReader } from '../server/history-reader.mjs';
import { checkAnswerEcho, clearAnswerEcho, trackAnswerEcho } from '../server/answered-form.mjs';
import { turnTimeline } from '../server/turn-timeline.mjs';
import { pendingQuestions } from '../server/user-questions.mjs';

async function native(t, history = {}) {
  const view = {thread:{id:'chat',kind:'codex',hostId:'local',status:{type:'active',activeFlags:[]}},
    turns:[{id:'turn',status:'inProgress',items:[]}]};
  const client = new DesktopNativeClient({controlThreadIds:['chat'], pollMs:60000});
  client.initialized = client.capabilities.start = client.capabilities.steer = true;
  const sent = [];
  client.call = async (method,args) => {
    if (method === 'read_thread') return structuredClone(view);
    assert.equal(method,'send_message_to_thread');
    sent.push(args);
    return {threadId:'chat'};
  };
  const bridge = new DesktopBridge([{id:'chat'}], {clientFactory:()=>client,
    historyReader:{close(){},turns:async()=>[], ...history}});
  t.after(()=>bridge.close());
  await bridge.connect();
  return {view,client,bridge,sent,read:()=>bridge.snapshot()[0], refresh:()=>client.refresh('chat')};
}

test('native waiting flags are replaced by scoped structured requests and never expose tool arguments', async t => {
  const {view,read,refresh,bridge,client,sent} = await native(t);
  view.thread.status.activeFlags = ['waitingOnUserInput','waitingOnApproval'];
  await refresh();
  assert.deepEqual(read().attentionRequests.map(r=>r.kind),view.thread.status.activeFlags);
  view.requests = [
    {id:1,method:'item/permissions/requestApproval',params:{turnId:'turn',credentials:'PRIVATE'}},
    {id:2,method:'mcpServer/elicitation/request',params:{turnId:'turn',url:'PRIVATE'}},
    {id:3,method:'item/tool/requestOptionPicker',params:{turnId:'turn',prompt:'Choose?',options:['One','Two']}},
    {id:4,method:'item/tool/requestUserInput',params:{turnId:'turn',threadId:'chat',questions:[
      {id:'input',header:'Test',question:'Which?',placeholder:'Type',options:[{label:'One',description:'First'}]}]}},
    {id:5,method:'item/permissions/requestApproval',params:{turnId:'wrong'}},
    {id:6,method:'item/permissions/requestApproval',params:{threadId:'wrong'}},
    {id:7,method:'item/tool/requestOptionPicker',params:{turnId:'turn'}},
    {id:8,method:'item/tool/requestOptionPicker',params:{turnId:'turn',options:['One','Two']}},
    {id:9,method:'item/tool/requestUserInput',params:{turnId:'turn',placeholder:'Enter name'}},
  ];
  await refresh();
  const row = read();
  assert.deepEqual(row.attentionRequests.map(r=>r.id),[1,2,7]);
  assert.equal(JSON.stringify(row).includes('PRIVATE'),false);
  assert.deepEqual(row.questions.map(r=>r.id),[3,4,8,9]);
  assert.equal(row.questions[2].questions[0].options[1].label,'Two');
  assert.equal(row.questions[3].questions[0].placeholder,'Enter name');
  assert.ok(row.questions.every(r=>r.readOnly));
  assert.equal(row.questions[0].questions[0].options[0].label,'One');
  assert.equal(row.questions[1].questions[0].placeholder,'Type');
  assert.equal(row.questions[1].questions[0].options[0].description,'First');
  assert.equal(row.capabilities.answer,false);
  await assert.rejects(bridge.command('chat',{op:'answer',requestId:3,turnId:'turn'}),/电脑/);
  assert.equal(sent.length,0);
  view.requests.forEach(request => request.completed = true);
  view.thread.status.activeFlags = [];
  await refresh();
  assert.deepEqual(read().attentionRequests,[]);
  assert.deepEqual(read().questions,[]);
  assert.doesNotMatch(read().activity.label,/等待/);
  client.emit('disconnected');
  assert.deepEqual(read().attentionRequests,[]);
});

test('native reads retry late async metadata, reply via protocol and ignore replies from other threads', async t => {
  let calls = 0;
  const stored = {id:'turn',status:'inProgress',timeline:[
    {id:'question',type:'message',delivery:'async',questions:[{title:'Choose?',options:['One',{label:'Two',description:'Detail'}]}]},
    {id:'unrelated',type:'message',delivery:'async',questions:[{title:'Different'}]},
  ]};
  const {view,read,refresh,bridge,sent} = await native(t,{turns: async (id,opts) => {
    assert.equal(id,'chat');
    if (!opts) return [];
    assert.equal(opts.limit,1);
    return ++calls === 1 ? [{...stored,id:'old'}] : [stored];
  }});
  view.turns[0].items = [{id:'question',type:'agentMessage',text:'Please choose'}];
  await refresh();
  for(let i=0;i<60 && !read().questions.length;i++) await pause(50);
  const row = read();
  assert.equal(calls,2);
  assert.equal(row.questions.length,1);
  assert.equal(row.turns[0].timeline[0].questions[0].title,'Choose?');
  assert.equal(row.capabilities.answer,true);
  assert.equal(row.questions[0].readOnly,false);
  const q = row.questions[0].questions[0];
  assert.equal(q.options[1].description,'Detail');
  const answer = {op:'answer',turnId:'turn',requestId:'question',answers:{[q.id]:{answers:['Two']}}};
  const dismissals=[];
  bridge.dismissForm = details=>dismissals.push(details);
  await bridge.command('chat',answer);
  assert.equal(sent.length,1);
  const text = sent[0].prompt;
  assert.deepEqual(JSON.parse(text.slice(34,-35)),[{questionItemId:q.id,question:'Choose?',answer:'Two'}]);
  await assert.rejects(bridge.command('chat',answer),/已提交/);
  const reply = {id:'reply',type:'functionCallOutput',namespace:'codex_app',name:'send_message_to_thread',
    output:{text:'<codex_delegation><source_thread_id>other</source_thread_id><input>'+text+'</input></codex_delegation>'}};
  view.turns[0].items.push(reply);
  await refresh();
  assert.equal(read().questions[0].submitting,true);
  assert.equal(dismissals.length,0);
  reply.output.text = reply.output.text.replace('other','chat').replace('<send_user_message_question_reply>','&lt;send_user_message_question_reply&gt;')
    .replace('</send_user_message_question_reply>','&lt;/send_user_message_question_reply&gt;');
  await refresh();
  assert.deepEqual(read().questions,[]);
  assert.deepEqual(dismissals,[{thread:'chat',item:'question',questions:[{title:'Choose?',options:['One','Two']}]}]);
  view.turns[0].items.push({type:'agentMessage',id:'next',text:'next'});
  await refresh();
  assert.equal(dismissals.length,1);
  assert.equal(read().capabilities.answer,false);
  assert.equal(sent.length,1);
});

test('a reply already accepted on desktop wins over stale mobile input', async t => {
  const {view,read,refresh,bridge,sent} = await native(t);
  view.turns[0].items = [{id:'q',type:'agentMessage',text:'Choose',questions:[{title:'Which?'}]}];
  await refresh();
  const question = read().questions[0].questions[0];
  const text = '<send_user_message_question_reply>'+JSON.stringify([{questionItemId:question.id,answer:'OK'}])+'</send_user_message_question_reply>';
  view.turns[0].items.push({id:'reply',type:'userMessage',content:[{type:'text',text}]});
  await assert.rejects(bridge.command('chat',{op:'answer',turnId:'turn',requestId:'q',answers:{[question.id]:{answers:['A']}}}),/已处理/);
  assert.deepEqual(read().questions,[]);
  assert.equal(sent.length,0);
});

test('server queue pages merge with sidebar by submission identity, never by text', async () => {
  const local = [{id:'client',prompt:'same'},{id:'client2',prompt:'same'}];
  const reader = new HistoryReader(null,{sidebarReader:async()=>({'queued-follow-ups':{chat:local}})});
  reader.connect = async()=>{};
  reader.request = async(method,args)=>{
    assert.equal(method,'thread/queue/list'); assert.equal(args.threadId,'chat');
    return args.cursor ? {data:[{id:'two',input:[{type:'image',url:'PRIVATE'}]}]} :
      {data:[{id:'one',clientUserMessageId:'client',input:[{type:'text',text:'same'}]},
        {id:'invalid',threadId:'other',input:[{type:'text',text:'PRIVATE'}]}],nextCursor:'next'};
  };
  const rows = await reader.queuedMessages('chat');
  assert.deepEqual(rows.map(r=>r.id),['one','two','client2']);
  assert.equal(JSON.stringify(rows).includes('PRIVATE'),false);
  reader.request = async()=>{throw Object.assign(Error('not implemented'),{code:-32601});};
  assert.deepEqual(await reader.queuedMessages('chat'),local);
  assert.deepEqual(await reader.queuedMessages('other'),[]);
});

test('native queue refresh is read-only, preserves confirmed state on errors, clears on success and offline', async t => {
  let rows = [{id:'server',prompt:'first',serverQueue:true},{id:'attachment',context:{fileAttachments:[{label:'file.txt'}]}}];
  const {bridge,read,client} = await native(t,{queuedMessages:async()=>{if (!rows) throw Error();return rows;}});
  const refreshQueue = () => bridge.refreshQueue(bridge.entries.get('chat'));
  assert.equal(read().queueReadable,true);
  assert.equal(read().queueSupported,false);
  assert.deepEqual(read().queuedMessages.map(r=>r.text),['first','file.txt']);
  assert.ok(read().queuedMessages.every(row=>!row.removable));
  await assert.rejects(bridge.command('chat',{op:'queue-remove',messageId:'server'}),/电脑/);
  rows = null; await refreshQueue();
  assert.equal(read().queuedMessages.length,2);
  rows = []; await refreshQueue();
  assert.deepEqual(read().queuedMessages,[]);
  rows = [{id:'new',prompt:'updated'}]; await refreshQueue();
  assert.equal(read().queuedMessages[0].text,'updated');
  client.emit('disconnected');
  assert.deepEqual(read().queuedMessages,[]);
  assert.equal(read().queueReadable,false);
});

test('legacy queue writes exclude server entries and a delayed poll cannot undo a desktop queue event', async t => {
  const client = Object.assign(new EventEmitter(),{initialized:true,connect:async()=>{}, close(){},discoverOwner:async()=>'owner',
    loadHistory:async()=>{}, followThread:async id=>client.emit('threadState',{conversationId:id,change:{
      type:'snapshot',revision:1,conversationState:{id,turns:[]}}})});
  const rows = [{id:'server',prompt:'first',serverQueue:true},{id:'local',prompt:'second'}];
  const historyReader = {close(){},turns:async()=>[],queuedMessages:async()=>rows};
  const bridge = new DesktopBridge([{id:'chat'}],{clientFactory:()=>client,historyReader});
  t.after(()=>bridge.close());
  await bridge.connect();
  const queued = () => bridge.snapshot()[0].queuedMessages;
  assert.deepEqual(queued().map(r=>r.removable),[false,true]);
  await assert.rejects(bridge.command('chat',{op:'queue-remove',messageId:'server'}),/电脑/);
  let messages;
  client.setQueuedFollowUps = async(_,list)=>{messages=list;};
  await bridge.command('chat',{op:'queue',text:'third'});
  assert.deepEqual(messages.map(row=>row.text),['second','third']);
  let finish;
  historyReader.queuedMessages = ()=>new Promise(resolve=>{finish=resolve;});
  const poll = bridge.refreshQueue(bridge.entries.get('chat'));
  client.emit('queuedMessages',{conversationId:'chat',messages:[{id:'new',text:'fourth'}]});
  finish(rows);
  await poll;
  assert.deepEqual(queued().map(r=>r.text),['first','fourth']);
});


test('history metadata keeps safe option descriptions and input hints in the live question', async t => {
  const history = new HistoryReader();
  history.connect = async()=>{};
  history.request = async()=>({data:[{id:'turn',status:'inProgress',items:[
    {id:'q',type:'agentMessage',delivery:'async',questions:[{title:'Pick one',isOther:false,
      placeholder:'Enter choice',header:'Choose',options:['A',{invalid:'PRIVATE'},{label:'B',description:'Second',url:'PRIVATE'}]}]},
  ]}]});
  const {view,read,refresh} = await native(t,{turns:history.turns.bind(history)});
  view.turns[0].items = [{id:'q',type:'agentMessage',text:'Live text differs'}];
  await refresh();
  const row = read(), question = row.questions[0].questions[0];
  assert.deepEqual(row.turns[0].timeline[0].questions[0].options,['A','B']);
  assert.deepEqual(question.options,[{label:'A',description:''},{label:'B',description:'Second'}]);
  assert.equal(question.isOther,false);
  assert.equal(question.placeholder,'Enter choice');
  assert.equal(JSON.stringify(row).includes('PRIVATE'),false);
  view.turns[0].status='completed';
  await refresh();
  assert.deepEqual(read().questions,[]);
});

test('only a confirmed failure allows a manual retry, an unknown send outcome stays locked', async t => {
  const {view,read,refresh,client,bridge} = await native(t);
  view.turns[0].items = [{id:'q',type:'agentMessage',text:'Choose',questions:[{title:'Which?'}]}];
  await refresh();
  const question = read().questions[0].questions[0];
  const command = {op:'answer',turnId:'turn',requestId:'q',answers:{[question.id]:{answers:['A']}}};
  const readThread = client.call;
  client.call = (method, ...args) => method === 'read_thread' ? readThread(method, ...args)
    : DesktopNativeClient.prototype.call.call(client,method,...args);
  let attempts = 0;
  client.request = async()=>{
    attempts++;
    if (attempts === 1) return {success:false,contentItems:[{type:'inputText',text:'Rejected'}]};
    throw Error('Timeout');
  };
  await assert.rejects(bridge.command('chat',command),/Rejected/);
  assert.equal(read().questions[0].submitting,false);
  await assert.rejects(bridge.command('chat',command),/Timeout/);
  assert.equal(read().questions[0].submitting,true);
  await assert.rejects(bridge.command('chat',command),/已提交/);
  assert.equal(attempts,2);
});

const envelope = rows => '<send_user_message_question_reply>\n'+JSON.stringify(rows)+'\n</send_user_message_question_reply>';
function delegated(text, thread='chat') {
  const escaped = text.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;');
  return {type:'functionCallOutput', status:'completed', namespace:'codex_app', name:'send_message_to_thread',
    output:{text:'<codex_delegation><source_thread_id>'+thread+'</source_thread_id><input>'+escaped+'</input></codex_delegation>'}};
}

function echoFixture() {
  const item = 'call_1234567890', questions = [{title:'Which?',options:['One','Two']}];
  const question = {type:'agentMessage',id:item,questions};
  const turn = {turnId:'turn',status:'inProgress',items:[question]};
  const state = {id:'chat',turns:[turn]};
  const reply = {questionItemId:pendingQuestions(state)[0].questions[0].id,question:'Which?',answer:'Two'};
  const text = envelope([reply]);
  const entry = {id:'chat',ready:true,store:{state}};
  const receipt = {turnId:turn.turnId,item,text,questions,until:Date.now()+20000};
  return {entry,turn,state,question,reply,text,receipt};
}

test('only an accepted reply after the matching question removes it from the phone', () => {
  const {state,question,reply,turn,text} = echoFixture();
  const user = {type:'userMessage',content:[{type:'text',text}]};
  const steering = {type:'steeringUserMessage',input:user.content};
  assert.deepEqual(turnTimeline([{...user,status:'failed'}, {...steering,status:'pending'}],'chat'),[]);
  for (const item of [{...user,status:'failed'},{...steering,status:'pending'},steering,
    {...delegated(text),status:'failed'},{...delegated(text),status:'inProgress'},{...delegated(text),success:false},
    {...user,threadId:'other'},{...user,turnId:'other'}, delegated(text,'other'),
    delegated(envelope([{...reply,question:'Other?'}])),delegated(envelope([{...reply,answer:'  '}])),
    delegated(envelope([reply,reply])), delegated(envelope([reply,{}]))]) {
    turn.items = [question,item];
    assert.equal(pendingQuestions(state).length,1);
  }
  turn.items = [user,question];
  assert.equal(pendingQuestions(state).length,1);
  turn.items = [question,{...steering,status:'accepted'}];
  assert.deepEqual(pendingQuestions(state),[]);
});

test('failed delegations stay redacted and the 16k prompt limit applies after a single XML decode', () => {
  const valid = '&lt;'+ '&'.repeat(3500);
  const item = delegated(valid);
  assert.ok(item.output.text.length > 16000 && item.output.text.length < 20000);
  assert.equal(turnTimeline([item],'chat')[0].text,valid);
  for (const bad of [{...item,status:'failed'},{...item,status:'inProgress'},delegated('a'.repeat(16001)),
    {...item,output:{...item.output,truncated:true}}]) {
    const [row] = turnTimeline([bad],'chat');
    assert.equal(row.type,'tool');
    assert.equal(row.output,'');
    assert.equal(row.input,'');
  }
});

test('a turn completed between polls can still confirm the exact submitted fields in a reformatted receipt', async () => {
  const {entry,turn,reply,receipt,text} = echoFixture();
  const dismissals = [], dismiss = details=>dismissals.push(details);
  trackAnswerEcho(entry,receipt);
  const unrelated = [
    delegated(text,'other'), {...delegated(text),turnId:'other'}, {...delegated(text),status:'failed'},
    delegated(envelope([{...reply,answer:'One'}])),delegated(envelope([{...reply,extra:'unexpected'}])),
    delegated(envelope([{...reply,questionItemId:JSON.stringify(['request_user_input_async','other',0])}])),
  ];
  turn.items.push(...unrelated);
  checkAnswerEcho(entry,turn,dismiss);
  assert.equal(dismissals.length,0);
  const reordered = {answer:reply.answer,question:reply.question,questionItemId:reply.questionItemId};
  turn.items.push(delegated(envelope([reordered]).replace('[{','[ \n  {')));
  turn.status = 'completed';
  checkAnswerEcho(entry,null,dismiss);
  checkAnswerEcho(entry,turn,dismiss);
  await Promise.resolve();
  assert.deepEqual(dismissals,[{thread:entry.id,item:receipt.item,questions:receipt.questions}]);
  assert.equal(entry.answerEcho,undefined);
});

test('multiple question cards require separate receipts, with no partial, secret, or mismatched dismissals', async () => {
  const {entry,turn,question,reply,receipt,text} = echoFixture();
  const other = 'call_other12345';
  turn.items.push({...question,id:other});
  const second = {...receipt,item:other,text:envelope([{...reply,
    questionItemId:JSON.stringify(['request_user_input_async',other,0])}])};
  const calls = [], dismiss = details=>calls.push(details.item);
  trackAnswerEcho(entry,{...receipt,thread:'other'});
  trackAnswerEcho(entry,{...receipt,questions:[{...receipt.questions[0],isSecret:true}]});
  trackAnswerEcho(entry,{...receipt,item:other});
  trackAnswerEcho(entry,{...receipt,questions:[...receipt.questions,...receipt.questions]});
  assert.equal(entry.answerEcho,undefined);
  trackAnswerEcho(entry,receipt);
  trackAnswerEcho(entry,second);
  turn.items.push(delegated(second.text));
  checkAnswerEcho(entry,turn,dismiss);
  await Promise.resolve();
  assert.deepEqual(calls,[other]);
  turn.items.push(delegated(text));
  checkAnswerEcho(entry,turn,dismiss);
  await Promise.resolve();
  assert.deepEqual(calls,[other,receipt.item]);
  assert.equal(entry.answerEcho,undefined);
});

test('a transient hidden window retries only the dismissal and suppresses retries after an uncertain result', async t => {
  t.mock.timers.enable({apis:['setTimeout','Date']});
  for (const terminal of ['dismissed','no-match','unknown','unchanged','unavailable']) {
    const {entry,turn,receipt,text} = echoFixture();
    trackAnswerEcho(entry,receipt);
    turn.items.push(delegated(text));
    let calls = 0;
    const dismiss = ()=>++calls === 1 ? 'hidden' : terminal;
    checkAnswerEcho(entry,turn,dismiss);
    await Promise.resolve();
    checkAnswerEcho(entry,turn,dismiss);
    assert.equal(calls,1);
    t.mock.timers.tick(500);
    await Promise.resolve();
    t.mock.timers.tick(20000);
    assert.equal(calls,2);
    assert.equal(entry.answerEcho,undefined);
  }
});

test('a confirmed phone reply can close its card after the Mac returns to the same chat', async t => {
  t.mock.timers.enable({apis:['setTimeout','Date']});
  const {entry,turn,receipt,text} = echoFixture();
  const started = Date.now();
  trackAnswerEcho(entry,{...receipt,title:'Only this chat',until:started+90000});
  turn.items.push(delegated(text));
  const calls = [];
  checkAnswerEcho(entry,turn,form=>{
    calls.push(form);
    if(Date.now()-started<20000)return 'hidden';
    if(Date.now()-started<45000)return 'changed-window';
    return 'dismissed';
  });
  for(let i=0;i<180;i++){await Promise.resolve();t.mock.timers.tick(500);}
  assert.equal(calls.length,9);
  assert.ok(calls.every(c=>c.title==='Only this chat' && c.item===receipt.item && !('answer' in c)));
  assert.equal(entry.answerEcho,undefined);
});

test('a disappeared card, canonical reply, disconnect, or new turn cancels a scheduled dismissal', async t => {
  t.mock.timers.enable({apis:['setTimeout','Date']});
  for (const mode of ['gone','accepted','disconnect','new-turn','other-thread']) {
    const {entry,turn,state,receipt,text} = echoFixture();
    trackAnswerEcho(entry,receipt);
    turn.items.push(delegated(text));
    let calls = 0;
    checkAnswerEcho(entry,turn,()=>{calls++;return 'changed-window';});
    await Promise.resolve();
    if (mode === 'gone') turn.items.shift();
    if (mode === 'accepted') turn.items.push({type:'userMessage',content:[{type:'text',text}]});
    if (mode === 'disconnect') clearAnswerEcho(entry);
    if (mode === 'new-turn') state.turns.push({turnId:'new',items:turn.items});
    if (mode === 'other-thread') state.id = 'other';
    t.mock.timers.tick(500);
    await Promise.resolve();
    assert.equal(calls,1);
    assert.equal(entry.answerEcho,undefined);
  }
  const {entry,receipt} = echoFixture();
  trackAnswerEcho(entry,receipt);
  t.mock.timers.tick(20000);
  assert.equal(entry.answerEcho,undefined);
});

async function desktopQuestion(t, result) {
  const fixture = await native(t);
  const {view,bridge,refresh} = fixture;
  const {question,reply,text} = echoFixture();
  view.thread.title = 'Fixture';
  view.turns[0].items = [question];
  const forms = [], dismissals = [];
  bridge.submitForm = async details=>{forms.push(details);return result;};
  bridge.dismissForm = details=>dismissals.push(details);
  await refresh();
  const submit = (answer=reply.answer)=>bridge.command('chat',{op:'answer',turnId:'turn',requestId:question.id,
    answers:{[reply.questionItemId]:{answers:[answer]}}});
  const accept = ()=>view.turns[0].items.push({type:'userMessage',id:'canonical',content:[{type:'text',text}]});
  return {...fixture,forms,dismissals,submit,accept,question,text};
}

test('a native form submission is confirmed by a desktop user message without delegation or dismissal', async t => {
  const {forms,dismissals,submit,accept,refresh,read,sent,question,text} = await desktopQuestion(t,'submitted');
  assert.equal((await submit()).delivery,'desktop-form');
  // Finish the read initiated by the click before simulating the next poll.
  await refresh();
  assert.deepEqual(forms,[{thread:'chat',item:question.id,title:'Fixture',questions:question.questions,answer:'Two'}]);
  assert.equal(read().questions[0].submitting,true);
  accept();
  await refresh();
  assert.deepEqual(read().questions,[]);
  assert.deepEqual(read().turns[0].timeline.filter(row=>row.type==='user').map(row=>row.text),[text]);
  assert.deepEqual(sent,[]);
  assert.deepEqual(dismissals,[]);
});

test('an uncertain desktop press never falls back or retries with another operation ID', async t => {
  const {submit,forms,read,sent,dismissals} = await desktopQuestion(t,'unknown');
  await assert.rejects(submit(),/未确认/);
  assert.equal(read().questions[0].submitting,true);
  await assert.rejects(submit(),/已提交/);
  assert.equal(forms.length,1);
  assert.deepEqual(sent,[]);
  assert.deepEqual(dismissals,[]);
});

test('a desktop answer received during form lookup cancels fallback', async t => {
  const {bridge,accept,submit,read,sent} = await desktopQuestion(t,'unavailable');
  bridge.submitForm = async ()=>{accept(); return 'unavailable';};
  await assert.rejects(submit(),{notDelivered:true,message:/已处理|已变化/});
  assert.deepEqual(read().questions,[]);
  assert.deepEqual(sent,[]);
});

test('native steering refuses an upload whose turn changed before the next scheduled poll', async t => {
  const {view,bridge,sent,refresh} = await native(t);
  const steer = turnId=>bridge.command('chat',{op:'steer',text:'extra',turnId});
  await assert.rejects(steer(),{notDelivered:true,message:/更新手机/});
  view.turns[0].id='B';
  await assert.rejects(steer('turn'),{notDelivered:true,message:/任务已变化/});
  await refresh();
  await assert.rejects(steer('turn'),{notDelivered:true,message:/任务已变化/});
  assert.deepEqual(sent,[]);
  assert.equal((await steer('B')).accepted,true);
  assert.equal(sent.length,1);
});

test('unavailable desktop form and a failed pre-send read unlock the answer without replay', async t => {
  const {submit,client,sent,read,forms} = await desktopQuestion(t,'unavailable');
  const load = client.loadHistory.bind(client);
  let reads=0;
  client.loadHistory = async id=>{
    if (++reads===2) throw Error('read failed before fallback');
    return load(id);
  };
  await assert.rejects(submit(),{message:/read failed/,notDelivered:true});
  assert.equal(sent.length,0);
  assert.equal(forms.length,1);
  assert.equal(read().questions[0].submitting,false);
  assert.equal((await submit()).delivery,'delegation');
  assert.equal(sent.length,1);
});

test('a changed turn at the final native answer check cannot receive the old reply', async t => {
  const {client,view,submit,sent,read} = await desktopQuestion(t,'unavailable');
  const load=client.loadHistory.bind(client);
  let reads=0;
  client.loadHistory = async id=>{
    await load(id);
    if (++reads===2) view.turns[0].id='different-turn';
  };
  await assert.rejects(submit(),{notDelivered:true,message:/任务已变化/});
  assert.deepEqual(sent,[]);
  assert.equal(read().questions[0].submitting,false);
});

test('an unavailable form delegates once after rechecking, then dismisses the completed turn on its echo', async t => {
  const {submit,forms,sent,view,refresh,dismissals,text,question} = await desktopQuestion(t,'unavailable');
  assert.equal((await submit()).delivery,'delegation');
  assert.equal(forms.length,1);
  assert.deepEqual(sent,[{threadId:'chat',hostId:'local',prompt:text}]);
  assert.deepEqual(dismissals,[]);
  view.turns[0].items.push(delegated(text));
  view.turns[0].status = 'completed';
  await refresh();
  assert.deepEqual(dismissals,[{thread:'chat',item:question.id,title:'Fixture',questions:question.questions}]);
  assert.equal(sent.length,1);
});

test('a fallback beyond the escaped read_thread limit is refused before delivery and a shorter answer can retry', async t => {
  const {submit,read,sent} = await desktopQuestion(t,'unavailable');
  await assert.rejects(submit('&'.repeat(4100)),/转义后过长/);
  assert.equal(read().questions[0].submitting,false);
  assert.deepEqual(sent,[]);
  await submit();
  assert.equal(sent.length,1);
});
