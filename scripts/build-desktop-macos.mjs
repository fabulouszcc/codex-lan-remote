import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { chmod, lstat, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { parseArgs } from 'node:util';

const root = resolve(import.meta.dirname, '..');
const plugin = 'plugins/codex-lan-desktop';
const sourceFiles = [
  'desktop/autostart.mjs', 'desktop/background.mjs', 'desktop/client.mjs', 'desktop/config.mjs',
  'desktop/daemon.mjs', 'desktop/easytier.mjs', 'desktop/local-et.mjs', 'desktop/manager-lock.mjs', 'desktop/manager.mjs',
  'desktop/mcp.mjs', 'desktop/open.mjs', 'desktop/pairing.mjs', 'desktop/runtime.mjs', 'desktop/version.mjs',
  'desktop/web/app.js', 'desktop/web/index.html', 'desktop/web/style.css',
  'server/answered-form.mjs', 'server/auto-title.mjs', 'server/mobile-attachments.mjs', 'server/mobile-skills.mjs',
  'server/desktop-predictions.mjs', 'scripts/read-prediction-macos.swift',
  'server/desktop-activities.mjs', 'scripts/read-activity-macos.swift',
  'server/account-usage.mjs', 'server/chat-creator.mjs', 'server/chat-files.mjs', 'server/desktop-binary.mjs',
  'server/desktop-bridge.mjs', 'server/desktop-client.mjs', 'server/desktop-ipc.mjs', 'server/desktop-native.mjs',
  'server/gateway.mjs', 'server/history-reader.mjs', 'server/sidebar.mjs', 'server/state-sync.mjs',
  'server/task-failure.mjs', 'server/thread-state.mjs', 'server/turn-timeline.mjs', 'server/user-questions.mjs',
  'scripts/launch-macos.sh', 'scripts/stop-desktop-macos.mjs', 'scripts/dismiss-answered-macos.swift',
];
const qrLicense = `MIT License
Copyright (c) 2009 Kazuhiko Arase

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
`;

const json = data => JSON.stringify(data, null, 2) + '\n';
const command = action => `#!/bin/sh
set -eu
base=$(CDPATH= cd -P "$(dirname "$0")" && pwd -P)
exec /bin/sh "$base/${plugin}/scripts/launch-macos.sh" ${action} "$@"
`;

// Only explicit regular files are inputs. Do not traverse links into local data.
async function source(relative) {
  let path = root;
  for (const part of relative.split('/')) {
    path = join(path, part);
    const info = await lstat(path);
    if (info.isSymbolicLink() || !(info.isDirectory() || info.isFile())) throw Error('打包输入不允许链接或特殊文件 ' + relative);
  }
  return readFile(path);
}

export async function buildMacDesktop(output = join(root, '.local', 'releases', 'macos')) {
  if (process.platform !== 'darwin') throw Error('请在 macOS 上构建');
  if (process.versions.node.split('.')[0] !== '24') throw Error('请使用 Node.js 24 构建');
  const manifest = JSON.parse(await source(plugin + '/.codex-plugin/plugin.json'));
  const { version } = manifest;
  if (!/^\d+\.\d+\.\d+(?:-[\w.-]+)?$/.test(version)) throw Error('插件版本无效');
  const qr = await source('node_modules/qrcode-generator/dist/qrcode.js').catch(error => {
    if (error.code === 'ENOENT') throw Error('缺少 qrcode-generator，请先运行 npm ci');
    throw error;
  });
  if (createHash('sha256').update(qr).digest('hex') !== '79ec86f82856005b1c887905cfccfcfbec3821ca61c7fd5a952faa5f778f791c')
    throw Error('二维码脚本与锁定的 qrcode-generator 2.0.4 不一致，请运行 npm ci');
  const name = 'codex-lan-desktop-' + version + '-macos';
  await mkdir(resolve(output), { recursive: true });
  // One private, unique parent per invocation, even for concurrent builds of the same version.
  const staging = await mkdtemp(join(resolve(output), name + '-'));
  const directory = join(staging, name), zip = directory + '.zip';
  const entries = [];
  async function put(relative, contents, mode = 0o644) {
    const dest = join(directory, relative);
    await mkdir(dirname(dest), { recursive: true });
    await writeFile(dest, contents, { mode, flag: 'wx' });
    await chmod(dest, mode);
    entries.push(name + '/' + relative);
  }
  try {
    for (const file of sourceFiles) {
      const bytes = await source(file);
      const launcher = file === 'scripts/launch-macos.sh';
      await put(plugin + '/' + file, launcher ? bytes.toString().replaceAll('\r\n','\n') : bytes, launcher ? 0o755 : 0o644);
    }
    await put('README.md', await source('docs/macOS电脑端使用指南.md'));
    const installer = await source('scripts/install-desktop-macos.sh');
    await put('安装到 Codex.command', installer.toString().replaceAll('\r\n', '\n'), 0o755);
    await put('打开手机连接设置.command', command('open'), 0o755);
    await put('恢复手机实时连接.command', command('resume'), 0o755);
    await put('停止手机连接后台.command', command('stop'), 0o755);
    await put('.agents/plugins/marketplace.json', await source('desktop/marketplace.json'));
    await put(plugin + '/.codex-plugin/plugin.json', json({
      ...manifest,
      description: '在 Mac 上管理手机连接、配对和设备授权，支持局域网和已有 EasyTier。',
      interface: {
        ...manifest.interface,
        shortDescription: 'Mac 手机远控与连接设置',
        longDescription: '在 Codex 右侧打开设置，配对手机、管理网络或检查桌面聊天状态。开启「随 Codex 启动」开关后，Codex 加载插件时会自动恢复已保存的连接。'
      }
    }));
    await put(plugin + '/.mcp.json', json({ mcpServers: { phone_connection: {
      command: '/bin/sh', args: ['./scripts/launch-macos.sh', 'mcp'], cwd: '.',
      env_vars: ['HOME', 'PATH', 'TMPDIR', 'CODEX_HOME', 'CODEX_LAN_DATA_DIR', 'CODEX_LAN_MANAGER_PORT', 'CODEX_MCP_NODE_PATH'],
      startup_timeout_sec: 30, tool_timeout_sec: 60
    } } }));
    await put(plugin + '/skills/phone-settings/SKILL.md', await source(plugin + '/skills/phone-settings/SKILL.md'));
    await put(plugin + '/skills/phone-settings/agents/openai.yaml', await source(plugin + '/skills/phone-settings/agents/openai.yaml'));
    await put(plugin + '/desktop/web/qrcode.js', qr);
    await put(plugin + '/licenses/qrcode-LICENSE.txt', qrLicense);
    await put(plugin + '/licenses/SOURCES.txt', 'qrcode-generator 2.0.4 (MIT)\nhttps://registry.npmjs.org/qrcode-generator/-/qrcode-generator-2.0.4.tgz\n');
    // Do not recurse over a working tree or include Apple metadata and resource forks.
    execFileSync('/usr/bin/tar', ['--format', 'zip', '--no-recursion', '-cf', zip, ...entries], {
      cwd: staging, env: { PATH: '/usr/bin:/bin', LC_ALL: 'en_US.UTF-8', COPYFILE_DISABLE: '1' }
    });
    return { directory, zip };
  } catch (error) {
    await rm(staging, { recursive: true, force: true });
    throw error;
  }
}

if (import.meta.main) {
  const { values } = parseArgs({ options: { output: { type: 'string' } } });
  const { directory, zip } = await buildMacDesktop(values.output);
  console.log(directory);
  console.log(zip);
}
