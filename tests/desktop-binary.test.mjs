import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,writeFile,rm,utimes} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {resolveDesktopBinary} from '../server/desktop-binary.mjs';
import {launchDesktopThread} from '../server/chat-creator.mjs';
import {EventEmitter} from 'node:events';

test('a removed desktop-managed binary resolves to the updated installed desktop only',async t=>{
  const local=await mkdtemp(path.join(tmpdir(),'desktop-update-'));t.after(()=>rm(local,{recursive:true,force:true}));
  const root=path.join(local,'OpenAI/Codex/bin'),older=path.join(root,'older/codex.exe'),latest=path.join(root,'latest/codex.exe');
  for(const file of [older,latest]){await mkdir(path.dirname(file),{recursive:true});await writeFile(file,'fixture');}
  await utimes(older,new Date(1000),new Date(1000));await utimes(latest,new Date(2000),new Date(2000));
  const options = {platform:'win32',localAppData:local};
  assert.equal(await resolveDesktopBinary(path.join(root,'deleted/codex.exe'),options),latest);
  assert.equal(await resolveDesktopBinary(older,options),older);
  await assert.rejects(resolveDesktopBinary(path.join(local,'custom/missing.exe'),options),/重新选择/);
});

test('macOS selects an app-bundled executable and never falls back to a CLI on PATH',async t=>{
  const root=await mkdtemp(path.join(tmpdir(),'desktop-apps-'));t.after(()=>rm(root,{recursive:true,force:true}));
  const app=path.join(root,'ChatGPT.app/Contents/Resources/codex-cli/CodexCLI.app/Contents/MacOS/codex');
  const legacy=path.join(root,'Codex.app/Contents/Resources/codex');
  const options={platform:'darwin',appRoots:[root]};
  await writeFile(path.join(root,'codex'),'fixture',{ mode:0o755 });
  await assert.rejects(resolveDesktopBinary('',options),/未找到/);
  await assert.rejects(resolveDesktopBinary(path.join(root,'codex'),options),/重新选择/);
  for(const file of [app,legacy]){
    await mkdir(path.dirname(file),{recursive:true});
    await writeFile(file,'fixture',{mode:0o755});
  }
  assert.equal(await resolveDesktopBinary('',options),app);
  assert.equal(await resolveDesktopBinary(legacy,options),legacy);
  await rm(app);
  assert.equal(await resolveDesktopBinary(app,options),legacy);
});

test('macOS deep link uses open and reports a failed handoff without creating another chat',async()=>{
  const id='00000000-0000-0000-0000-000000000001';
  const spawnChild=exitCode=>(file,args)=>{
    assert.equal(file,'/usr/bin/open');assert.deepEqual(args,['codex://threads/'+id]);
    const child=new EventEmitter();queueMicrotask(()=>child.emit('exit',exitCode));return child;
  };
  await launchDesktopThread(id,{platform:'darwin',spawnChild:spawnChild(0)});
  await assert.rejects(launchDesktopThread(id,{platform:'darwin',spawnChild:spawnChild(1)}),/会话已创建/);
});
