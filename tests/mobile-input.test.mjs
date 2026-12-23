import test from 'node:test';
import assert from 'node:assert/strict';
import { Readable } from 'node:stream';
import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DesktopBridge } from '../server/desktop-bridge.mjs';
import { MobileAttachments, validateAttachmentIds } from '../server/mobile-attachments.mjs';
import { installedSkills, messageInput } from '../server/mobile-skills.mjs';
import { messageFiles } from '../server/chat-files.mjs';

const context={name:'报告 1.txt',session:'phone',threadId:'chat',authorized:()=>true};
const stream=()=>Readable.from([Buffer.from('first'),Buffer.from('second')]);

async function storage(t) {
  const root=await mkdtemp(join(tmpdir(),'mobile-input-'));
  const uploads=new MobileAttachments(root);
  t.after(async()=>{await uploads.clear();await rm(root,{recursive:true,force:true});});
  return uploads;
}

test('unsafe filenames, empty, over-limit, interrupted and revoked uploads do not persist',async t=>{
  const uploads=await storage(t);
  for (const name of [undefined,'..','../a.txt','c:\\folder\\a.pdf','a\n.txt','CON.txt','x.exe','.env.json','%0A.txt',' a.txt'])
    await assert.rejects(uploads.receive(stream(),{...context,name}),{status:400});
  await assert.rejects(uploads.receive(Readable.from([]),context),{status:400});
  const large=stream();
  large.headers={'content-length':String(32*1024*1024+1)};
  await assert.rejects(uploads.receive(large,context),{status:413});
  const oversized=Readable.from([Buffer.alloc(32*1024*1024+1)]);
  await assert.rejects(uploads.receive(oversized,context),{status:413});
  async function* interrupted() {yield Buffer.from('part');throw Error('connection lost');}
  await assert.rejects(uploads.receive(interrupted(),context),/connection lost/);
  await assert.rejects(uploads.receive(stream(),{...context,authorized:()=>false}),{status:403});
  assert.equal(uploads.active,0);
  assert.deepEqual(await readdir(uploads.root),[]);
  assert.throws(()=>validateAttachmentIds(Array(9).fill('id')),{status:400});
});

test('failed handoff allows retry and accepted files outlive the gateway, unclaimed files are removed',async t=>{
  const uploads=await storage(t);
  const {id}=await uploads.receive(stream(),context);
  const send=callback=>uploads.submit([id],'phone','chat',callback);
  await assert.rejects(send(async()=>{throw Error('desktop busy');}),/busy/);
  const path=await send(async refs=>{
    const prompt=messageInput('read',{attachments:refs}).nativePrompt;
    assert.equal(messageFiles(prompt)[0].path,refs[0].path);
    assert.equal(await readFile(refs[0].path,'utf8'),'firstsecond');
    assert.throws(()=>uploads.cancel(id,'phone','chat'),{status:409});
    await assert.rejects(send(()=>assert.fail()),{status:409});
    return refs[0].path;
  });
  await assert.rejects(send(()=>assert.fail()),{status:403});
  await uploads.receive(stream(),context);
  await uploads.receive(stream(),{...context,session:'other'});
  await uploads.clear('phone');
  assert.equal((await readdir(uploads.root)).length,2);
  await uploads.clear();
  assert.deepEqual(await readdir(uploads.root),[id]);
  assert.equal(await readFile(path,'utf8'),'firstsecond');
});

test('changed files are rejected and revoked in-flight failures are cleaned up',async t=>{
  const uploads=await storage(t);
  const {id,name}=await uploads.receive(stream(),context);
  await writeFile(join(uploads.root,id,name),'changed');
  await assert.rejects(uploads.submit([id],'phone','chat',()=>assert.fail()),{status:409});
  const next=await uploads.receive(stream(),context);
  await assert.rejects(uploads.submit([next.id],'phone','chat',async()=>{
    await uploads.clear('phone');throw Error('disconnected');
  }),/disconnected/);
  assert.deepEqual(await readdir(uploads.root),[]);
});

test('skill choices are opaque, enabled, project-specific and revalidated before submission',async t=>{
  const cwd=process.cwd(),path=join(cwd,'demo','SKILL.md');
  const rows=[{name:'demo',path,enabled:true,description:'Example'},{name:'private',path,enabled:false},
    {name:'broken',path:'../wrong',enabled:true}];
  const refreshes=[];
  const historyReader={skills:async (dir,options)=>{
    assert.equal(dir,cwd);refreshes.push(options.forceReload);return rows;
  },close(){}};
  const bridge=new DesktopBridge([{id:'chat'}],{historyReader});
  t.after(()=>bridge.close());
  const sent=[];
  bridge.client={initialized:true,connectionMode:'native',capabilities:{start:true,steer:true},
    startTurn:async(...args)=>sent.push(args),close(){}};
  const entry=bridge.entries.get('chat');
  Object.assign(entry,{ready:true,store:{state:{cwd,turns:[]}}});
  const list=await bridge.commands('chat');
  assert.equal(list.commands.some(row=>row.action==='compact'),false);
  const [skill]=list.skills;
  assert.match(skill.id,/^[0-9a-f]{64}$/);
  assert.deepEqual(list.skills,[{id:skill.id,name:'demo',description:'Example'}]);
  const send=skillId=>bridge.command('chat',{op:'start',text:'read',skillId});
  await assert.rejects(send(installedSkills(rows,'other')[0].id),/不可用/);
  await send(skill.id);
  assert.equal(sent[0][0],'chat');
  assert.equal(sent[0][2].skill.path,path);
  rows[0].enabled=false;
  await assert.rejects(send(skill.id),/不可用/);
  assert.equal(sent.length,1);
  assert.deepEqual(refreshes,[false,true,true,true]);
  await assert.rejects(bridge.command('chat',{op:'compact'}),/电脑处理/);
});

test('legacy queue keeps text, prompt and attachment context, compact requires an idle thread',async t=>{
  const historyReader={queuedMessages:async()=>[],close(){}};
  const bridge=new DesktopBridge([{id:'chat'}],{historyReader});
  t.after(()=>bridge.close());
  let queue,compact;
  bridge.client={initialized:true,setQueuedFollowUps:async(_,rows)=>{queue=rows;},
    compactThread:async(...args)=>{compact=args;},close(){}};
  const state={cwd:process.cwd(),turns:[]};
  Object.assign(bridge.entries.get('chat'),{ready:true,owner:'owner',store:{state}});
  assert.equal((await bridge.commands('chat')).commands.some(row=>row.action==='compact'),true);
  await bridge.command('chat',{op:'compact'});
  assert.deepEqual(compact,['chat','owner']);
  state.threadRuntimeStatus={type:'active'};
  await assert.rejects(bridge.command('chat',{op:'compact'}),/结束/);
  const attachment={kind:'file',path:join(state.cwd,'example.txt'),name:'example.txt'};
  await bridge.command('chat',{op:'queue',text:'queued',attachments:[attachment]});
  assert.equal(queue[0].text,'queued');
  assert.equal(queue[0].prompt,'queued');
  assert.equal(queue[0].context.fileAttachments[0].path,attachment.path);
  await assert.rejects(bridge.command('chat',{op:'queue',text:'no',skillId:'x'}),/技能/);
});
