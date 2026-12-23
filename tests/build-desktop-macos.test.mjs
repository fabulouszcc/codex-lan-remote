import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { setTimeout as wait } from 'node:timers/promises';
import { adminCall } from '../desktop/client.mjs';
import { mkdtemp, readFile, readdir, realpath, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { buildMacDesktop } from '../scripts/build-desktop-macos.mjs';

const mac = { skip: process.platform !== 'darwin' };
const plugin = 'plugins/codex-lan-desktop';
async function workspace(t) {
  const path = await mkdtemp(join(tmpdir(), '手机连接 Mac 打包-'));
  t.after(() => rm(path, { recursive: true, force: true }));
  return realpath(path);
}

test('Mac ZIP keeps executable launchers, hidden metadata, local dependencies and no local data', mac, async t => {
  const root = await workspace(t);
  const { directory, zip } = await buildMacDesktop(root);
  const extracted = join(root, '移动后的 目录');
  execFileSync('/usr/bin/ditto', ['-x', '-k', zip, extracted]);
  assert.deepEqual(await readdir(extracted), [basename(directory)]);
  const unpacked = join(extracted, basename(directory));
  const entries = await readdir(unpacked, { recursive: true, withFileTypes: true });
  const files = entries.filter(item => item.isFile()).map(item => relative(unpacked, join(item.parentPath, item.name)));
  assert.ok(entries.every(item => !item.isSymbolicLink()));
  assert.equal(files.length, 53);
  assert.ok(files.includes(plugin + '/scripts/read-activity-macos.swift'));
  assert.ok(files.includes(plugin + '/server/desktop-activities.mjs'));
  assert.ok(files.includes(plugin + '/scripts/dismiss-answered-macos.swift'));
  for (const name of ['answered-form','auto-title','mobile-attachments','mobile-skills']) {
    assert.ok(files.includes(plugin + '/server/' + name + '.mjs'));
  }
  assert.ok(files.includes(plugin + '/desktop/local-et.mjs'));
  assert.ok(files.includes('.agents/plugins/marketplace.json'));
  assert.ok(files.includes(plugin + '/.codex-plugin/plugin.json'));
  assert.ok(files.includes(plugin + '/licenses/SOURCES.txt'));
  assert.match(await readFile(join(unpacked,plugin,'licenses/qrcode-LICENSE.txt'),'utf8'), /MIT License/);
  assert.deepEqual(await readFile(join(unpacked,plugin,'desktop/web/qrcode.js')),
    await readFile(new URL('../node_modules/qrcode-generator/dist/qrcode.js', import.meta.url)));
  for (const file of files) {
    assert.doesNotMatch(file, /(?:^|\/)(?:\.local|runtime|vendor|secrets|node_modules|__MACOSX)(?:\/|$)|\.local\.|\.(?:exe|cmd|ps1|p12|pfx|crt|key|pem|keystore)$/i);
    const bytes = await readFile(join(unpacked, file));
    assert.deepEqual(bytes, await readFile(join(directory,file)));
    if (file.endsWith('.command') || file.endsWith('.sh')) {
      assert.ok((await stat(join(unpacked,file))).mode & 0o100);
      execFileSync('/bin/sh', ['-n',join(unpacked,file)]);
    }
    if (file.endsWith('.mjs')) {
      for (const [, specifier] of bytes.toString().matchAll(/(?:from\s+|import\()['"](\.[^'"]+\.mjs)['"]/g)) {
        assert.ok(files.includes(join(dirname(file),specifier)), file + ' needs ' + specifier);
      }
    }
  }
  const base = join(unpacked, plugin);
  const server = JSON.parse(await readFile(join(base,'.mcp.json'),'utf8')).mcpServers.phone_connection;
  assert.equal(server.command, '/bin/sh');
  assert.equal(server.cwd, '${PLUGIN_ROOT}');
  // A stub verifies path selection and command routing without starting any real services.
  const fake = join(root, '本机 Node 24');
  await writeFile(fake, '#!/bin/sh\nif [ "$1" = "-p" ]; then echo 24; else printf "%s" "$1"; fi\n', { mode: 0o755 });
  const options = { cwd: root, encoding: 'utf8', env: { PATH: '/usr/bin:/bin', CODEX_MCP_NODE_PATH: fake } };
  assert.equal(execFileSync(join(unpacked,'打开手机连接设置.command'), [], options), join(base,'desktop/daemon.mjs'));
  assert.equal(execFileSync(join(unpacked,'停止手机连接后台.command'), [], options), join(base,'scripts/stop-desktop-macos.mjs'));
  assert.equal(execFileSync(server.command, server.args, { ...options, cwd: base }), join(base,'desktop/mcp.mjs'));
  assert.throws(() => execFileSync(server.command, server.args, { ...options, cwd: base, stdio: 'pipe',
    env: { ...options.env, CODEX_MCP_NODE_PATH: 'relative/node' } }), /CODEX_MCP_NODE_PATH/);
});

test('Mac builds of one version never overwrite or import older artifacts', mac, async t => {
  const root = await workspace(t);
  const first = await buildMacDesktop(root);
  const sentinel = join(first.directory,plugin,'desktop','config.local.json');
  await writeFile(sentinel,'fixture');
  const second = await buildMacDesktop(root);
  assert.notEqual(first.directory,second.directory);
  assert.equal(await readFile(sentinel,'utf8'),'fixture');
  await assert.rejects(stat(join(second.directory,plugin,'desktop','config.local.json')), { code: 'ENOENT' });
  assert.ok(resolve(second.zip).startsWith(root + '/'));
});

test('Mac command owns one foreground manager, reopens without starting a gateway and exits cleanly',
  { ...mac, timeout: 15000 }, async t => {
    const root = await workspace(t);
    const { directory } = await buildMacDesktop(root);
    const data = join(root, '临时数据');
    const env = { ...process.env, CODEX_LAN_DATA_DIR: data, CODEX_LAN_MANAGER_PORT: '0', CODEX_MCP_NODE_PATH: process.execPath };
    const open = join(directory, '打开手机连接设置.command');
    const child = spawn(open, ['--no-browser'], { env, stdio: 'ignore' });
    const exited = once(child, 'exit');
    t.after(() => { if (child.exitCode === null && !child.signalCode) child.kill(); });
    const file = join(data, 'manager.local.json');
    let endpoint;
    for (let i = 0; i < 80 && !endpoint; i++) {
      await wait(50);
      const raw = await readFile(file, 'utf8').catch(error => {
        if (error.code !== 'ENOENT') throw error;
      });
      if (raw) endpoint = JSON.parse(raw);
    }
    assert.equal(endpoint?.pid, child.pid);
    const state = await adminCall(endpoint, '/api/status');
    assert.equal(state.foreground, true);
    assert.equal(state.gateway.running, false);
    assert.equal(state.config, null);
    execFileSync(open, ['--no-browser'], { env, stdio: 'pipe', timeout: 5000 });
    assert.equal(JSON.parse(await readFile(file, 'utf8')).pid, child.pid);
    execFileSync(join(directory, '停止手机连接后台.command'), [], { env, stdio: 'pipe', timeout: 5000 });
    assert.equal((await exited)[0], 0);
    for (const item of [file, join(data, 'manager.lock'), join(data, 'config.local.json')])
      await assert.rejects(stat(item), { code: 'ENOENT' });
  });
