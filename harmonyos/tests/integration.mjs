// Node adapter only, restricted to the throwaway server at 127.0.0.1.
// Fetch a public certificate with no HTTP request, verify QR pin, then use
// the pinned cert as the CA for HTTPS. Never send anything to a real host.
import { request } from 'node:https'
import { X509Certificate, randomUUID } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import assert from 'node:assert/strict'
import { ChatWindow, Gateway, invitation, selected, operationFor, recommendation, lines } from '../entry/src/main/ets/gateway/Protocol.ts'

let raw = ''
for await (const bytes of process.stdin) raw += bytes
const qr = invitation(raw)
const url = new URL(qr.address)
assert.equal(url.hostname, '127.0.0.1')
const publicInfo = execFileSync('openssl', ['s_client','-connect',url.host,'-servername','codex-lan.local'], {
  input:'', encoding:'utf8', timeout:5000, stdio:['pipe','pipe','ignore']
})
const ca = publicInfo.match(/-----BEGIN CERTIFICATE-----[\s\S]*?-----END CERTIFICATE-----/)[0]
const pin = new X509Certificate(ca).fingerprint256.replaceAll(':','').toLowerCase()
const gateway = new Gateway({
  async exchange(endpoint, path, body, token, id, remove) {
    if (endpoint.fingerprint !== pin) throw Error('pin mismatch')
    assert.equal(endpoint.address, qr.address)
    const binary = body instanceof ArrayBuffer
    const headers = { 'Content-Type': binary ? 'application/octet-stream' : 'application/json' }
    if (token) headers.Authorization = 'Bearer ' + token
    if (id) headers['Idempotency-Key'] = id
    return await new Promise((resolve,reject) => {
      const req = request(qr.address + path, { ca, servername:'codex-lan.local', agent:false, headers,
        method:remove?'DELETE':body?'POST':'GET', timeout:6000 }, res => {
        const chunks = []
        res.on('data', chunk=>chunks.push(chunk))
        res.on('end',()=>{
          const data = Buffer.concat(chunks)
          const file = path.startsWith('/v1/file?')
          resolve({status:res.statusCode, body:file?'':data.toString(),
            bytes:file?data.buffer.slice(data.byteOffset,data.byteOffset+data.byteLength):undefined})
        })
      })
      req.on('error', reject)
      req.on('timeout', () => req.destroy(Error('timeout')))
      req.end(binary?Buffer.from(body):body || undefined)
    })
  }
})
await assert.rejects(gateway.pair({...qr,fingerprint:'f'.repeat(64)}),/pin mismatch/)
const p = await gateway.pair(qr)
const catalog = await gateway.catalog(p)
assert.equal(catalog[0].id,'mobile-test')
assert.equal(operationFor(await gateway.history(p, 'history-only')), '')
await gateway.select(p, catalog[0].id)
const chat = new ChatWindow('mobile-test')
const first = chat.apply(await gateway.state(p, chat.version, true))
const hint = recommendation(first,'')
assert.ok(hint.includes('\n'))
assert.equal(recommendation(first,'草稿'),'')
const models = await gateway.models(p,first.id)
assert.equal(models.modelSelectionMode,'nextTurn')
assert.ok(models.models[1].efforts.includes('medium'))
assert.equal((await gateway.usage(p)).primary.remainingPercent,80)
assert.equal((await gateway.skills(p,first.id))[0].name,'demo')
const upload = await gateway.upload(p,first.id,'测试附件.txt',new TextEncoder().encode('hello').buffer)
assert.equal(upload.size,5)
await gateway.remove(p,first.id,upload)
p.pending = {id:randomUUID(), threadId:first.id, op:operationFor(first)}
assert.equal(await gateway.command(p,first,{op:'start',threadId:first.id,text:'回环验证',model:models.models[1].model,effort:'medium'}),'accepted')
assert.equal(await gateway.receipt(p),'accepted')
const delta = await gateway.state(p, chat.version, true)
assert.equal(delta.sync, 'delta')
const last = chat.apply(delta)
assert.equal(last.turns[0], first.turns[0])
assert.deepEqual(lines(last.turns.at(-1)).map(l=>l.text), ['回环验证','OK'])
assert.equal(recommendation(last,''),'')
assert.equal(last.model,models.models[1].model)
assert.equal(last.reasoningEffort,'medium')
if ((await gateway.directory(p)).canCreateThreads) {
  const open = async id=>{
    p.pending=undefined
    await gateway.select(p,id)
    return selected(await gateway.state(p),id)
  }
  const send = async (thread,body)=>{
    p.pending={id:randomUUID(),threadId:thread.id,op:body.op}
    assert.equal(await gateway.command(p,thread,{threadId:thread.id,...body}),'accepted')
    assert.equal(await gateway.receipt(p),'accepted')
    return selected(await gateway.state(p),thread.id)
  }
  const form = await open('attention-test')
  const answered = await send(form,{op:'answer',turnId:form.activeTurnId,requestId:form.questions[0].id,
    answers:{platform:{answers:['手机']}}})
  assert.equal(answered.questions.length,0)
  assert.equal(lines(answered.turns.at(-1)).at(-1).text,'已收到回答')
  const approval = await open('approval-test')
  const approved = await send(approval,{op:'approve',turnId:approval.activeTurnId,requestId:42,decision:'decline'})
  assert.equal(approved.approvals.length,0)
  assert.equal(lines(approved.turns.at(-1)).at(-1).text,'已收到决定')
  const rich = await open('rich-test')
  const rows = lines(rich.turns[0])
  assert.equal(rows[0].files[0].kind,'image')
  const png = await gateway.file(p,rich.id,rows[0].files[0])
  assert.equal(Buffer.from(png).subarray(1,4).toString(),'PNG')
  const choices = await gateway.models(p,rich.id)
  assert.ok(choices.models[0].efforts.includes('persistent'))
  assert.ok(choices.models[0].efforts.includes('ultra'))
  const persistent = await send(rich,{op:'start',text:'持续模式',model:rich.model,effort:'persistent'})
  assert.equal(persistent.reasoningEffort,'persistent')
  const legacy = await open('legacy-test')
  const speed = await gateway.models(p,legacy.id)
  assert.equal(speed.modelSelectionMode,undefined)
  assert.equal(speed.models[0].serviceTiers[0].id,'priority')
  assert.equal(speed.models[1].serviceTiers.length,0)
  const fast = await send(legacy,{op:'model',model:legacy.model,effort:'high',serviceTier:'priority'})
  assert.equal(fast.serviceTier,'priority')
  const changed = await send(fast,{op:'model',model:legacy.model,effort:'low'})
  assert.equal(changed.serviceTier,'priority')
  const normal = await send(changed,{op:'model',model:legacy.model,effort:'medium',serviceTier:'default'})
  assert.equal(normal.serviceTier,'default')
  assert.equal(normal.reasoningEffort,'medium')
  const running = await open('running-test')
  const queued = await send(running,{op:'queue',text:'排队'})
  const removed = await send(queued,{op:'queue-remove',messageId:queued.queuedMessages[0].id})
  assert.equal(removed.queuedMessages.length,0)
  const steer = await send(removed,{op:'steer',turnId:running.activeTurnId,text:'插话'})
  const stopped = await send(steer,{op:'interrupt',turnId:running.activeTurnId})
  assert.equal(stopped.activeTurnId,'')
  const compact = await send(stopped,{op:'compact'})
  assert.equal(lines(compact.turns.at(-1)).at(-1).text,'已压缩上下文')
  p.pending={id:randomUUID(),threadId:first.id,op:'new-thread'}
  const created = await gateway.create(p,'联调新会话')
  assert.equal(await gateway.receipt(p),'accepted')
  assert.equal((await open(created.id)).name,'联调新会话')
}
console.log('HarmonyOS shared protocol passed the loopback HTTPS gateway test.')
