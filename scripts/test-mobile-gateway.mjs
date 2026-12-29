// node scripts/test-mobile-gateway.mjs <client test executable> [...args]
//   Pass a single pairing JSON to the client's stdin, exit with the client.
// node scripts/test-mobile-gateway.mjs --serve
//   Keep a simulator fixture on loopback until Ctrl+C. Only the pairing
//   file path and random port go to stdout. Use one instance per test run.
// Both modes are independent of the user's Codex account and real gateway.
import { spawn, execFile } from 'node:child_process';
import { X509Certificate, randomUUID } from 'node:crypto';
import { once, EventEmitter } from 'node:events';
import { lstat, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import project from '../package.json' with { type: 'json' };
import { commandList } from '../server/mobile-skills.mjs';
import { validateAnswers } from '../server/user-questions.mjs';
import { fileReference } from '../server/chat-files.mjs';
import { createGateway } from '../server/gateway.mjs';
import { MobileAttachments } from '../server/mobile-attachments.mjs';

function turn(id,input,text) {
  return {id, status:'completed', input, agentMessages:[text],
    timeline:[{type:'user',text:input},{type:'message',text}]};
}
const longSuggestion = [
  '请对照手机和电脑的测试结果，检查长文字换行。',
  '先确认小屏幕下每行都能看清，再放大系统字体，检查按钮是否仍然可以点击。',
  '向上滑动这段文字时，请留意聊天记录是否保持原位，输入框有没有意外弹出键盘。',
  '切换到只读历史，再回到这条聊天，确认推荐对应的是同一轮回复。',
  '最后，请把已通过的项目和仍需验证的场景分别列出来。'
].join('\n');

const features = {start:true,steer:true,interrupt:true,queue:true,model:true,approvals:true,
  answer:true,compact:true,attachments:true,skills:true,queueAttachments:true};
function sample(id,name,turns=[],extra={}) {
  const ready = id !== 'history-only';
  return {id,name,ready,writable:ready,historyReady:true,activeTurnId:'',
    ...(ready ? {model:'gpt-5.4',reasoningEffort:'high',modelSelectionMode:'nextTurn'} : {}),
    runtimeStatus:ready?'idle':'unavailable',connectionMode:ready?'native':'offline',
    capabilities:ready ? features : {start:false,steer:false},questions:[],approvals:[],
    attentionRequests:[],queuedMessages:[],turns,...extra};
}
function live(id,name,turnId,text,extra={}) {
  return sample(id,name,[{id:turnId,status:'inProgress',input:text,
    agentMessages:[],timeline:[{type:'user',text}]}],{activeTurnId:turnId,runtimeStatus:'running',...extra});
}
function richTurn() {
  const item = turn('rich-turn','检查移动端图标','## 检查结果\n\n**图标**已加载。可以查看 [#2](https://github.com/fabulouszcc/codex-lan-remote/issues/2) 或运行 `npm test`。\n\n```sh\nnpm test\n```');
  const ref = fileReference('AppIcon.png');
  item.timeline[0].files = [ref];
  item.timeline.splice(1,0,
    {type:'tool',toolType:'commandExecution',title:'执行命令',status:'completed',input:'echo demo',output:'demo'},
    {type:'tool',toolType:'imageView',title:'查看图片',status:'completed',files:[{...ref,imageEvent:true}],input:'',output:''});
  return item;
}
function reject(message) { throw Object.assign(Error(message),{notDelivered:true}); }

class SampleBridge extends EventEmitter {
  client = {initialized:true};
  rows = [
    sample('mobile-test','手机联调',[turn('turn-one','检查移动端','桌面已完成检查。')]),
    sample('history-only','只读历史',[turn('history-turn','昨天的检查','已归档。')]),
  ];
  constructor(interactive) {
    super();
    this.interactive = this.allowSelectedChats = this.chatCreator = interactive;
    if (interactive) this.rows.push(
      live('attention-test','输入请求','turn-question','请选择验证平台',{
        questions:[{id:'question-1',kind:'async',turnId:'turn-question',submitting:false,readOnly:false,
          questions:[{id:'platform',title:'请选择验证平台',options:['手机','电脑'].map(label=>({label,description:''})),
            isOther:true,isSecret:false}]}]}),
      live('approval-test','操作审批','turn-approval','测试操作审批',{
        approvals:[{id:42,kind:'command',command:'echo demo',reason:'验证操作审批',turnId:'turn-approval',
          decisions:['accept','decline','cancel'],submitting:false,changes:[]}]}),
      sample('rich-test','图文与工具',[richTurn()]),
      live('running-test','运行中','turn-running','检查排队和中断'),
      sample('legacy-test','快速模式',[turn('legacy','检查模型设置','可以调整速度。')],
        {connectionMode:'ipc',modelSelectionMode:undefined,serviceTier:'default'}));
  }
  catalog() {
    return this.rows.map(({id,name})=>({id,name,groupId:'example',groupName:'示例项目',updatedAt:1700000000}));
  }
  fileRoot() { return fileURLToPath(new URL('../ios/Sources/Assets.xcassets/AppIcon.appiconset/',import.meta.url)); }
  openThread(id) {
    if (!this.rows.some(row=>row.id===id)) throw Error('未知测试聊天');
  }
  createThread({baseThreadId,name}) {
    this.openThread(baseThreadId);
    if (!this.interactive) reject('仅支持交互测试');
    const created = sample(randomUUID(),name || '新聊天');
    this.rows.push(created);
    this.emit('changed');
    return {id:created.id,name:created.name};
  }
  usage() {
    return {available:true,primary:{remainingPercent:80,windowDurationMins:300,resetsAt:Math.floor(Date.now()/1000)+7200},
      secondary:{remainingPercent:60,windowDurationMins:10080},updatedAt:Date.now(),stale:false};
  }
  commands() {
    return {commands:commandList(features),skills:[{id:'a'.repeat(64),name:'demo',description:'检查移动端联调结果'}]};
  }
  modelOptions(id) {
    const row = this.rows.find(r=>r.id===id);
    if (!row?.ready) reject('聊天只读');
    const legacy = id === 'legacy-test';
    return {models:['gpt-5.4','gpt-5.4-mini'].map((model,i)=>({model,displayName:i?'GPT-5.4 mini':'GPT-5.4',
      efforts:id==='rich-test' && !i ? ['low','medium','high','xhigh','max','ultra','persistent'] : ['low','medium','high'],
      defaultEffort:i?'medium':'high',serviceTiers:legacy && !i ? [{id:'priority',name:'Fast',description:'2x'}] : []})),
      modelSelectionMode:row.modelSelectionMode,
      current:{model:row.model,effort:row.reasoningEffort,serviceTier:row.serviceTier || 'default'}};

  }
  history(id) {
    this.openThread(id);
    return {...this.snapshot().find(row=>row.id===id),ready:false,writable:false,
      capabilities:{start:false,steer:false},connectionMode:'offline'};
  }
  snapshot(selected) {
    return this.rows.map(row=>({...row,...(row.id==='mobile-test' && row.id===selected && row.turns.length===1 ?
      {promptSuggestion:{turnId:'turn-one',text:longSuggestion}} : {})}));
  }
  command(id,c) {
    const row = this.rows.find(r=>r.id===id);
    if (!row?.ready || (!this.interactive && (c.op!=='start' || row.turns.length!==1))) reject('测试聊天不可写');
    if (c.turnId && c.turnId!==row.activeTurnId) reject('轮次已变化');
    const active = row.turns.at(-1);
    const finish = text=>{
      active.timeline.push({type:'message',text});
      active.agentMessages.push(text);
      active.status = 'completed';
      row.activeTurnId = '';
      row.runtimeStatus = 'idle';
    };
    if (c.op==='answer') {
      const request = row.questions.find(q=>q.id===c.requestId);
      if (!request) reject('问题已失效');
      validateAnswers(request,c.answers);
      row.questions = [];
      finish('已收到回答');
    } else if (c.op==='approve') {
      if (!row.approvals.some(a=>a.id===c.requestId && a.decisions.includes(c.decision))) reject('审批已失效');
      row.approvals = [];
      finish('已收到决定');
    } else if (c.op==='model' && id==='legacy-test') {
      const option = this.modelOptions(id).models.find(m=>m.model===c.model);
      if (!option?.efforts.includes(c.effort) || (c.serviceTier && c.serviceTier!=='default' &&
        !option.serviceTiers.some(tier=>tier.id===c.serviceTier))) reject('无效模型参数');
      Object.assign(row,{model:c.model,reasoningEffort:c.effort,serviceTier:c.serviceTier || (c.model===row.model && row.serviceTier) || 'default'});
    } else if (c.op==='start' && !row.activeTurnId) {
      if (c.model) {
        if (!this.modelOptions(id).models.some(m=>m.model===c.model && m.efforts.includes(c.effort))) reject('无效模型参数');
        Object.assign(row,{model:c.model,reasoningEffort:c.effort});
      }
      const next = turn(id==='mobile-test' && row.turns.length===1?'turn-two':randomUUID(),c.text,'OK');
      if (c.attachments) next.timeline[0].files = c.attachments;
      row.turns.push(next);
      if (row.turns.length > 50) row.turns.shift();
    } else if (c.op==='compact' && !row.activeTurnId) {
      row.turns.push(turn(randomUUID(),'/compact','已压缩上下文'));
    } else if (c.op==='queue-remove' && row.queuedMessages.some(m=>m.id===c.messageId)) {
      row.queuedMessages = row.queuedMessages.filter(m=>m.id!==c.messageId);
    } else if (row.activeTurnId && c.op==='queue') {
      row.queuedMessages.push({id:randomUUID(),text:c.text,files:c.attachments||[],status:'queued',removable:true});
    } else if (row.activeTurnId && c.op==='steer') {
      active.timeline.push({type:'user',text:c.text,files:c.attachments||[]});
    } else if (row.activeTurnId && c.op==='interrupt') {
      row.questions = [];
      row.approvals = [];
      finish('已停止');
    } else reject('不支持此操作');
    this.emit('changed');
    return {accepted:true};
  }
}

const [file,...args] = process.argv.slice(2);
const serve = file === '--serve';
if (!file || (serve && args.length)) throw Error('请指定本地测试程序，或只传入 --serve');
const folder = serve ? fileURLToPath(new URL('../.local', import.meta.url)) : tmpdir();
if (serve) {
  await mkdir(folder,{recursive:true,mode:0o700});
  if (!(await lstat(folder)).isDirectory()) throw Error('请检查 .local 目录');
}
const root = await mkdtemp(join(folder,'codex-lan-mobile-test-'));
let server;
try {
  const keyFile = join(root,'test.key'), certFile = join(root,'test.crt');
  await promisify(execFile)(process.platform === 'darwin'?'/usr/bin/openssl':'openssl',
    ['req','-x509','-batch','-newkey','rsa:3072','-sha256','-nodes','-days','2',
      '-subj','/CN=Codex LAN Remote','-addext','subjectAltName=DNS:codex-lan.local',
      '-keyout',keyFile,'-out',certFile]);
  const tls = {key:await readFile(keyFile),cert:await readFile(certFile)};
  await Promise.all([rm(keyFile),rm(certFile)]);
  const gateway = createGateway({tls,bridge:new SampleBridge(serve),uploads:new MobileAttachments(join(root,'tmp')),
    deviceId:randomUUID(),deviceName:serve && process.env.CODEX_LAN_SECOND_FIXTURE==='1'?'直连测试电脑':'测试电脑',desktopVersion:project.version});
  server = gateway.server;
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  const qr = {address:'https://127.0.0.1:'+server.address().port,networkMode:'lan',
    fingerprint:new X509Certificate(tls.cert).fingerprint256.replaceAll(':','').toLowerCase(),code:gateway.pairingCode,
    expiresAt:new Date(gateway.pairingUntil).toISOString()};
  if (serve) {
    const pairFile = join(root,'pair.local.json');
    await writeFile(pairFile, JSON.stringify(qr)+'\n', {mode:0o600,flag:'wx'});
    const stopped = new Promise(resolve => {
      for (const signal of ['SIGINT','SIGTERM','SIGHUP']) process.once(signal,resolve);
    });
    console.log(JSON.stringify({port:server.address().port,pairFile:relative(process.cwd(),pairFile)}));
    await stopped;
  } else {
    const client = spawn(file,args,{stdio:['pipe','inherit','inherit'],timeout:90000});
    client.stdin.on('error',()=>{});
    client.stdin.end(JSON.stringify(qr)+'\n');
    const [status] = await once(client,'close');
    process.exitCode = status ?? 1;
  }
} finally {
  server?.closeAllConnections();
  server?.close();
  await rm(root,{recursive:true,force:true});
}
