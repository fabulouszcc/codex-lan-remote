import {spawn} from 'node:child_process';
import {desktopVersion} from '../desktop/version.mjs';
import {applyFirstTurnTitle, DEFAULT_CHAT_TITLE} from './auto-title.mjs';
import {createInterface} from 'node:readline';
import {resolveDesktopBinary} from './desktop-binary.mjs';

// Short-lived app-server clients create a new thread or update its name.
// This client never resumes a conversation or starts a turn.
async function withServer(binaryPath, action) {
  const binary = await resolveDesktopBinary(binaryPath);
  const child = spawn(binary,['app-server','--listen','stdio://'],{windowsHide:true,stdio:['pipe','pipe','pipe']});
  const pending = new Map();
  let sequence = 0;
  const fail = () => {
    for (const entry of pending.values()) {
      clearTimeout(entry.timer);
      entry.reject(Error('桌面会话连接中断'));
    }
    pending.clear();
  };
  child.on('error',fail);
  child.on('exit',fail);
  child.stdin.on('error',()=>{});
  child.stderr.on('data',()=>{});
  const lines = createInterface({input:child.stdout});
  lines.on('line',line=>{
    let value;
    try { value=JSON.parse(line); } catch { return; }
    if (value.method && value.id!==undefined) {
      child.stdin.write(JSON.stringify({id:value.id,error:{code:-32601,message:'Chat metadata only'}})+'\n');
      return;
    }
    const entry = pending.get(value.id);
    if (!entry) return;
    pending.delete(value.id);
    clearTimeout(entry.timer);
    if (value.error) entry.reject(Error('桌面拒绝会话操作'));
    else entry.resolve(value.result);
  });
  const request = (method,params)=>new Promise((resolve,reject)=>{
    const id=++sequence;
    const timer=setTimeout(()=>{
      pending.delete(id);
      reject(Error('会话回执超时，请先检查列表，避免重复创建'));
    },20000);
    pending.set(id,{resolve,reject,timer});
    child.stdin.write(JSON.stringify({id,method,params})+'\n',error=>{
      if (error) {
        pending.delete(id);
        clearTimeout(timer);
        reject(Error('桌面会话连接不可用'));
      }
    });
  });
  try {
    await request('initialize',{clientInfo:{name:'codex_lan_create',version:desktopVersion || '0.0.0'},capabilities:{experimentalApi:true}});
    child.stdin.write('{"method":"initialized"}\n');
    return await action(request);
  } finally {
    lines.close();
    child.stdin.end();
    const timer=setTimeout(()=>child.kill(),1000);
    timer.unref();
    fail();
  }
}

export class ChatCreator {
  constructor(binary,{launch=launchDesktopThread,run=withServer}={}) {
    this.binary=binary;
    this.launch=launch;
    this.run=run;
  }
  async create({cwd,name,model}) {
    return this.run(this.binary,async request=>{
      const result=await request('thread/start',{cwd,ephemeral:false,...model?{model}:{}});
      const startedId=result?.thread?.id;
      if(!/^[a-f0-9-]{36}$/.test(startedId||''))throw Error('桌面返回的会话编号无效');
      // Persist an initial title so the untouched chat can be opened.
      const title=name?.trim()||DEFAULT_CHAT_TITLE;
      try { await request('thread/name/set',{threadId:startedId,name:title}); }
      catch { throw Error('新会话已创建但尚未保存，请先同步列表，避免重复创建'); }
      return {id:startedId,name:title,cwd};
    });
  }
  async nameFirstTurn(threadId,current) {
    if (!/^[a-f0-9-]{36}$/.test(threadId) || !current()) return;
    return this.run(this.binary,request=>applyFirstTurnTitle(request,threadId,current));
  }
  async show(id){return this.launch(id);}
}
export function launchDesktopThread(id, {platform = process.platform, spawnChild = spawn} = {}){
  if(!/^[a-f0-9-]{36}$/.test(id))throw Error('会话编号无效');
  return new Promise((resolve,reject)=>{
    const mac = platform === 'darwin';
    const child = spawnChild(mac ? '/usr/bin/open' : 'explorer.exe', ['codex://threads/' + id], {windowsHide:true,stdio:'ignore'});
    const failed = () => reject(Error('会话已创建，请在电脑 Codex 列表中打开它'));
    child.once('error', failed);
    if (mac) child.once('exit', code => code === 0 ? resolve() : failed());
    else child.once('spawn', resolve);
  });
}
