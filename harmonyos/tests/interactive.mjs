// Start a private disposable sample gateway with the interactive fixtures.
// Do not attach to an existing --serve process used by the simulator.
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { createInterface } from 'node:readline'
import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'

const cwd = resolve(import.meta.dirname, '../..')
const env = { cwd, stdio: ['pipe','pipe','inherit'], timeout:60000 }
const server = spawn(process.execPath,['scripts/test-mobile-gateway.mjs','--serve'],env)
const exited = once(server,'exit')
try {
  const reader = createInterface(server.stdout)
  const [line] = await Promise.race([once(reader,'line'),exited.then(()=>{throw Error('Sample gateway stopped')})])
  reader.close()
  const {pairFile} = JSON.parse(line)
  assert.match(pairFile,/^[.]local[/\\]codex-lan-mobile-test-[a-zA-Z0-9]+[/\\]pair[.]local[.]json$/)
  const client = spawn(process.execPath,['harmonyos/tests/integration.mjs'],{ ...env,stdio:['pipe','inherit','inherit'] })
  const done = once(client,'exit')
  client.stdin.end(await readFile(resolve(cwd,pairFile)))
  assert.equal((await done)[0],0)
} finally {
  server.kill('SIGTERM')
  await exited
}
