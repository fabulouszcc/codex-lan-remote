import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { lstat, readFile } from 'node:fs/promises';
import { dirname } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';

const cwd = fileURLToPath(new URL('../',import.meta.url));
const run = (...args) => spawn(process.execPath,args,{cwd,stdio:['pipe','pipe','pipe'],timeout:30000});

test('simulator gateway keeps its invitation private and removes it on shutdown',
  {skip:process.platform === 'win32', timeout:45000}, async t=>{
    const service = run('scripts/test-mobile-gateway.mjs','--serve');
    const closed = once(service,'close');
    t.after(async()=>{
      if (service.exitCode == null && service.signalCode == null) service.kill('SIGTERM');
      await closed;
    });
    let log = '';
    for (const output of [service.stdout,service.stderr]) output.on('data',chunk=>{log+=chunk});
    const lines = createInterface({input:service.stdout});
    const {value} = await lines[Symbol.asyncIterator]().next();
    assert.ok(value, 'simulator did not start');
    const {pairFile,port} = JSON.parse(value);
    assert.match(pairFile,/^\.local\/codex-lan-mobile-test-[A-Za-z0-9]+\/pair\.local\.json$/);
    const path = new URL('../'+pairFile,import.meta.url);
    assert.equal((await lstat(dirname(fileURLToPath(path)))).mode & 0o777,0o700);
    assert.equal((await lstat(path)).mode & 0o777,0o600);
    const invite = await readFile(path,'utf8');
    const qr = JSON.parse(invite);
    assert.equal(qr.address,'https://127.0.0.1:'+port);
    assert.ok(Date.parse(qr.expiresAt)>Date.now());
    // Run the existing client with the same invitation a simulator receives.
    const client = run('harmonyos/tests/integration.mjs');
    const finished = once(client,'close');
    client.stdin.end(invite);
    assert.equal((await finished)[0],0,'test client did not complete a round trip');
    service.kill('SIGTERM');
    assert.equal((await closed)[0],0);
    assert.ok(!log.includes(qr.code) && !log.includes(qr.fingerprint));
    await assert.rejects(lstat(path),{code:'ENOENT'});
  });
