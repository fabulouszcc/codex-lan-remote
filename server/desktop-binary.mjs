import { access, constants, stat, readdir } from 'node:fs/promises';
import { homedir } from 'node:os';
import path from 'node:path';

async function macDesktopBinary(configured, roots) {
  const candidates = roots.flatMap(root => ['ChatGPT.app', 'Codex.app'].flatMap(name => [
    path.join(root, name, 'Contents/Resources/codex-cli/CodexCLI.app/Contents/MacOS/codex'),
    path.join(root, name, 'Contents/Resources/codex')
  ]));
  const executable = async file => {
    try {
      await access(file, constants.X_OK);
      return (await stat(file)).isFile();
    } catch { return false; }
  };
  if (configured) {
    // A custom app location can be selected explicitly. Do not use a shell alias or PATH.
    if (path.isAbsolute(configured) && /\.app\/Contents\/(?:Resources|MacOS)\/(?:.*\/)?codex$/.test(configured.split(path.sep).join('/'))
        && await executable(configured)) return configured;
    if (!candidates.includes(configured)) throw Error('指定的桌面 Codex 程序不可用，请重新选择应用内的 codex 可执行文件');
  }
  for (const file of candidates) if (await executable(file)) return file;
  throw Error('未找到 ChatGPT 或 Codex 桌面应用内的 codex 程序，请在设置中选择');
}

// Desktop-managed binaries move on app updates. Never fall back to the npm CLI.
export async function resolveDesktopBinary(configured, {
  platform = process.platform, localAppData = process.env.LOCALAPPDATA,
  appRoots = ['/Applications', path.join(homedir(), 'Applications')]
} = {}) {
  if (platform === 'darwin') return macDesktopBinary(configured, appRoots);
  if(configured && await stat(configured).then(value=>value.isFile(),()=>false))return configured;
  if(!localAppData)throw Error('桌面 Codex 程序不存在，请重新选择桌面程序路径');
  const root=path.resolve(localAppData,'OpenAI','Codex','bin');
  if(configured){
    const relative=path.relative(root,path.resolve(configured));
    if(relative.startsWith('..'+path.sep)||path.isAbsolute(relative)||relative.split(path.sep).length!==2||path.basename(relative).toLowerCase()!=='codex.exe')throw Error('指定的桌面 Codex 程序不存在，请在设置中重新选择');
  }
  const rows=await readdir(root,{withFileTypes:true}).catch(()=>[]),found=[];
  for(const row of rows){if(!row.isDirectory())continue;const file=path.join(root,row.name,'codex.exe'),info=await stat(file).catch(()=>null);if(info?.isFile())found.push({file,time:info.mtimeMs});}
  found.sort((a,b)=>b.time-a.time);
  if(!found.length)throw Error('未找到已安装的桌面 Codex 程序，请打开桌面 Codex 后重试');
  return found[0].file;
}
