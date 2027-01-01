// Shared by the phone and Node contract tests. Never use a pair payload as a
// stored profile: it may contain the desktop's external EasyTier credentials.
export interface Endpoint {
  viaET?: boolean
  network?: string
  address: string
  fingerprint: string
}

export interface Invitation extends Endpoint {
  code: string
  expiresAt: string
}

export interface Operation {
  id: string
  threadId: string
  op: string
}

export interface Profile extends Endpoint {
  lanAddress?: string
  etAddress?: string
  networkKey?: string
  networkChunks?: number
  name: string
  token: string
  pending?: Operation
}

export interface ThreadName {
  id: string
  name: string
  groupId?: string
  groupName?: string
}

export interface FileRef {
  id: string
  kind: string
  name: string
  label?: string
  path?: string
}

export interface TimelineRow {
  type: string
  id?: string
  phase?: string
  delivery?: string
  completedAtMs?: number
  final?: boolean
  questions?: Question[]
  text?: string
  title?: string
  toolType?: string
  status?: string
  action?: string
  actionLabel?: string
  actionCount?: number
  activityGroup?: number
  activityLabel?: string
  quotes?: string[]
  agentName?: string
  input?: string
  output?: string
  files?: FileRef[]
}

export interface Option {
  label: string
  description?: string
}

export interface Question {
  id: string
  title: string
  options?: Option[]
  placeholder?: string
  isSecret?: boolean
  isOther?: boolean
}

export interface Form {
  id: string | number
  turnId: string
  kind: string
  questions: Question[]
  submitting?: boolean
  readOnly?: boolean
}

export interface Change { path: string; diff?: string }
export interface Approval {
  id: string | number
  turnId: string
  kind: string
  decisions: string[]
  submitting?: boolean
  command?: string
  reason?: string
  cwd?: string
  changes?: Change[]
}

export interface Queued { id: string; text: string; removable: boolean }
interface Attention { title?: string; reason?: string }
export interface ServiceTier { id: string }
export interface Model {
  model: string
  displayName?: string
  efforts: string[]
  defaultEffort: string
  serviceTiers?: ServiceTier[]
}
export interface ModelChoice { model: string; effort: string; serviceTier?: string }
export interface Models { models: Model[]; current?: ModelChoice; modelSelectionMode?: string }
export interface Limit { remainingPercent: number; windowDurationMins?: number; resetsAt?: number }
export interface Usage { available: boolean; stale?: boolean; primary?: Limit; secondary?: Limit }
export interface Skill { id: string; name: string; description?: string }
interface Commands { skills: Skill[] }
export interface Upload { id: string; name: string; kind: string; size: number }
export interface Answer { answers: string[] }
export interface Command {
  op: string
  threadId: string
  text?: string
  turnId?: string
  requestId?: string | number
  decision?: string
  answers?: Record<string, Answer>
  messageId?: string
  attachmentIds?: string[]
  skillId?: string
  model?: string
  effort?: string
  serviceTier?: string
}

export interface Turn {
  id: string
  status: string
  input?: string
  timeline?: TimelineRow[]
  agentMessages?: string[]
  failureReason?: string
  startedAtMs?: number
  durationMs?: number
}

interface Capabilities {
  start?: boolean
  steer?: boolean
  model?: boolean
  approvals?: boolean
  answer?: boolean
  queue?: boolean
  attachments?: boolean
  queueAttachments?: boolean
  skills?: boolean
  compact?: boolean
  interrupt?: boolean
}

interface Suggestion {
  turnId: string
  text: string
}

interface Activity {
  label?: string
  summary?: string
  persistent?: boolean
  startedAtMs?: number
}

export interface Thread extends ThreadName {
  turns: Turn[]
  turnOrder?: string[]
  model?: string
  reasoningEffort?: string
  serviceTier?: string
  writable: boolean
  ready: boolean
  historyReady?: boolean
  metadataOnly?: boolean
  activeTurnId?: string
  connectionMode?: string
  capabilities?: Capabilities
  modelSelectionMode?: string
  questions?: Form[]
  approvals?: Approval[]
  attentionRequests?: Attention[]
  queuedMessages?: Queued[]
  promptSuggestion?: Suggestion
  activity?: Activity
}

export interface Snapshot {
  version: number
  sync?: string
  baseVersion?: number
  desktopConnected: boolean
  threads: Thread[]
}

export interface Line {
  user: boolean
  replyId?: string
  phase?: string
  text: string
  files?: FileRef[]
  tools?: TimelineRow[]
  quotes?: string[]
}

interface PairBody {
  name: string
  code: string
  replaceToken?: string
}

interface PairResult {
  protocol: number
  token: string
  deviceName?: string
}

export interface Catalog { threads: ThreadName[]; canCreateThreads?: boolean }
interface SelectBody { threadId: string }
interface Selected { selected: string }
interface History { thread: Thread }
interface NewChat { baseThreadId: string; name: string }
interface Receipt {
  threadId?: string
  op?: string
  status: string
}
interface CommandResult { accepted?: boolean; notDelivered?: boolean }

export interface WireReply { status: number; body: string; bytes?: ArrayBuffer }
export interface Transport {
  exchange(endpoint: Endpoint, path: string, body: string | ArrayBuffer, token: string, operationId: string, remove?: boolean): Promise<WireReply>
}

export function validEndpoint(e: Endpoint): boolean {
  if (typeof e?.address !== 'string' || typeof e.fingerprint !== 'string' ||
    !new RegExp('^[a-f0-9]{64}$').test(e.fingerprint)) return false
  const parts = new RegExp('^https://([0-9]{1,3}(?:[.][0-9]{1,3}){3}):([1-9][0-9]{0,4})$').exec(e.address)
  if (!parts || Number(parts[2]) > 65535) return false
  const octets = parts[1].split('.')
  return octets.every((part: string) => Number(part) < 256 && Number(part).toString() === part) &&
    Number(octets[0]) > 0 && Number(octets[0]) < 224
}

function validPin(text: string): boolean {
  return typeof text === 'string' && new RegExp('^[a-f0-9]{64}$').test(text)
}

export function invitation(raw: string, now: number = Date.now()): Invitation {
  if (raw.length > 8192) throw Error('配对内容过长')
  const value: Invitation = JSON.parse(raw) as Invitation
  if (!value || typeof value.fingerprint !== 'string') throw Error('配对格式错误')
  const qr: Invitation = {
    address: value.address,
    fingerprint: value.fingerprint.toLowerCase().split(':').join(''),
    code: value.code,
    expiresAt: value.expiresAt
  }
  if (!validEndpoint(qr) || typeof qr.code !== 'string' || !new RegExp('^[0-9a-f]{32}$').test(qr.code) ||
    typeof qr.expiresAt !== 'string' || !(Date.parse(qr.expiresAt) > now)) {
    throw Error('请使用未过期的 HTTPS IPv4 配对文本')
  }
  return qr
}

export function lines(turn: Turn): Line[] {
  const rows: Line[] = []
  if (Array.isArray(turn.timeline)) {
    turn.timeline.forEach((row: TimelineRow, index: number) => {
      const files = row.files?.filter((f: FileRef) => validPin(f.id) && !!f.name)
      if ((row.type === 'user' || row.type === 'message') && (row.text || files?.length)) {
        const line: Line = { user: row.type === 'user', text: visibleText(row.text || '', files || []),
          files: files, quotes: row.quotes }
        if (!line.user && line.text && !files?.length && !row.quotes?.length && !row.questions?.length &&
          row.delivery !== 'async' && row.status !== 'failed' && row.status !== 'interrupted') {
          line.replyId = row.id || 'message:' + index
          line.phase = row.phase
        }
        rows.push(line)
      } else if (row.type === 'tool' && row.title && row.toolType) {
        const prior = rows[rows.length - 1]
        if (prior?.tools && sameGroup(prior.tools[0], row)) {
          prior.tools.push(row)
          prior.text = toolSummary(prior.tools)
          if (files?.length) prior.files = (prior.files || []).concat(files)
        } else {
          rows.push({ user: false, text: toolSummary([row]), tools: [row], files: files })
        }
      }
    })
  }
  if (!rows.length) {
    if (turn.input) rows.push({ user: true, text: turn.input })
    turn.agentMessages?.forEach((text: string, index: number) => {
      rows.push({ user: false, text: text, replyId: 'agent:' + index })
    })
  }
  if (turn.failureReason) rows.push({ user: false, text: turn.failureReason })
  else if (turn.status === 'interrupted') rows.push({user: false, text: '你已停止' +
    (turn.durationMs ? '，已用时 ' + elapsed(turn.durationMs) : '')})
  return rows
}

export function operationFor(thread?: Thread): string {
  if (!thread || thread.ready !== true || thread.writable !== true || thread.metadataOnly ||
    thread.connectionMode === 'offline' || thread.questions?.length ||
    thread.approvals?.length || thread.attentionRequests?.length) return ''
  if (thread.activeTurnId) return thread.capabilities?.steer === true ? 'steer' : ''
  return thread.capabilities?.start === true ? 'start' : ''
}

export function elapsed(ms: number): string {
  const seconds = Math.floor(Math.max(0, ms) / 1000)
  const days = Math.floor(seconds / 86400)
  const hours = Math.floor(seconds / 3600) % 24
  const mins = Math.floor(seconds / 60) % 60
  const rest = seconds % 60
  return ((days ? days + '天 ' : '') + (hours ? hours + '小时 ' : '') + (mins ? mins + '分钟 ' : '') +
    (rest || !seconds ? rest + '秒' : '')).trim()
}

export function recommendation(thread: Thread | undefined, draft: string): string {
  if (!thread || draft.length > 0 || operationFor(thread) !== 'start' || thread.queuedMessages?.length) return ''
  const last = thread.turns[thread.turns.length - 1]
  const hint = thread.promptSuggestion
  if (!hint || !last || last.status !== 'completed' || !last.id || last.id !== hint.turnId ||
    typeof hint.text !== 'string' || !hint.text.trim() || hint.text.length > 16000) return ''
  return hint.text
}

export function selected(state: Snapshot, id: string): Thread | undefined {
  const thread = state.threads.find((t: Thread) => t.id === id && !t.metadataOnly)
  if (!thread || !Array.isArray(thread.turns)) return undefined
  if (state.desktopConnected !== true) thread.ready = false
  return thread
}

// One window per selection, never shared between reconnects, profiles or
// read-only history. Deltas replace whole turns, never live permissions.
export class ChatWindow {
  version: number = -1
  private turns: Map<string, Turn> = new Map<string, Turn>()
  private id: string

  constructor(id: string) { this.id = id }

  private resync(): undefined {
    if (this.version < 0) throw Error('无法读取完整聊天')
    this.version = -1
    this.turns.clear()
    return undefined
  }

  apply(state: Snapshot): Thread | undefined {
    const thread = selected(state, this.id)
    if (!thread) throw Error('需要重新选择')
    const delta = state.sync === 'delta'
    const order = thread.turnOrder
    if (delta && (this.version < 0 || state.baseVersion !== this.version ||
      state.version < this.version || !Array.isArray(order))) return this.resync()
    const changed = new Map<string, Turn>()
    for (const turn of thread.turns) {
      if (!turn?.id || changed.has(turn.id)) return this.resync()
      changed.set(turn.id, turn)
    }
    if (delta && order) {
      const turns: Turn[] = []
      const next = new Map<string, Turn>()
      for (const id of order) {
        const turn = changed.get(id) || this.turns.get(id)
        if (!turn || next.has(id)) return this.resync()
        changed.delete(id)
        turns.push(turn)
        next.set(id, turn)
      }
      if (changed.size) return this.resync()
      thread.turns = turns
      this.turns = next
    } else {
      this.turns = changed
    }
    this.version = state.version
    return thread
  }
}

// A final packet can carry the entire answer and clear activeTurnId at once.
// Only a continuous, foreground subscription can start (or keep) a reveal.
export function revealTurn(previous: Thread | undefined, current: Thread, incremental: boolean): string {
  if (!incremental || !previous?.ready || !current.ready || !previous.historyReady || !current.historyReady ||
    previous.id !== current.id || previous.metadataOnly || current.metadataOnly ||
    previous.connectionMode === 'offline' || current.connectionMode === 'offline' ||
    current.questions?.length || current.approvals?.length || current.attentionRequests?.length) return ''
  const old = previous.turns[previous.turns.length - 1]
  const tail = current.turns[current.turns.length - 1]
  if (!tail?.id || old?.id !== tail.id || tail.failureReason ||
    (current.activeTurnId && current.activeTurnId !== tail.id)) return ''
  const running = old.status === 'inProgress' && previous.activeTurnId === old.id
  if (tail.status === 'inProgress') return running && current.activeTurnId === tail.id ? tail.id : ''
  return tail.status === 'completed' && (running || old.status === 'completed') ? tail.id : ''
}

export interface ReplyStart { prefix: string; at: number }
export interface DisplayRow { key: string; line: Line; start?: ReplyStart }
interface TurnRows { turn: Turn; rows: DisplayRow[] }

// Avoid reformatting the whole chat or serializing its tool bodies as
// ArkUI ForEach keys on every token. Keep only the current ordered window.
export class TimelineRows {
  private groups: Map<string, TurnRows> = new Map<string, TurnRows>()
  private nextKey: number = 0
  private order: Turn[] | undefined = undefined
  private liveTurn: string = ''

  clear(): void {
    this.groups.clear()
    this.order = undefined
    this.liveTurn = ''
  }

  update(turns: Turn[], revealId: string = ''): DisplayRow[] | undefined {
    const before = this.order
    const tail = turns[turns.length - 1]
    const live = tail?.id === revealId && (tail.status === 'inProgress' || tail.status === 'completed') &&
      !tail.failureReason ? revealId : ''
    if (before && live === this.liveTurn && before.length === turns.length &&
      turns.every((turn: Turn, i: number) => turn === before[i])) return undefined
    const next = new Map<string, TurnRows>()
    const result: DisplayRow[] = []
    for (const turn of turns) {
      const previous = this.groups.get(turn.id)
      const flush = this.liveTurn === turn.id && live !== turn.id
      const rows = previous && previous.turn === turn && !flush ? previous.rows :
        lines(turn).map((line: Line, i: number, all: Line[]): DisplayRow => {
          const prior = previous?.rows[i]
          // Keep the component and its display clock when a final packet
          // closes the turn. Repeated terminal snapshots may only retain it.
          const eligible = live === turn.id && previous && before?.[before.length - 1] === previous.turn &&
            all.length >= previous.rows.length && i === all.length - 1 && line.replyId
          const grow = eligible && previous && (previous.turn.status === 'inProgress' ||
            (turn.status === 'completed' && prior?.start && line.text === prior.line.text)) && (prior ?
            prior.line.replyId === line.replyId && (prior.line.phase === 'commentary') === (line.phase === 'commentary') &&
              line.text.startsWith(prior.line.text) :
            !previous.rows.some((old: DisplayRow) => old.line.replyId === line.replyId))
          if (prior && (!prior.start || grow) && prior.line.text === line.text &&
            JSON.stringify(prior.line) === JSON.stringify(line)) return prior
          if (grow && prior?.start) return {key: prior.key, line: line, start: prior.start}
          const row: DisplayRow = { key: (++this.nextKey).toString(), line: line }
          if (grow) row.start = {prefix: prior?.line.text || '', at: Date.now()}
          return row
        })
      next.set(turn.id, { turn: turn, rows: rows })
      rows.forEach((row: DisplayRow) => { result.push(row) })
    }
    this.order = turns
    this.liveTurn = live
    this.groups = next
    return result
  }
}

export function validProfile(profile: Profile): boolean {
  return validEndpoint(profile) && validPin(profile.token) && typeof profile.name === 'string' &&
    (!profile.pending || (validOperation(profile.pending) && profile.pending.threadId.length <= 128))
}

function validOperation(op: Operation): boolean {
  return !!op.threadId && ['start', 'steer', 'queue', 'queue-remove', 'interrupt', 'model', 'answer',
    'approve', 'compact', 'new-thread'].includes(op.op) &&
    new RegExp('^[a-zA-Z0-9-]{16,80}$').test(op.id)
}

interface RecordedAnswer { question: string; answer: string }

function visibleText(value: string, files: FileRef[]): string {
  const start = '<send_user_message_question_reply>'
  const end = '</send_user_message_question_reply>'
  const text = value.trim()
  if (text.startsWith(start) && text.endsWith(end)) {
    try {
      const list = JSON.parse(text.slice(start.length, -end.length)) as RecordedAnswer[]
      if (Array.isArray(list) && list.length && list.every((r: RecordedAnswer) =>
        typeof r.question === 'string' && typeof r.answer === 'string')) {
        return list.map((r: RecordedAnswer) => r.question + '\n' + r.answer).join('\n\n')
      }
    } catch {}
  }
  const marker = '## My request:'
  if (files.length && text.startsWith('# Files mentioned by the user:') && text.includes(marker)) {
    return text.slice(text.indexOf(marker) + marker.length).trim()
  }
  return value.trimEnd()
}

function sameGroup(first: TimelineRow, next: TimelineRow): boolean {
  if (first.activityGroup !== next.activityGroup || first.activityLabel !== next.activityLabel) return false
  if (first.toolType === 'imageView' || next.toolType === 'imageView') return first.toolType === next.toolType
  return !['subAgentActivity', 'imageGeneration'].includes(first.toolType || '') &&
    !['subAgentActivity', 'imageGeneration'].includes(next.toolType || '')
}

export function toolSummary(items: TimelineRow[]): string {
  const first = items[0]
  const running = items.some((r: TimelineRow) => r.status === 'inProgress' || r.status === 'running')
  if (first.toolType === 'imageView') return (running ? '正在查看 ' : '已查看 ') + items.length + ' 张图像'
  if (first.toolType === 'subAgentActivity') return '✿  ' + (first.agentName || '子代理') + ' ' +
    (first.action === 'completed' ? '已完成' : (first.title || ''))
  if (first.activityLabel) return first.activityLabel
  if (running) return '正在' + (items[items.length - 1].title || '使用工具')
  if (items.length === 1) return (first.title || '已使用工具') + (first.actionLabel ? ' · ' + first.actionLabel : '')
  return '已使用 ' + items.length + ' 个工具'
}

export function formAnswers(form: Form, values: string[]): Record<string, Answer> | undefined {
  if (!form.questions?.length || form.questions.length !== values.length) return undefined
  const result: Record<string, Answer> = {}
  for (let i = 0; i < form.questions.length; i++) {
    const question = form.questions[i]
    const value = values[i]
    if (!question.id || question.id === '__proto__' || Object.keys(result).includes(question.id) ||
      typeof value !== 'string' || !value.trim() || value.length > 16000 ||
      (question.options?.length && !question.isOther &&
        !question.options.some((o: Option) => o.label === value))) return undefined
    result[question.id] = { answers: [value] }
  }
  return result
}

function validUploadId(id: string): boolean {
  return typeof id === 'string' && new RegExp('^[a-f0-9-]{36}$').test(id)
}

// Recheck the current snapshot immediately before dispatch. The status may
// have changed while the local pending record was being saved.
export function canCommand(t: Thread | undefined, c: Command): boolean {
  if (!t?.ready || !t.writable || t.metadataOnly || t.connectionMode === 'offline' ||
    t.id !== c.threadId || !t.capabilities) return false
  const caps = t.capabilities
  if (c.op === 'interrupt') return caps.interrupt === true && !!t.activeTurnId && t.activeTurnId === c.turnId
  if (c.op === 'compact') return caps.compact === true && operationFor(t) === 'start'
  if (c.op === 'model') return caps.model === true && t.modelSelectionMode !== 'nextTurn' &&
    !!c.model && !!c.effort && (!c.serviceTier || ['priority', 'default'].includes(c.serviceTier))
  if (c.op === 'queue-remove') return caps.queue === true && !!t.queuedMessages?.some((row: Queued) =>
    row.id === c.messageId && row.removable === true)
  if ((c.op === 'approve' || c.op === 'answer') && (!t.activeTurnId || t.activeTurnId !== c.turnId)) return false
  if (c.op === 'approve') {
    const request = t.approvals?.find((r: Approval) => r.turnId === c.turnId && r.id === c.requestId)
    return caps.approvals === true && !!request && !request.submitting && !!c.decision &&
      ['accept', 'decline', 'cancel'].includes(c.decision) && request.decisions.includes(c.decision)
  }
  if (c.op === 'answer') {
    const form = t.questions?.find((r: Form) => r.turnId === c.turnId && r.id === c.requestId)
    const answers = c.answers
    if (!caps.answer || !form || form.readOnly || form.submitting || !answers ||
      Object.keys(answers).length !== form.questions.length) return false
    const fields = form.questions.map((q: Question) => answers[q.id]?.answers)
    return fields.every((field: string[]) => Array.isArray(field) && field.length === 1) &&
      !!formAnswers(form, fields.map((field: string[]) => field[0]))
  }
  if (c.op === 'queue') {
    if (!caps.queue || !t.activeTurnId || c.skillId || t.questions?.length || t.approvals?.length ||
      t.attentionRequests?.length) return false
  } else if (!['start', 'steer'].includes(c.op) || operationFor(t) !== c.op ||
    (c.op === 'steer' && t.activeTurnId !== c.turnId)) return false
  if (c.serviceTier !== undefined || ((c.model !== undefined || c.effort !== undefined) &&
    (c.op !== 'start' || !caps.model || t.modelSelectionMode !== 'nextTurn' || !c.model || !c.effort))) return false
  if (c.skillId && (!caps.skills || !validPin(c.skillId))) return false
  const ids = c.attachmentIds || []
  if (ids.length && (!caps.attachments || (c.op === 'queue' && !caps.queueAttachments) ||
    ids.length > 8 || new Set<string>(ids).size !== ids.length || !ids.every(validUploadId))) return false
  return typeof c.text === 'string' && c.text.length <= 16000 && (!!c.text.trim() || !!c.skillId || !!ids.length)
}

export class Gateway {
  private wire: Transport
  constructor(wire: Transport) { this.wire = wire }

  private async request(p: Profile, path: string, body: string = ''): Promise<string> {
    if (!validProfile(p)) throw Error('配对信息无效')
    const reply = await this.wire.exchange(p, path, body, p.token, '')
    if (reply.status !== 200) throw Error('网关未接受请求')
    return reply.body
  }

  async pair(qr: Invitation, previous?: Profile): Promise<Profile> {
    if (!validEndpoint(qr) || !(Date.parse(qr.expiresAt) > Date.now())) throw Error('配对已失效')
    const input: PairBody = { name: 'HarmonyOS', code: qr.code }
    if (previous) {
      if (!validProfile(previous) || previous.fingerprint !== qr.fingerprint || previous.pending) {
        throw Error('请先核对原电脑的发送记录')
      }
      input.replaceToken = previous.token
    }
    const reply = await this.wire.exchange(qr, '/v1/pair', JSON.stringify(input), '', '')
    if (reply.status !== 200) throw Error('配对失败')
    const result: PairResult = JSON.parse(reply.body) as PairResult
    if (result.protocol !== 1 || !validPin(result.token)) throw Error('网关返回的配对信息无效')
    return { address: qr.address, fingerprint: qr.fingerprint, token: result.token,
      name: (result.deviceName || 'Codex 电脑').slice(0, 60) }
  }

  async catalog(p: Profile): Promise<ThreadName[]> {
    return (await this.directory(p)).threads
  }

  async directory(p: Profile): Promise<Catalog> {
    const box: Catalog = JSON.parse(await this.request(p, '/v1/threads')) as Catalog
    if (!Array.isArray(box.threads)) throw Error('聊天目录不可用')
    box.threads = box.threads.filter((t: ThreadName) => !!t.id && typeof t.name === 'string')
    return box
  }
  async create(p: Profile, name: string): Promise<ThreadName> {
    const op = p.pending
    if (!validProfile(p) || !op || op.op !== 'new-thread' || name.length > 80) throw Error('新建请求无效')
    const body: NewChat = { baseThreadId: op.threadId, name: name.trim() }
    const reply = await this.wire.exchange(p, '/v1/threads/new', JSON.stringify(body), p.token, op.id)
    const thread = JSON.parse(reply.body) as ThreadName
    if (reply.status !== 200 || !thread.id) throw Error('未能确认新聊天')
    return thread
  }

  async models(p: Profile, id: string): Promise<Models> {
    const box = JSON.parse(await this.request(p, '/v1/models?threadId=' + encodeURIComponent(id))) as Models
    box.models = box.models.filter((m: Model) => !!m.model && !!m.efforts?.length)
    return box
  }

  async skills(p: Profile, id: string): Promise<Skill[]> {
    const box = JSON.parse(await this.request(p, '/v1/commands?threadId=' + encodeURIComponent(id))) as Commands
    return box.skills.filter((s: Skill) => !!s.name && validPin(s.id))
  }

  async usage(p: Profile): Promise<Usage> {
    return JSON.parse(await this.request(p, '/v1/usage')) as Usage
  }

  async file(p: Profile, id: string, file: FileRef): Promise<ArrayBuffer> {
    if (!validProfile(p) || !validPin(file.id)) throw Error('文件引用无效')
    const path = '/v1/file?threadId=' + encodeURIComponent(id) + '&id=' + file.id
    const reply = await this.wire.exchange(p, path, '', p.token, '')
    if (reply.status !== 200 || !reply.bytes || reply.bytes.byteLength > 33554432) throw Error('无法读取文件')
    return reply.bytes
  }

  async upload(p: Profile, id: string, name: string, data: ArrayBuffer): Promise<Upload> {
    if (!validProfile(p) || !id || !name || !data.byteLength || data.byteLength > 33554432) throw Error('文件无效')
    const path = '/v1/attachments?threadId=' + encodeURIComponent(id) + '&name=' + encodeURIComponent(name)
    const reply = await this.wire.exchange(p, path, data, p.token, '')
    const file = JSON.parse(reply.body) as Upload
    if (reply.status !== 200 || !validUploadId(file.id) || file.size !== data.byteLength) throw Error('上传未确认')
    return file
  }

  async remove(p: Profile, id: string, upload: Upload): Promise<void> {
    if (!validProfile(p) || !id || !validUploadId(upload.id)) throw Error('文件引用无效')
    const path = '/v1/attachments?threadId=' + encodeURIComponent(id) + '&id=' + upload.id
    const reply = await this.wire.exchange(p, path, '', p.token, '', true)
    if (reply.status !== 200) throw Error('未确认删除')
  }


  async select(p: Profile, id: string): Promise<void> {
    const body: SelectBody = { threadId: id }
    const result: Selected = JSON.parse(await this.request(p, '/v1/select', JSON.stringify(body))) as Selected
    if (!id || result.selected !== id) throw Error('电脑切换到其他聊天')
  }

  async history(p: Profile, id: string): Promise<Thread> {
    const result: History = JSON.parse(await this.request(p, '/v1/history?threadId=' + encodeURIComponent(id))) as History
    const thread = result.thread
    if (thread?.id !== id || !Array.isArray(thread.turns)) throw Error('历史不可用')
    thread.ready = false
    return thread
  }

  async state(p: Profile, after: number = -1, live: boolean = false): Promise<Snapshot> {
    let path = '/v1/state?delta=1'
    if (live) path += '&live=1'
    if (after >= 0) path += '&after=' + after.toString()
    const state: Snapshot = JSON.parse(await this.request(p, path)) as Snapshot
    if (!Number.isSafeInteger(state.version) || state.version < 0 || !Array.isArray(state.threads)) throw Error('状态不可用')
    return state
  }

  // The caller writes pending to Asset Store *before* this single attempt.
  // A transport error never causes the command to be replayed.
  async dispatch(p: Profile, t: Thread, text: string): Promise<string> {
    const op = p.pending
    if (!validProfile(p) || !op || op.threadId !== t.id || operationFor(t) !== op.op ||
      !text.trim() || text.length > 16000) throw Error('请核对聊天状态')
    const input: Command = { op: op.op, threadId: t.id, text: text }
    if (op.op === 'steer') input.turnId = t.activeTurnId
    return this.command(p, t, input)
  }

  async command(p: Profile, t: Thread, input: Command): Promise<string> {
    const op = p.pending
    if (!validProfile(p) || !op || op.threadId !== t.id || op.op !== input.op || !canCommand(t, input)) {
      throw Error('请核对聊天状态')
    }
    const body = JSON.stringify(input)
    const result = await this.wire.exchange(p, '/v1/command', body, p.token, op.id)
    // A proxy error page or an incomplete success body is not a receipt.
    // Keep the operation pending unless the gateway explicitly confirms it.
    try {
      const ack: CommandResult = JSON.parse(result.body) as CommandResult
      if (result.status === 200) return ack.accepted === true ? 'accepted' : 'unknown'
      return ack.notDelivered === true ? 'failed' : 'unknown'
    } catch {
      return 'unknown'
    }
  }

  async receipt(p: Profile): Promise<string> {
    const op = p.pending
    if (!op || !validOperation(op)) throw Error('无有效发送记录')
    const value: Receipt = JSON.parse(await this.request(p, '/v1/receipt?id=' + op.id)) as Receipt
    if (op.threadId !== value.threadId || op.op !== value.op) return 'unknown'
    return ['accepted', 'pending', 'failed'].includes(value.status) ? value.status : 'unknown'
  }
}
