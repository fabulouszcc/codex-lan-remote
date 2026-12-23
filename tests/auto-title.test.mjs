import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { EventEmitter } from 'node:events';
import { setImmediate as settle } from 'node:timers/promises';
import { firstTurnTitle, applyFirstTurnTitle, DEFAULT_CHAT_TITLE } from '../server/auto-title.mjs';
import { ChatCreator } from '../server/chat-creator.mjs';
import { DesktopBridge } from '../server/desktop-bridge.mjs';
import { messageInput } from '../server/mobile-skills.mjs';

const turn = text => ({id:'first',status:'completed',items:[
  {id:'request',type:'userMessage',content:[{type:'text',text}]},
  {id:'response',type:'agentMessage',text:'Do not use the response in a title'},
]});

test('local titles take only the first user request, remove transport details and stay concise',()=>{
  assert.equal(firstTurnTitle(turn('请帮我检查一下 Mac 局域网连接。再处理别的事情。')),'检查 Mac 局域网连接');
  assert.equal(firstTurnTitle(turn('Fix v1.2.3 on Windows. More details here.')),'Fix v1.2.3 on Windows');
  assert.equal(firstTurnTitle(turn('API_KEY=hidden')),'');
  assert.equal(firstTurnTitle(turn('🔍'.repeat(50))),'🔍'.repeat(36));
  const prompt=messageInput('修复主题切换。', {attachments:[{name:'a.txt',path:'/tmp/a.txt',kind:'file'}]}).nativePrompt;
  assert.equal(firstTurnTitle(turn(prompt)),'修复主题切换');
  const delegate = {id:'delegated',status:'completed',items:[{id:'d',type:'functionCallOutput',
    namespace:'codex_app',name:'send_message_to_thread',kind:'delegation',
    output:'<codex_delegation><source_thread_id>chat</source_thread_id><input>'+prompt+'</input></codex_delegation>'}]};
  assert.equal(firstTurnTitle(delegate,'chat'),'修复主题切换');
  assert.equal(firstTurnTitle(delegate,'another'),'');
  assert.equal(firstTurnTitle({...turn('interrupted'),status:'interrupted'}),'');
});

test('recheck the exact thread and original placeholder immediately before writing',async()=>{
  for (const mode of ['renamed','foreign','closed','blank','failed']) {
    let current=true;
    const methods=[];
    const result=await applyFirstTurnTitle(async(method,params)=>{
      methods.push(method);
      assert.equal(params.threadId,'chat');
      if (method==='thread/turns/list') {
        assert.equal(params.sortDirection,'asc');
        assert.equal(params.limit,1);
        const first=turn('candidate');
        if (mode==='failed') first.status='failed';
        return {data:[first]};
      }
      assert.equal(method,'thread/read');
      if (mode==='closed') current=false;
      return {thread:{id:mode==='foreign'?'other':'chat',
        name:mode==='renamed'?'Desktop title':mode==='blank'?null:DEFAULT_CHAT_TITLE}};
    },'chat',()=>current);
    assert.equal(result,mode==='renamed'?'Desktop title':undefined);
    assert.ok(!methods.includes('thread/name/set'));
  }
});

async function fixture(t) {
  const names=new Map([['existing',DEFAULT_CHAT_TITLE]]);
  const f={names,calls:[],history:[],first:turn('请帮我修复一下手机端附件上传。然后测试。')};
  const run=async(_,action)=>action(async(method,params)=>{
    f.calls.push({method,params});
    switch(method) {
      case 'thread/start': return {thread:{id:randomUUID()}};
      case 'thread/name/set':
        names.set(params.threadId,params.name);
        if (f.lostReceipt && params.name!==DEFAULT_CHAT_TITLE) throw Error('reply lost');
        return {};
      case 'thread/turns/list': return {data:[f.first]};
      case 'thread/read': {
        const name=names.get(params.threadId);
        await f.beforeRead?.(params.threadId);
        return {thread:{id:params.threadId,name}};
      }
      default: throw Error('Unexpected method '+method);
    }
  });
  const creator=new ChatCreator(undefined,{launch:async()=>{},run});
  const client=Object.assign(new EventEmitter(),{
    initialized:true,async connect(){},close(){},enableThreadControl(){},async discoverOwner(){return 'owner';},
    async followThread(id){f.emit(id,[]);},async loadHistory(){},
  });
  const reader={
    async list(){return [...names].map(([id,name])=>({id,name}));},async turns(id){return id==='existing'?[]:f.history;},
    close(){},threadDirectories:new Map([['existing',process.cwd()]]),
  };
  const bridge=new DesktopBridge([{id:'existing',name:DEFAULT_CHAT_TITLE}],{
    allowSelectedChats:true,historyReader:reader,clientFactory:()=>client,chatCreator:creator,
  });
  f.bridge=bridge;
  let revision=0;
  f.emit=(id,turns)=>client.emit('threadState',{conversationId:id,change:{type:'snapshot',revision:++revision,
    conversationState:{cwd:process.cwd(),turns,requests:[]}}});
  f.complete=id=>f.emit(id,[{...f.first,turnId:'first'}]);
  f.create=async name=>{
    const {id}=await bridge.createThread({baseThreadId:'existing',name});
    await settle();
    return id;
  };
  t.after(()=>bridge.close());
  await bridge.connect();
  return f;
}

test('only new untitled phone chats get a title, once after completion even on repeated live snapshots',async t=>{
  const f=await fixture(t);
  const explicit=await f.create('新聊天'), id=await f.create();
  f.calls.length=0;
  f.complete('existing');
  f.complete(explicit);
  f.emit(id,[{turnId:'first',items:[],status:'inProgress'}]);
  await settle();
  assert.deepEqual(f.calls,[]);
  f.complete(id);
  f.complete(id);
  await settle();
  f.complete(id);
  await settle();
  assert.deepEqual(f.calls.map(row=>row.method),['thread/turns/list','thread/read','thread/name/set']);
  assert.ok(f.calls.every(row=>row.params.threadId===id));
  assert.equal(f.names.get(id),'修复手机端附件上传');
  assert.equal(f.names.get(explicit),'新聊天');
  assert.equal(f.names.get('existing'),'新聊天');
  assert.equal(f.bridge.snapshot().find(row=>row.id===id).name,f.names.get(id));
  assert.equal((await f.bridge.catalog()).find(row=>row.id===id).name,f.names.get(id));
});

test('a desktop rename observed while metadata is loading cancels the queued title write',async t=>{
  const f=await fixture(t);
  const id=await f.create();
  f.calls.length=0;
  f.beforeRead=async()=>{
    f.names.set(id,'Manual');
    f.bridge.catalogAt=0;
    await f.bridge.catalog();
  };
  f.complete(id);
  await settle();
  assert.equal(f.names.get(id),'Manual');
  assert.ok(!f.calls.some(row=>row.method==='thread/name/set'));
});

test('history recovery retries an uncertain receipt by reading the name again, never rewriting it',async t=>{
  const f=await fixture(t);
  const id=await f.create();
  f.calls.length=0;
  f.lostReceipt=true;
  f.history=[{id:'first',status:'completed',input:'request',timeline:[]}];
  await f.bridge.loadPersisted(f.bridge.entries.get(id),true);
  await new Promise(resolve=>setTimeout(resolve,1150));
  assert.equal(f.calls.filter(row=>row.method==='thread/read').length,2);
  assert.equal(f.calls.filter(row=>row.method==='thread/name/set').length,1);
  assert.equal(f.bridge.entries.get(id).name,'修复手机端附件上传');
});
