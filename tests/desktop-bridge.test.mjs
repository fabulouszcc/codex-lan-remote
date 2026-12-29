import test from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { DesktopBridge } from '../server/desktop-bridge.mjs';
import { DesktopNativeClient } from '../server/desktop-native.mjs';
import {pendingQuestions} from '../server/user-questions.mjs';

class Client extends EventEmitter {
  initialized = true;
  historyRequests = [];
  enabled = [];
  async connect() {}
  close() {}
  enableThreadControl(id) { this.enabled.push(id); }
  async discoverOwner(id) { if (id === 'closed') throw Error('No owner'); return 'owner'; }
  async followThread(id) {
    this.emit('threadState', { conversationId: id, change: { type: 'snapshot', revision: 1, conversationState: { turns: [{ turnId: 'saved-turn', status: 'completed', items: [] }], requests: [] } } });
  }
  async loadHistory(id) { this.historyRequests.push(id); }
}
const stored = [{ id: 'saved-turn', status: 'completed', input: 'old question', agentMessages: ['old answer'], toolResults: [] }];

test('an old inProgress flag cannot keep a finished chat busy or expose stale approvals and questions',async t=>{
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());await bridge.connect();
  const state={turns:[{turnId:'old',status:'inProgress',items:[{type:'agentMessage',id:'q',questions:[{title:'Old?'}]}]},{turnId:'latest',status:'completed',items:[]}],requests:[{id:3,method:'item/commandExecution/requestApproval',params:{turnId:'old'}},{id:4,method:'tool/requestUserInput',params:{turnId:'old',questions:[]}}]};
  client.emit('threadState',{conversationId:'active',change:{type:'snapshot',revision:2,conversationState:state}});
  const row=bridge.snapshot()[0];assert.equal(row.activeTurnId,'');assert.equal(row.activity,undefined);assert.deepEqual(row.approvals,[]);assert.deepEqual(row.questions,[]);
  let started=false;client.startTurn=async()=>{started=true;};await bridge.command('active',{op:'start',text:'next'});assert.equal(started,true);await assert.rejects(bridge.command('active',{op:'interrupt',turnId:'old'}),/变化/);
  state.turns[1].status='inProgress';client.emit('threadState',{conversationId:'active',change:{type:'snapshot',revision:3,conversationState:state}});assert.equal(bridge.snapshot()[0].activeTurnId,'latest');assert.ok(bridge.snapshot()[0].activity);
});

test('native FIFO preserves desktop queued messages and removal targets the live owner',async t=>{
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());let queue=[{id:'desktop',prompt:'first',submission:{status:'queued'}}],removed;
  bridge.historyReader.queuedMessages=async()=>structuredClone(queue);
  client.setQueuedFollowUps=async(id,messages,options)=>{assert.equal(id,'active');assert.equal(options.ownerId,'owner');queue=messages;client.emit('queuedMessages',{conversationId:id,messages});};
  client.removeQueuedMessage=async(...args)=>{removed=args;};await bridge.connect();
  await Promise.all([bridge.command('active',{op:'queue',text:'second'}),bridge.command('active',{op:'queue',text:'third'})]);
  assert.deepEqual(queue.map(row=>row.prompt),['first','second','third']);assert.equal(queue[1].submissionIntent,'queue');
  assert.deepEqual(bridge.snapshot()[0].queuedMessages.map(row=>row.text),['first','second','third']);
  await bridge.command('active',{op:'queue-remove',messageId:'desktop'});assert.deepEqual(removed,['active','desktop','owner']);await assert.rejects(bridge.command('active',{op:'queue-remove',messageId:'unknown'}),/变化/);
});

test('new chat uses an authorized project directory without starting a task',async t=>{
  let created,shown;const {bridge}=fixture([],{allowSelectedChats:true,chatCreator:{create:async options=>{created=options;return{id:'new-chat',name:options.name};},show:async id=>{shown=id;}}});t.after(()=>bridge.close());
  bridge.historyReader.threadDirectories=new Map([['active','test-project']]);await bridge.connect();
  await assert.rejects(bridge.createThread({baseThreadId:'unknown',name:'new'}),/项目/);
  const result=await bridge.createThread({baseThreadId:'active',name:'phone chat'});assert.equal(created.cwd,'test-project');assert.equal(shown,'new-chat');assert.equal(result.id,'new-chat');assert.equal(bridge.snapshot().find(row=>row.id==='new-chat').ready,true);
});

test('background history sync neither follows nor enables control for unopened chats',async t=>{
  const {bridge,client}=fixture([]);t.after(()=>bridge.close());await bridge.connect();
  const history=await bridge.history('other');assert.equal(history.ready,false);assert.equal(history.historyReady,true);assert.equal(history.writable,false);assert.equal(history.turns[0].input,'old question');
  assert.equal(bridge.entries.size,0);assert.deepEqual(client.enabled,[]);assert.deepEqual(client.historyRequests,[]);await assert.rejects(bridge.history('unknown'),/列表/);
});

test('explicit gateway allowlist limits catalog, history, selection and control to the same chats', async t => {
  const reads = [], sent = [];
  let listings = 0;
  const reader = {
    async list() {
      listings++;
      return [{id: 'active', name: 'Desktop title'}, {id: 'other', name: 'Unrelated title'}];
    },
    async turns(id) { reads.push(id); return structuredClone(stored); },
    close() {},
  };
  const allowed = [{id: 'active', name: 'Authorized chat'}];
  const {bridge, client} = fixture(allowed, {
    allowSelectedChats: false, historyReader: reader, backgroundHistoryReader: reader,
    chatCreator: { create() { assert.fail('creation is outside the configured scope'); } },
  });
  t.after(() => bridge.close());
  client.startTurn = async id => { sent.push(id); };
  assert.deepEqual(await bridge.catalog(), allowed);
  await bridge.connect();
  for (const id of ['other', 'missing']) {
    await assert.rejects(bridge.history(id), /可同步列表/);
    await assert.rejects(bridge.openThread(id), {code: 'THREAD_NOT_FOUND'});
    await assert.rejects(bridge.command(id, {op: 'start', text: 'blocked'}));
    await assert.rejects(bridge.modelOptions(id));
    assert.equal(bridge.fileRoot(id), undefined);
  }
  await assert.rejects(bridge.createThread({baseThreadId:'active'}), /允许手机/);
  await bridge.openThread('active');
  assert.equal((await bridge.history('active')).turns[0].input, 'old question');
  await bridge.command('active', {op: 'start', text: 'authorized'});
  assert.deepEqual(sent, ['active']);
  assert.deepEqual(await bridge.catalog(), allowed);
  assert.deepEqual(bridge.snapshot().map(row => row.id), ['active']);
  assert.equal(listings, 0);
  assert.deepEqual([...new Set(reads)], ['active']);
  assert.deepEqual([...new Set(client.historyRequests)], ['active']);
  assert.deepEqual(client.enabled, []);
});

test('empty or missing gateway permission never opens an unrestricted catalog', async t => {
  for (const value of [false, undefined, 'true']) {
    const {bridge} = fixture([], {allowSelectedChats: value});
    t.after(() => bridge.close());
    assert.deepEqual(await bridge.catalog(), []);
    await assert.rejects(bridge.history('other'), /可同步列表/);
    await assert.rejects(bridge.openThread('other'), {code: 'THREAD_NOT_FOUND'});
  }
});

test('desktop-completed input and requests from older turns never leave pending reply cards',()=>{
  const request={id:8,method:'tool/requestUserInput',params:{turnId:'active',questions:[{id:'answer',question:'Choose'}]}};
  const state={turns:[{turnId:'old',status:'inProgress',items:[{type:'agentMessage',id:'old-question',questions:[{title:'Historical'}]}]},{turnId:'active',status:'inProgress',items:[{type:'userInputResponse',requestId:8,completed:true}]}],requests:[request]};
  assert.deepEqual(pendingQuestions(state),[]);
  state.turns[1].items=[];assert.equal(pendingQuestions(state).length,1);
  request.params.turnId='old';assert.deepEqual(pendingQuestions(state),[]);
  state.turns.forEach(turn=>turn.status='interrupted');assert.deepEqual(pendingQuestions(state),[]);
});

test('one chat revision gap repairs only that subscription while another chat stays writable', async t => {
  const {bridge,client}=fixture([{id:'busy'},{id:'idle'}]);t.after(()=>bridge.close());await bridge.connect();
  let reconnects=0,started;client.connect=async()=>{reconnects++;};client.startTurn=async(id,text)=>{started={id,text};};
  client.emit('threadState',{conversationId:'busy',change:{type:'patches',baseRevision:999,revision:1000,patches:[]}});
  assert.equal(bridge.snapshot().find(row=>row.id==='idle').ready,true);
  await bridge.command('idle',{op:'start',text:'independent task'});assert.deepEqual(started,{id:'idle',text:'independent task'});
  await new Promise(resolve=>setTimeout(resolve,20));assert.equal(reconnects,0);assert.equal(bridge.snapshot().find(row=>row.id==='busy').ready,true);
});

test('native repair republishes an identical snapshot and backs off after a second rejection', async t => {
  t.mock.timers.enable({apis:['setTimeout', 'setInterval']});
  const client = new DesktopNativeClient({idlePollMs: 60000});
  client.connect = async () => { client.initialized = true; client.capabilities.start = true; };
  client.read = async id => ({thread: {id, status: {type: 'idle'}}, turns: []});
  const {bridge} = fixture([{id:'active'}, {id:'other'}], {clientFactory: () => client});
  t.after(() => bridge.close());
  const store = bridge.entries.get('active').store;
  const apply = store.apply.bind(store);
  let deliveries = 0;
  store.apply = change => {
    if (++deliveries <= 2) throw Error('snapshot rejected');
    return apply(change);
  };
  await bridge.connect();
  const other = client.subscriptions.get('other');
  const tick = async ms => {
    t.mock.timers.tick(ms);
    await new Promise(resolve => setImmediate(resolve));
  };
  assert.equal(deliveries, 1);
  assert.equal(bridge.snapshot()[0].historyReady, true);
  assert.equal(bridge.snapshot()[0].ready, false);
  await tick(250);
  assert.equal(deliveries, 2);
  await tick(1000);
  assert.equal(deliveries, 2);
  assert.equal(bridge.snapshot()[0].writable, false);
  await tick(8750);
  assert.equal(deliveries, 3);
  assert.equal(bridge.snapshot()[0].ready, true);
  assert.equal(bridge.snapshot()[0].writable, true);
  assert.equal(client.subscriptions.get('other'), other);
});

test('slow model discovery does not delay fetching the live complete history', async t => {
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());let release;
  client.readModelSettings=()=>new Promise(resolve=>{release=resolve;});
  const connecting=bridge.connect();await new Promise(resolve=>setTimeout(resolve,10));
  assert.deepEqual(client.historyRequests,['active']);assert.equal(bridge.snapshot()[0].ready,true);release({});await connecting;
});
test('late hydration with a different history window retains canonical live order before trimming',async t=>{
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());await bridge.connect();
  const turns=Array.from({length:51},(_,i)=>({turnId:'turn-'+i,status:'completed',items:[{type:'userMessage',id:'u'+i,content:[{type:'text',text:'message-'+i}]}]}));
  bridge.entries.get('active').history=turns.slice(1).map(t=>({id:t.turnId,input:'persisted',timeline:[]}));
  client.emit('threadState',{conversationId:'active',change:{type:'snapshot',revision:2,conversationState:{turns,requests:[]}}});
  const rows=bridge.snapshot()[0].turns;
  assert.deepEqual(rows.map(r=>r.id),turns.slice(1).map(r=>r.turnId));assert.equal(rows.at(-1).input,'message-50');
});
test('questions route native responses and async replies to the live owner, rejecting stale and repeated answers',async t=>{
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());await bridge.connect();
  const state={turns:[{turnId:'turn',status:'inProgress',items:[{type:'agentMessage',id:'call',questions:[{title:'Choose?',options:['One','Two']}]}]}],requests:[{id:8,method:'tool/requestUserInput',params:{turnId:'turn',questions:[{id:'native',question:'Native?',options:[{label:'Yes',description:'Confirm'}]}]}}]};
  client.emit('threadState',{conversationId:'active',change:{type:'snapshot',revision:2,conversationState:state}});
  const pending=bridge.snapshot()[0].questions;assert.equal(pending.length,2);
  let native,asyncReply;client.replyUserInput=async(...args)=>{native=args;};client.steerTurn=async(...args)=>{asyncReply=args;};
  const answer={op:'answer',requestId:8,turnId:'turn',answers:{native:{answers:['Yes']}}};
  await assert.rejects(bridge.command('active',{...answer,turnId:'old'}),/已处理|变化/);
  await assert.rejects(bridge.command('active',{...answer,answers:{native:{answers:['arbitrary']}}}),/可选项/);
  await bridge.command('active',answer);assert.deepEqual(native,['active',8,{native:{answers:['Yes']}},'owner']);
  await assert.rejects(bridge.command('active',answer),/已提交/);
  const id=pending.find(q=>q.kind==='async').questions[0].id;
  await bridge.command('active',{op:'answer',requestId:'call',turnId:'turn',answers:{[id]:{answers:['Custom text']}}});
  const text=asyncReply[1];assert.ok(text.startsWith('<send_user_message_question_reply>'));
  const replies=JSON.parse(text.slice(34,-35));assert.deepEqual(replies,[{questionItemId:id,question:'Choose?',answer:'Custom text'}]);
  state.turns[0].items.push({type:'steeringUserMessage',status:'accepted',input:[{type:'text',text}]});
  client.emit('threadState',{conversationId:'active',change:{type:'snapshot',revision:3,conversationState:state}});
  assert.equal(bridge.snapshot()[0].questions.filter(q=>q.kind==='async').length,0);
  client.emit('disconnected');assert.deepEqual(bridge.snapshot()[0].questions,[]);
});
test('model selection validates the real catalog, rejects read-only chats, and requires confirmed settings',async t=>{
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());await bridge.connect();
  let settings={model:'one',reasoningEffort:'low'},calls=0;
  bridge.historyReader.models=async()=>[{model:'one',efforts:['low']},{model:'two',efforts:['high']}];
  client.readModelSettings=async()=>settings;client.updateModelSettings=async(id,model,effort)=>{calls++;settings={model,reasoningEffort:effort};return {applied:true};};
  await assert.rejects(bridge.command('active',{op:'model',model:'invented',effort:'high'}),/可用列表/);
  await assert.rejects(bridge.command('active',{op:'model',model:'two',effort:'ultra'}),/可用列表/);assert.equal(calls,0);
  await bridge.command('active',{op:'model',model:'two',effort:'high'});assert.equal(bridge.snapshot()[0].model,'two');
  bridge.entries.get('active').writable=false;await assert.rejects(bridge.command('active',{op:'model',model:'one',effort:'low'}),/只|读取/);assert.equal(calls,1);
});
test('speed must exist in the model catalog and be confirmed by live thread state',async t=>{
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());await bridge.connect();
  bridge.historyReader.models=async()=>[{model:'one',efforts:['high'],serviceTiers:[{id:'priority'}]}];
  client.readModelSettings=async()=>({model:'one',reasoningEffort:'high'});
  client.updateModelSettings=async(id,model,effort,{serviceTier})=>{client.emit('threadState',{conversationId:id,change:{type:'snapshot',revision:2,conversationState:{turns:[],requests:[],latestThreadSettings:{serviceTier}}}});return {applied:true};};
  await assert.rejects(bridge.command('active',{op:'model',model:'one',effort:'high',serviceTier:'invented'}),/速度/);
  await bridge.command('active',{op:'model',model:'one',effort:'high',serviceTier:'priority'});
  assert.equal(bridge.snapshot()[0].serviceTier,'priority');assert.equal((await bridge.modelOptions('active')).current.serviceTier,'priority');
});
function fixture(threads, options = {}) {
  const client = new Client();
  const historyReader = { list: async () => [{ id: 'active', name: 'active' }, { id: 'other', name: 'other' }], turns: async () => structuredClone(stored), close() {} };
  const bridge = new DesktopBridge(threads, { clientFactory: () => client, historyReader, ...options });
  return { client, bridge };
}
test('legacy steering rejects missing or stale targets and rechecks the owner after a read', async t => {
  const {bridge,client} = fixture([{id:'active'}]);
  t.after(()=>bridge.close());
  await bridge.connect();
  let revision = 1;
  const show = (turnId,status='inProgress') => client.emit('threadState',{conversationId:'active',
    change:{type:'snapshot',revision:++revision,conversationState:{turns:[{turnId,status,items:[]}]}}});
  const sent = [];
  client.steerTurn = async (id,text,options)=>sent.push({id,text,options});
  const send = turnId => bridge.command('active',{op:'steer',text:'extra',turnId});
  show('A');
  await assert.rejects(send(undefined),{notDelivered:true,message:/更新手机/});
  show('B');
  await assert.rejects(send('A'),{notDelivered:true,message:/任务已变化/});
  client.loadHistory = async (thread,owner)=>{
    assert.equal(thread,'active');
    assert.equal(owner,'owner');
    show('C');
  };
  await assert.rejects(send('B'),{notDelivered:true,message:/任务已变化/});
  client.loadHistory = async ()=>show('C','completed');
  await assert.rejects(send('C'),{notDelivered:true,message:/任务已变化/});
  assert.deepEqual(sent,[]);
  show('D');
  client.loadHistory = async ()=>{};
  assert.equal((await send('D')).accepted,true);
  assert.equal(sent.length,1);
  assert.equal(sent[0].options.expectedTurnId,'D');
});

test('start marks preflight failures as unsent but leaves ambiguous writes unconfirmed', async t => {
  const {bridge,client} = fixture([{id:'active'}]);
  t.after(()=>bridge.close());
  const start = extra => bridge.command('active',{op:'start',text:'next',...extra});
  await assert.rejects(start(),{notDelivered:true,message:/尚未就绪/});
  client.connectionMode = 'native';
  await bridge.connect();
  bridge.historyReader.models = async ()=>{throw Error('catalog offline');};
  await assert.rejects(start({model:'demo',effort:'high'}),{notDelivered:true,message:/catalog offline/});
  client.startTurn = async (id,text,options)=>{
    assert.equal(options.expectIdle,true);
    throw Error('lost receipt');
  };
  await assert.rejects(start(),error=>error.message==='lost receipt' && error.notDelivered!==true);
});

test('offline history replaces a partial native turn and survives the first reconnect snapshot', async t => {
  const {bridge,client} = fixture([{id:'active'}]);
  t.after(()=>bridge.close());
  client.connectionMode='native';
  const show = (turnId,items) => client.emit('threadState',{conversationId:'active',change:{
    type:'snapshot',revision:1,conversationState:{turns:[{turnId,status:'inProgress',items}]}}});
  client.followThread = async ()=>show('A',[
    {type:'userMessage',id:'prompt',content:[{type:'text',text:'local prompt'}]},
    {type:'commandExecution',id:'tool',status:'inProgress',command:'check'},
    {type:'agentMessage',id:'reply',text:'partial'}
  ]);
  await bridge.connect();
  client.emit('disconnected');
  const final = {id:'A',status:'completed',agentMessages:['full reply'],completedAtMs:1234,
    timeline:[{id:'tool',type:'tool',toolType:'commandExecution',status:'completed',output:'ok'},
      {id:'reply',type:'message',text:'full reply'}],
    toolResults:[{id:'tool',type:'commandExecution',status:'completed',exitCode:0}]};
  bridge.historyReader.turns = async ()=>[...stored,final,{id:'B',status:'completed',input:'next'}];
  await bridge.loadPersisted(bridge.entries.get('active'),true);
  const [offline] = bridge.snapshot();
  assert.equal(offline.historyReady,true);
  assert.equal(offline.ready,false);
  assert.equal(offline.writable,false);
  assert.equal(offline.activeTurnId,'');
  assert.equal(offline.activity,undefined);
  assert.deepEqual(offline.turns.map(t=>t.id),['saved-turn','A','B']);
  const turn = offline.turns[1];
  assert.equal(turn.status,'completed');
  assert.equal(turn.completedAtMs,1234);
  assert.equal(turn.input,'local prompt');
  assert.deepEqual(turn.agentMessages,['full reply']);
  assert.deepEqual(turn.timeline.map(row=>row.id),['prompt','tool','reply']);
  assert.deepEqual(turn.toolResults,final.toolResults);
  assert.equal(turn.timeline[1].output,'ok');
  await assert.rejects(bridge.command('active',{op:'steer',turnId:'A',text:'ignore'}),{notDelivered:true});
  client.followThread = async ()=>show('C',[{id:'latest',type:'agentMessage',text:'new live'}]);
  await bridge.connect();
  const [online] = bridge.snapshot();
  assert.equal(online.writable,true);
  assert.equal(online.activeTurnId,'C');
  assert.deepEqual(online.turns.map(t=>t.id),['saved-turn','A','B','C']);
  assert.deepEqual(online.turns[1].agentMessages,['full reply']);
  assert.equal(online.turns[1].status,'completed');
  assert.deepEqual(online.turns[3].agentMessages,['new live']);
});

test('initial subscription loads history without sending a model message and retains text over thin snapshots', async t => {
  const { bridge, client } = fixture([{ id: 'active' }]); t.after(() => bridge.close());
  await bridge.connect(); const snapshot = bridge.snapshot()[0];
  assert.deepEqual(client.historyRequests, ['active']);
  assert.equal(snapshot.turns[0].input, 'old question'); assert.deepEqual(snapshot.turns[0].agentMessages, ['old answer']);
  assert.equal(snapshot.ready, true); assert.equal(snapshot.historyReady, true);
  client.emit('disconnected');
  assert.equal(bridge.snapshot()[0].ready, false); assert.equal(bridge.snapshot()[0].turns[0].input, 'old question');
});
test('one unloaded chat does not prevent other desktop chats from syncing', async t => {
  const { bridge, client } = fixture([{ id: 'closed' }, { id: 'active' }]); t.after(() => bridge.close());
  await bridge.connect();
  assert.equal(bridge.snapshot().find(row => row.id === 'closed').ready, false);
  assert.equal(bridge.snapshot().find(row => row.id === 'closed').turns.length, 1);
  assert.equal(bridge.snapshot().find(row => row.id === 'active').ready, true);
  assert.deepEqual(client.historyRequests, ['active']);
});
test('mobile selection is validated against local catalog and is read-only unless explicitly configured', async t => {
  const { bridge, client } = fixture([{ id: 'active' }]); t.after(() => bridge.close());
  await bridge.connect(); await assert.rejects(bridge.openThread('unknown'), /列表/);
  await bridge.openThread('other');
  assert.equal(bridge.entries.get('other').writable, false); assert.deepEqual(client.enabled, []);
  const controlled = fixture([{ id: 'active' }], { allowSelectedChats: true }); t.after(() => controlled.bridge.close());
  await controlled.bridge.connect(); await controlled.bridge.openThread('other');
  assert.equal(controlled.bridge.entries.get('other').writable, true); assert.deepEqual(controlled.client.enabled, ['other']);
});
test('a legacy read-only catalog retains explicitly configured chats', async t => {
  const pinned = { id: 'configured', name: 'Local label' };
  const {bridge} = fixture([pinned]);
  t.after(() => bridge.close());
  await bridge.connect();
  await bridge.openThread('other');
  bridge.historyReader.list = async () => [{id: 'other', name: 'Renamed'}];
  bridge.catalogAt = 0;
  assert.deepEqual(await bridge.catalog(), [{id: 'other', name: 'Renamed'}, pinned]);
  assert.equal(bridge.snapshot().find(row => row.id === 'other').name, 'Renamed');
  assert.equal(bridge.canSend('other'), false);
  bridge.historyReader.list = async () => [];
  bridge.catalogAt = 0;
  assert.deepEqual(await bridge.catalog(),[pinned]);
  assert.deepEqual(bridge.snapshot().map(row=>row.id),[pinned.id]);
});

test('all-chats mode never promotes a legacy config selection to a pinned conversation', async t => {
  const legacy = {id: 'removed', name: 'Old project'};
  const {bridge} = fixture([legacy], {allowSelectedChats:true});
  t.after(() => bridge.close());
  await bridge.connect();
  await assert.rejects(bridge.openThread(legacy.id), {code: 'THREAD_NOT_FOUND'});
  assert.equal(bridge.canSend(legacy.id), false);
  await bridge.openThread('other');
  assert.equal(bridge.canSend('other'), true);
  bridge.historyReader.list = async () => [{id:'other',name:'Renamed'}];
  bridge.catalogAt = 0;
  assert.deepEqual(await bridge.catalog(), [{id:'other',name:'Renamed'}]);
  assert.equal(bridge.snapshot()[0].name, 'Renamed');
  bridge.historyReader.list = async () => [];
  bridge.catalogAt = 0;
  await assert.rejects(bridge.openThread('other'), {code: 'THREAD_NOT_FOUND'});
  await assert.rejects(bridge.history('other'), /可同步列表/);
  assert.deepEqual(await bridge.catalog(), []);
  assert.deepEqual(bridge.snapshot(), []);
  assert.equal(bridge.canSend('other'), false);
});

test('a missing active chat stays visible until its live turn finishes', async t => {
  const {bridge, client} = fixture([], {allowSelectedChats: true});
  t.after(() => bridge.close());
  await bridge.connect();
  await bridge.openThread('active');
  const update = (revision, status) => client.emit('threadState', {conversationId:'active',
    change:{type:'snapshot', revision, conversationState:{turns:[{turnId:'running',status,items:[]}]}}});
  update(2, 'inProgress');
  bridge.historyReader.list = async () => [];
  bridge.catalogAt = 0;
  assert.deepEqual((await bridge.catalog()).map(row => row.id), ['active']);
  assert.equal(bridge.snapshot()[0].activeTurnId, 'running');
  update(3, 'completed');
  assert.deepEqual(await bridge.catalog(), []);
  assert.deepEqual(bridge.snapshot(), []);
});

test('a newly created chat survives history indexing lag but can subsequently disappear', async t => {
  const {bridge} = fixture([], {allowSelectedChats: true, chatCreator:{
    async create() {return {id:'phone',name:'Phone chat'};}, async show() {},
  }});
  t.after(() => bridge.close());
  bridge.historyReader.threadDirectories = new Map([['active', 'project']]);
  await bridge.connect();
  await bridge.createThread({baseThreadId:'active', name:'Phone chat'});
  assert.ok((await bridge.catalog()).some(row => row.id === 'phone'));
  bridge.historyReader.list = async () => [{id:'phone',name:'Now on desktop'}];
  bridge.catalogAt = 0;
  assert.equal((await bridge.catalog())[0].name, 'Now on desktop');
  bridge.historyReader.list = async () => [];
  bridge.catalogAt = 0;
  assert.deepEqual(await bridge.catalog(), []);
  await assert.rejects(bridge.openThread('phone'), {code:'THREAD_NOT_FOUND'});
});

test('list failures keep a complete cached catalog and never confirm a missing target', async t => {
  const {bridge} = fixture([], {allowSelectedChats: true});
  t.after(() => bridge.close());
  const rows = await bridge.catalog();
  bridge.historyReader.list = async () => {throw Error('temporary failure');};
  bridge.catalogAt = 0;
  assert.deepEqual(await bridge.catalog(), rows);
  await bridge.openThread('other');
  await assert.rejects(bridge.openThread('unknown'), {status:503});
  bridge.historyReader.list = async () => [];
  assert.deepEqual(await bridge.catalog(), []);
  await assert.rejects(bridge.openThread('unknown'), {code:'THREAD_NOT_FOUND'});
});
test('current turn comes from the live owner, never an unfinished history snapshot', async t => {
  const { bridge, client } = fixture([{ id: 'active' }]); t.after(() => bridge.close());
  await bridge.connect();
  bridge.entries.get('active').history.push({ id: 'stale-history', status: 'inProgress' });
  assert.equal(bridge.snapshot()[0].activeTurnId, '');
  client.emit('threadState', { conversationId: 'active', change: { type: 'snapshot', revision: 2,
    conversationState: { turns: [{ turnId: 'actual-turn', status: 'inProgress', items: [] }], requests: [] } } });
  assert.equal(bridge.snapshot()[0].activeTurnId, 'actual-turn');
  client.emit('disconnected');
  assert.equal(bridge.snapshot()[0].activeTurnId, '');
});

test('preselected chats load history even while desktop discovery stalls or fails', async t => {
  const { bridge, client } = fixture([{id: 'active'}]);
  t.after(() => bridge.close());
  let rejectConnection;
  client.initialized = false;
  client.connect = () => new Promise((_, reject) => { rejectConnection = reject; });
  const connecting = bridge.connect();
  await new Promise(resolve => setImmediate(resolve));
  const [row] = bridge.snapshot();
  assert.equal(row.historyReady, true);
  assert.equal(row.ready, false);
  assert.equal(row.writable, false);
  assert.equal(row.connectionMode, 'offline');
  assert.equal(row.activeTurnId, '');
  assert.match(row.connectionNotice, /仅可查看历史/);
  assert.equal(row.turns[0].input, 'old question');
  assert.ok(Object.values(row.capabilities).every(value => value === false));
  rejectConnection(new Error('mock desktop unavailable'));
  await connecting;
  await assert.rejects(bridge.command('active', { op: 'start', text: 'blocked' }), /尚未就绪/);
  assert.equal(bridge.snapshot()[0].historyReady, true);
});

test('native rollover keeps successive messages while persisted history lags and reconciles by ID', async t => {
  const { bridge, client } = fixture([{id:'active'}]);
  t.after(() => bridge.close());
  client.connectionMode = 'native';
  client.capabilities = { start: true, steer: true };
  const emit = (n, status = 'completed') => client.emit('threadState', {
    conversationId: 'active', change: { type: 'snapshot', revision: n,
      conversationState: { turns: [{ turnId: 'turn-' + n, status,
        items: [{ id: 'm' + n, type: 'agentMessage', text: 'live ' + n }] }] } },
  });
  client.followThread = async () => emit(1);
  await bridge.connect();
  assert.deepEqual(bridge.snapshot()[0].turns.map(t => t.id), ['saved-turn', 'turn-1']);
  let finishRead, reads = 0;
  bridge.historyReader.turns = async () => {
    if (++reads === 1) return new Promise(resolve => { finishRead = resolve; });
    return [...stored, {id:'turn-1', status:'completed', agentMessages:['persisted 1']}];
  };
  emit(2);
  emit(3, 'inProgress');
  assert.equal(reads, 1);
  const ids = ['saved-turn', 'turn-1', 'turn-2', 'turn-3'];
  assert.deepEqual(bridge.snapshot()[0].turns.map(t => t.id), ids);
  finishRead(stored);
  await new Promise(resolve => setImmediate(resolve));
  const [snapshot] = bridge.snapshot();
  assert.equal(reads, 2);
  assert.deepEqual(snapshot.turns.map(t => t.id), ids);
  assert.deepEqual(snapshot.turns.slice(1).map(t => t.agentMessages[0]), ['persisted 1', 'live 2', 'live 3']);
  assert.equal(snapshot.activeTurnId, 'turn-3');
  client.emit('threadUnavailable', { conversationId: 'active' });
  assert.equal(bridge.snapshot()[0].activeTurnId, '');
  assert.equal(bridge.snapshot()[0].writable, false);
  assert.deepEqual(bridge.snapshot()[0].turns.map(t => t.id), ids);
});

test('native cursorless tails keep the stored prefix and never append an edited answer twice',async t=>{
  const { bridge, client } = fixture([{id:'active'}]);
  t.after(() => bridge.close());
  client.connectionMode='native';
  const timeline = [
    {type:'user',id:'a',text:'repeat'},
    ...Array.from({length:223},(_,i)=>({type:'tool',id:'t'+i,input:'x'.repeat(100),output:''})),
    {type:'user',id:'b',text:'repeat'},
    {type:'message',id:'z',text:'outdated'}
  ];
  bridge.historyReader.turns=async()=>[{id:'t',timeline}];
  const emit=()=>client.emit('threadState',{conversationId:'active',change:{type:'snapshot',revision:1,
    conversationState:{turns:[{turnId:'t',status:'inProgress',items:[
      {type:'userMessage',id:'b',content:[{type:'text',text:'repeat'}]},
      {type:'agentMessage',id:'z',text:'updated'}
    ]}]}}});
  client.followThread=async()=>emit();
  await bridge.connect();
  const [turn]=bridge.snapshot()[0].turns;
  assert.equal(turn.input,'repeat\n\nrepeat');
  assert.equal(turn.timeline.length,timeline.length);
  assert.equal(turn.timeline.at(-1).text,'updated');
  assert.deepEqual(turn.agentMessages,['updated']);
  assert.deepEqual(turn.timeline.map(row=>row.id),timeline.map(row=>row.id));
  client.emit('threadUnavailable',{conversationId:'active'});
  bridge.historyReader.turns=async()=>[{id:'t',timeline},{id:'after',status:'completed',input:'after'}];
  await bridge.loadPersisted(bridge.entries.get('active'),true);
  assert.deepEqual(bridge.snapshot()[0].turns.map(row=>row.id),['t','after']);
});

test('legacy desktop only offers controls for authorized chats and supported backends', async t => {
  const { bridge, client } = fixture([{id:'active'}]);
  t.after(() => bridge.close());
  await bridge.connect();
  await bridge.openThread('other');
  await new Promise(resolve => setImmediate(resolve));
  const [allowed, readOnly] = bridge.snapshot();
  assert.equal(allowed.connectionMode, 'legacy');
  assert.equal(allowed.writable, true);
  assert.equal(allowed.capabilities.interrupt, true);
  assert.equal(allowed.capabilities.approvals, true);
  assert.equal(allowed.capabilities.model, false);
  assert.equal(allowed.capabilities.queue, false);
  assert.equal(readOnly.ready, true);
  assert.equal(readOnly.writable, false);
  assert.ok(Object.values(readOnly.capabilities).every(value => !value));
  client.emit('disconnected');
  assert.ok(bridge.snapshot().every(row => !row.ready && row.connectionMode === 'offline' && !row.writable));
});

test('native image views use the timestamp of the matching persistent event and never inherit a different path',async t=>{
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());
  client.connectionMode='native';
  const live=[
    {type:'imageView',id:'first',path:'/tmp/current.png'},
    {type:'imageView',id:'second',path:'/tmp/changed.png'},
    {type:'imageGeneration',id:'generated',status:'completed'},
    {type:'imageGeneration',id:'blocked',status:'completed',savedPath:'/tmp/secrets/no.png'},
  ];
  const {turnMessages}=await import('../server/turn-timeline.mjs');
  const history=turnMessages({id:'t',items:live.map((item,i)=>({
    ...item,completedAtMs:1000+i,
    ...(i===1?{path:'/tmp/old.png'}:i>=2?{savedPath:'/tmp/generated.png'}:{}),
  }))},'active');
  bridge.historyReader.turns=async()=>[{id:'t',...history}];
  client.followThread=async()=>client.emit('threadState',{conversationId:'active',change:{type:'snapshot',revision:1,
    conversationState:{id:'active',turns:[{turnId:'t',status:'completed',items:live}]}}});
  await bridge.connect();
  const rows=bridge.snapshot()[0].turns[0].timeline;
  assert.equal(rows[0].files[0].observedAtMs,1000);
  assert.equal(rows[0].files[0].id,history.timeline[0].files[0].id);
  assert.equal(rows[1].files[0].name,'changed.png');
  assert.equal(rows[1].files[0].observedAtMs,undefined);
  assert.equal(rows[2].files[0].observedAtMs,1002);
  assert.deepEqual(rows[3].files,[]);
});

test('native activity rows keep public command labels and agent numbering across partial windows',async t=>{
  const {bridge,client}=fixture([{id:'active'}]);t.after(()=>bridge.close());
  client.connectionMode='native';
  const item=(id,agentThreadId,kind='started')=>({type:'subAgentActivity',id,agentThreadId,kind});
  const command={id:'read',type:'commandExecution',status:'completed'};
  const {turnMessages}=await import('../server/turn-timeline.mjs');
  const history=turnMessages({id:'t',items:[
    item('first','PRIVATE-A'),item('second','PRIVATE-B'),
    {...command,activityPhase:{id:'PRIVATE',summary:'Reading',past:'Read'},commandActions:[{type:'read',path:'/PRIVATE/README.md'}]}
  ]},'active');
  const live=[item('second','PRIVATE-B'),command,item('again','PRIVATE-B','completed'),item('new','PRIVATE-C')];
  bridge.historyReader.turns=async()=>[{id:'t',...history}];
  client.followThread=async()=>client.emit('threadState',{conversationId:'active',change:{type:'snapshot',revision:1,
    conversationState:{id:'active',turns:[{turnId:'t',status:'completed',items:live}]}}});
  await bridge.connect();
  const rows=bridge.snapshot()[0].turns[0].timeline;
  assert.deepEqual(rows.map(row=>row.agentIndex),[1,2,undefined,2,3]);
  assert.equal(rows[2].activityLabel,'Read');
  assert.equal(rows[2].actionLabel,'README.md');
  assert.equal(rows[3].action,'completed');
  assert.ok(!JSON.stringify(rows).includes('PRIVATE'));
});

test('failed desktop handshake updates offline notice and never enables controls from history',async t=>{
  const client=new Client();
  client.initialized=false;
  client.connect=async()=>{client.connectionNotice='请打开桌面窗口';throw Error('handshake failed');};
  const bridge=new DesktopBridge([{id:'active'}],{clientFactory:()=>client,historyReader:{
    async turns(){return structuredClone(stored);},close(){}
  }});
  t.after(()=>bridge.close());
  let published=false;
  bridge.on('changed',()=>{if(bridge.snapshot()[0].connectionNotice==='请打开桌面窗口')published=true;});
  await bridge.connect();
  const row=bridge.snapshot()[0];
  assert.equal(published,true);
  assert.equal(row.historyReady,true);
  assert.equal(row.ready,false);
  assert.equal(row.capabilities.start,false);
  assert.equal(row.connectionNotice,'请打开桌面窗口');
});
