import et from 'libcodexet.so'
import { util } from '@kit.ArkTS'
import { configFor, ETNetwork } from './ETConfig'
import { rcp } from '@kit.RemoteCommunicationKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { Endpoint, Transport, validEndpoint, WireReply } from './Protocol'

// Gateways have one self-signed certificate. Hash the whole DER leaf (not
// its public key). Reject unexpected chains instead of trusting a pinned CA.
async function matchesLeaf(context: rcp.ValidationContext, pin: string): Promise<boolean> {
  try {
    if (context.x509Certs.length !== 1) return false
    const leaf = context.x509Certs[0]
    const utc = new Date().toISOString().slice(0, 19)
    leaf.checkValidityWithDate(utc.split('-').join('').split('T').join('').split(':').join('') + 'Z')
    const encoded = await leaf.getEncoded()
    const hash = cryptoFramework.createMd('SHA256')
    await hash.update({ data: encoded.data })
    const bytes = (await hash.digest()).data
    let actual = ''
    for (let i = 0; i < bytes.length; i++) actual += bytes[i].toString(16).padStart(2, '0')
    return actual === pin
  } catch {
    return false
  }
}

export class HarmonyTransport implements Transport {
  private instance: string = ''
  private local: string = ''
  private key: string = ''
  private generation: number = 0

  release(): void {
    if (this.instance) et.stop(this.instance)
    this.instance = ''
    this.key = ''
    this.local = ''
  }

  private route(endpoint: Endpoint): string {
    if (!endpoint.viaET) return endpoint.address
    if (!endpoint.network || !et.available()) throw Error('此构建不支持内置 ET')
    const key = endpoint.fingerprint + endpoint.address + endpoint.network
    if (this.key === key && this.local) return this.local
    const id = 'codex-hm-' + util.generateRandomUUID()
    const port = et.reservePort()
    const config = configFor(JSON.parse(endpoint.network) as ETNetwork, endpoint.address, id, port)
    if (!et.start(config)) throw Error('组网启动失败')
    this.release()
    this.instance = id
    this.key = key
    this.local = 'https://127.0.0.1:' + port.toString()
    return this.local
  }

  private sessions: Set<rcp.Session> = new Set<rcp.Session>()
  private poll: rcp.Session | undefined = undefined
  private pollKey: string = ''

  close(): void {
    this.generation++
    this.poll = undefined
    this.pollKey = ''
    this.sessions.forEach((session: rcp.Session) => { session.close() })
    this.sessions.clear()
  }

  async exchange(endpoint: Endpoint, path: string, body: string | ArrayBuffer, token: string,
    operationId: string, remove: boolean = false): Promise<WireReply> {
    if (!validEndpoint(endpoint) || !path.startsWith('/v1/')) throw Error('无效的网关地址')
    const pin = endpoint.fingerprint
    const headers: rcp.RequestHeaders = { 'Content-Type': typeof body === 'string' ? 'application/json' : 'application/octet-stream', 'Accept-Encoding': 'identity' }
    if (token.length > 0) headers['Authorization'] = 'Bearer ' + token
    if (operationId.length > 0) headers['Idempotency-Key'] = operationId
    const route = this.route(endpoint)
    const target = route + path
    // Keep only the single sequential state stream warm. File transfers and
    // commands must not wait behind a long poll, or share its trust context.
    const pollKey = path.startsWith('/v1/state?') && !body && !remove ?
      route + '|' + endpoint.address + '|' + pin + '|' + token : ''
    const version = this.generation
    const request = body ? new rcp.Request(target, 'POST', headers, body) : new rcp.Request(target, remove ? 'DELETE' : 'GET', headers)
    // Isolate new connections from other computers, never forward authorisation to a redirect.
    const config: rcp.Configuration = {
      transfer: { autoRedirect: false, timeout: { connectMs: 5000, transferMs: 36000 } },
      proxy: 'no-proxy',
      security: { remoteValidation: (ctx: rcp.ValidationContext) => matchesLeaf(ctx, pin) }
    }
    // Wait for a new overlay on read-only discovery calls. Never replay a
    // POST or DELETE after an uncertain network failure.
    const attempts = endpoint.viaET && !body && !remove && ['/v1/threads', '/v1/info'].includes(path) ? 10 : 1
    const deadline = Date.now() + 16000
    for (let step = 0; step < attempts && version === this.generation; step++) {
      try { return await this.fetch(request, config, path, pollKey) } catch {
        if (step + 1 === attempts || Date.now() > deadline) break
        await new Promise<void>((done) => { setTimeout(() => done(), 650) })
      }
    }
    throw Error('无法连接电脑')
  }

  private async fetch(request: rcp.Request, config: rcp.Configuration, path: string, pollKey: string): Promise<WireReply> {
    if (pollKey && this.poll && this.pollKey !== pollKey) {
      if (this.sessions.delete(this.poll)) this.poll.close()
      this.poll = undefined
    }
    const session = (pollKey ? this.poll : undefined) ?? rcp.createSession({ requestConfiguration: config })
    if (pollKey) {
      this.pollKey = pollKey
      this.poll = session
    }
    this.sessions.add(session)
    let reuse = false
    try {
      const response = await session.fetch(request)
      reuse = !!pollKey && response.statusCode === 200
      if (path.startsWith('/v1/file?')) return { status: response.statusCode, bytes: response.body, body: '' }
      return { status: response.statusCode, body: response.toString() || '' }
    } finally {
      if (!reuse && this.sessions.delete(session)) {
        if (this.poll === session) {
          this.poll = undefined
          this.pollKey = ''
        }
        session.close()
      }
    }
  }
}
