import { buffer, util } from '@kit.ArkTS'
import { common } from '@kit.AbilityKit'
import { accessibility } from '@kit.AccessibilityKit'
import { deviceInfo } from '@kit.BasicServicesKit'
import { KeyboardAvoidMode } from '@kit.ArkUI'
import { image } from '@kit.ImageKit'
import { TaskReminder } from '../gateway/TaskReminder'
import { chooseFiles, readPicked, saveAs, decodeImage } from '../gateway/Media'
import { RequestCard } from './RequestCard'
import { Message } from './Message'
import { ModelMenu } from './ModelMenu'
import { modelLabel, effortLabel, menuLeft, menuWidth } from '../gateway/ModelPresentation'
import { ConversationRail, Anchor } from './ConversationRail'
import { ActivityClock } from './ActivityClock'
import { scanBarcode } from '@kit.ScanKit'
import { Gateway, Profile, Thread, ChatWindow, ThreadName, DisplayRow, TimelineRows, revealTurn, Operation, invitation,
  recommendation, operationFor, Usage, Limit, Model, ModelChoice, Command, Approval,
  Queued, Form, Skill, FileRef, Upload, canCommand } from '../gateway/Protocol'
import { HarmonyTransport } from '../gateway/HarmonyTransport'
import et from 'libcodexet.so'
import { ETNetwork, checkedNetwork, normalizeAddress, networkFromQR, checkInvitationNetwork } from '../gateway/ETConfig'
import { loadProfiles, saveConnection, saveProfile } from '../gateway/Vault'

Environment.envProp('colorMode', ColorMode.LIGHT)
// Store only the public certificate identifier here. All credentials use Asset Store.
PersistentStorage.persistProp('selectedComputer', '')

interface Shortcut { name: string; label: string }

interface ChatGroup {
  id: string
  name: string
  rows: ThreadName[]
}

@Entry
@Component
struct Index {
  @StorageProp('colorMode') mode: ColorMode = ColorMode.LIGHT
  @State private drawer: boolean = false
  @State private typing: boolean = false
  @State private computers: boolean = false
  @State private query: string = ''
  @State private folded: string[] = []
  @StorageLink('lanForeground') @Watch('visibilityChanged') foreground: boolean = true
  @State private names: string[] = []
  @StorageLink('selectedComputer') selectedComputer: string = ''
  @State private current: number = -1
  @State private page: string = 'home'
  @State private notice: string = ''
  @State private delivery: string = ''
  @State private busy: boolean = false
  @State private hasPending: boolean = false
  @State private importET: boolean = false
  @State private etOffered: boolean = false
  @State private viaET: boolean = false
  @State private etLanAddress: string = ''
  @State private etAddress: string = ''
  @State private etIP: string = ''
  @State private etName: string = ''
  @State private etSecret: string = ''
  @State private etPeers: string = ''
  @State private netNotice: string = ''
  @State private etAdvanced: boolean = false
  @State private pairingText: string = ''
  @State private catalog: ThreadName[] = []
  @State private chat: string = ''
  @State private title: string = ''
  @State private thread: Thread | undefined = undefined
  @State private messages: DisplayRow[] = []
  private timelineRows: TimelineRows = new TimelineRows()
  private scrollTimer: number = -1
  @State private draft: string = ''
  @State private suggestion: string = ''
  @State private canCreate: boolean = false
  @State private sheet: string = ''
  @State private sheetStatus: string = ''
  @State private newName: string = ''
  @State private baseId: string = ''
  @State private models: Model[] = []
  @State private nextOnly: boolean = false
  @State private desktopModel: ModelChoice = { model: '', effort: '' }
  @State private viewportWidth: number = 360
  @State private viewportX: number = 0
  @State private viewportY: number = 0
  @State private modelRight: number = 0
  @State private modelTop: number = 0
  private pickerSession: number = -1
  @State private next: ModelChoice | undefined = undefined
  @State private limits: Usage | undefined = undefined
  @State private skills: Skill[] = []
  @State private skill: Skill | undefined = undefined
  @State private uploads: Upload[] = []
  @State private remind: boolean = false
  @State private photo: image.PixelMap | undefined = undefined
  @State private file: FileRef | undefined = undefined
  @State private preview: string = ''
  @State private zoom: number = 1
  private zoomStart: number = 1
  private modalEpoch: number = 0
  private nextChoices: Map<string, ModelChoice> = new Map<string, ModelChoice>()
  private staged: Map<string, Upload[]> = new Map<string, Upload[]>()
  private thumbnails: Map<string, image.PixelMap> = new Map<string, image.PixelMap>()
  private fileWaiters: Array<() => void> = []
  private activeReads: number = 0
  private chosenSkills: Map<string, Skill> = new Map<string, Skill>()
  private submitting: Map<string, Command> = new Map<string, Command>()
  private reminders: TaskReminder = new TaskReminder()
  @State private following: boolean = true
  @State private anchorPosition: number = 0
  @State private anchors: Anchor[] = []
  private hintScroller: Scroller = new Scroller()
  private editorId: string = 'composerEditor'
  private hintKey: string = ''
  private profiles: Profile[] = []
  private drafts: Map<string, string> = new Map<string, string>()
  private transport: HarmonyTransport = new HarmonyTransport()
  private api: Gateway = new Gateway(this.transport)
  private epoch: number = 0
  private timer: number = -1
  private receiptTimer: number = -1
  private scroller: Scroller = new Scroller()

  private dark(): boolean { return this.mode === ColorMode.DARK }
  private ink(): string { return this.dark() ? '#F3F3F3' : '#202020' }
  private muted(): string { return this.dark() ? '#AAA9AD' : '#66666B' }
  private accent(): string { return this.dark() ? '#96BCFF' : '#185ABB' }
  private canvas(): string { return this.dark() ? '#181818' : '#FFFFFF' }
  private panel(): string { return this.dark() ? '#202020' : '#FAFAFA' }
  private field(): string { return this.dark() ? '#2D2D2D' : '#EDEDED' }
  private usingHint(): boolean { return !!this.suggestion && !this.typing }

  aboutToAppear(): void {
    // Shrink the chat viewport, keeping the composer actions above the IME.
    this.getUIContext().setKeyboardAvoidMode(KeyboardAvoidMode.RESIZE)
    this.restore()
  }
  aboutToDisappear(): void { this.stop(); this.transport.release() }

  private stop(): void {
    if (this.sheet === 'model') this.closeSheet()
    this.epoch++
    clearTimeout(this.timer)
    clearTimeout(this.receiptTimer)
    clearTimeout(this.scrollTimer)
    this.timelineRows.clear()
    this.reminders.end()
    this.transport.close()
    this.thread = undefined
    this.suggestion = ''
    this.hintKey = ''
  }

  private visibilityChanged(): void {
    if (!this.foreground) {
      if (this.remind && !this.busy && this.page === 'chat' &&
        this.reminders.begin(this.thread, () => { this.stop() })) return
      this.stop()
      this.parseInvitation('')
      this.notice = '已暂停同步'
    } else if (!this.busy) {
      if (this.page === 'chat') this.connect()
      else if (this.page === 'home') this.restore()
    }
  }

  private async restore(): Promise<void> {
    if (this.busy) return
    this.busy = true
    try {
      const previous = this.profiles[this.current]?.fingerprint || this.selectedComputer
      this.profiles = await loadProfiles()
      this.names = this.profiles.map((p: Profile) => p.name)
      const index = this.profiles.findIndex((p: Profile) => p.fingerprint === previous)
      this.notice = ''
      if (this.profiles.length > 0 && this.foreground) this.choose(index < 0 ? 0 : index)
    } catch {
      this.notice = '无法读取安全存储，请解锁后重试'
    } finally { this.busy = false }
  }

  private parseInvitation(value: string): void {
    this.pairingText = value
    this.importET = false
    this.etOffered = et.available() && networkFromQR(value) !== undefined
  }

  private networkSettings(): void {
    if (this.busy || this.current < 0) return
    this.closeSheet()
    const p = this.profiles[this.current]
    this.viaET = p.viaET === true
    this.etLanAddress = (p.lanAddress || (p.viaET ? '' : p.address)).replace('https://', '')
    this.etAddress = (p.etAddress || p.address).replace('https://', '')
    const previous = p.network ? JSON.parse(p.network) as ETNetwork : undefined
    this.etName = previous?.name || ''
    this.etSecret = previous?.secret || ''
    this.etPeers = previous?.peers || 'tcp://public.easytier.cn:11010'
    this.etIP = previous?.cidr || ''
    this.etAdvanced = false
    this.netNotice = ''
    this.sheet = 'network'
  }

  private async changeNetwork(): Promise<void> {
    if (this.busy || this.current < 0) return
    const original = this.profiles[this.current]
    const candidate = JSON.parse(JSON.stringify(original)) as Profile
    const wire = new HarmonyTransport()
    this.busy = true
    this.netNotice = '正在验证电脑身份…'
    try {
      candidate.address = normalizeAddress(this.viaET ? this.etAddress : this.etLanAddress)
      candidate.viaET = this.viaET
      if (this.viaET) {
        const previous = candidate.network ? JSON.parse(candidate.network) as ETNetwork : undefined
        const net: ETNetwork = { name:this.etName, secret:this.etSecret, peers:this.etPeers,
          dhcp:!this.etIP.trim(), cidr:this.etIP.trim() || undefined,
          networkCidr:original.etAddress === candidate.address ? previous?.networkCidr : undefined }
        candidate.network = JSON.stringify(checkedNetwork(net, candidate.address))
        candidate.etAddress = candidate.address
        if (!original.viaET) candidate.lanAddress = original.address
      } else {
        candidate.lanAddress = candidate.address
      }
      await new Gateway(wire).directory(candidate)
      if (!this.foreground || this.profiles[this.current] !== original) return
      await saveConnection(candidate, original)
      this.profiles[this.current] = candidate
      this.transport.release()
      this.choose(this.current)
    } catch {
      this.netNotice = '验证失败，当前连接已保留。请核对地址、组网配置和电脑服务。'
    } finally {
      wire.close()
      wire.release()
      this.busy = false
    }
  }

  @Builder
  private networkForm() {
    Column({space: 12}) {
      Row({space: 4}) {
        ForEach(['局域网直连', '内置 ET'], (title: string, index: number) => {
          Button(title).layoutWeight(1).height(40).fontSize(15)
            .backgroundColor(this.viaET === (index === 1) ? this.ink() : this.field())
            .fontColor(this.viaET === (index === 1) ? this.canvas() : this.ink())
            .onClick(() => { this.viaET = index === 1; this.netNotice = '' })
        })
      }.width('100%')
      this.caption(() => this.viaET ? '只转发这台电脑的聊天流量，不占用系统 VPN。' : '可使用局域网，或手机已加入的虚拟网络。')
      TextInput({ text:this.viaET ? this.etAddress : this.etLanAddress, placeholder:'电脑 IPv4 地址和端口' })
        .fontColor(this.ink()).backgroundColor(this.field()).height(48)
        .onChange((value:string) => { if (this.viaET) this.etAddress = value; else this.etLanAddress = value })
      if (this.viaET && et.available()) {
        TextInput({ text:this.etName, placeholder:'组网名称' }).height(48).fontColor(this.ink())
          .backgroundColor(this.field()).onChange((value:string) => this.etName = value)
        TextInput({ text:this.etSecret, placeholder:'组网密码' }).type(InputType.Password).showPasswordIcon(false)
          .height(48).fontColor(this.ink()).backgroundColor(this.field()).onChange((value:string) => this.etSecret = value)
        Text(this.etAdvanced ? '收起高级设置' : '高级设置  ›').fontColor(this.accent()).height(38)
          .onClick(() => this.etAdvanced = !this.etAdvanced)
        if (this.etAdvanced) {
          TextArea({ text:this.etPeers, placeholder:'组网节点，每行一个' }).height(78)
            .fontColor(this.ink()).backgroundColor(this.field()).onChange((value:string) => this.etPeers = value)
          Text('使用官方节点').fontColor(this.accent()).height(36)
            .onClick(() => this.etPeers = 'tcp://public.easytier.cn:11010')
          TextInput({ text:this.etIP, placeholder:'手机虚拟地址，留空自动分配' }).height(48)
            .fontColor(this.ink()).backgroundColor(this.field()).onChange((value:string) => this.etIP = value)
        }
      } else if (this.viaET) {
        this.caption(() => '此构建未包含内置 ET。已入网可直接填写电脑虚拟地址。')
      }
      if (this.netNotice) { this.caption(() => this.netNotice) }
      Button('验证并切换').width('100%').height(48).fontColor(this.canvas()).backgroundColor(this.ink())
        .enabled(!this.viaET || et.available()).onClick(() => this.changeNetwork())
    }.enabled(!this.busy).padding(8).width('100%').alignItems(HorizontalAlign.Start)
  }

  private async scan(): Promise<void> {
    if (this.busy) return
    this.busy = true
    this.parseInvitation('')
    try {
      const context = this.getUIContext().getHostContext()
      if (!context) throw Error('无法获取扫码窗口')
      const result = await scanBarcode.startScanForResult(context)
      const qr = invitation(result.originalValue)
      checkInvitationNetwork(result.originalValue)
      this.parseInvitation(result.originalValue)
      this.notice = '已识别 ' + qr.address + '，请核对后配对'
    } catch {
      this.notice = '未获取有效配对码，可重新扫码或粘贴配对信息'
    } finally { this.busy = false }
  }

  private async pair(): Promise<void> {
    if (this.busy) return
    this.busy = true
    const raw = this.pairingText.trim()
    const settings = this.importET ? networkFromQR(raw) : undefined
    this.parseInvitation('')
    this.notice = '正在验证电脑身份…'
    try {
      const qr = invitation(raw)
      checkInvitationNetwork(raw)
      const old = this.profiles.findIndex((p: Profile) => p.fingerprint === qr.fingerprint)
      if (old >= 0 && this.profiles[old].pending) {
        this.notice = '请先在原电脑核对待确认的发送记录'
        return
      }
      const previous = this.profiles[old]
      if (settings) {
        qr.viaET = true
        qr.network = JSON.stringify(settings)
        const info = await this.transport.exchange(qr, '/v1/info', '', '', '')
        if (info.status !== 200) throw Error('组网未就绪')
      }
      const p = await this.api.pair(qr, previous)
      p.network = qr.network || previous?.network
      p.viaET = !!settings
      p.etAddress = settings ? p.address : previous?.etAddress
      p.lanAddress = settings ? (previous?.lanAddress || (previous?.viaET ? undefined : previous?.address)) : p.address
      await saveConnection(p, previous)
      if (old < 0) this.profiles.push(p)
      else this.profiles[old] = p
      this.names = this.profiles.map((row: Profile) => row.name)
      this.choose(old < 0 ? this.profiles.length - 1 : old)
    } catch {
      if (settings) this.transport.release()
      this.notice = '未能配对。请检查配对文本、过期时间、证书和网络'
    } finally { this.busy = false }
  }

  private async choose(index: number): Promise<void> {
    this.stop()
    this.closeDrawer()
    this.query = ''
    this.closeSheet()
    this.canCreate = false
    this.current = index
    this.page = 'home'
    this.catalog = []
    this.chat = ''
    this.messages = []
    this.anchors = []
    this.delivery = ''
    const p = this.profiles[index]
    this.selectedComputer = p.fingerprint
    if (!p.viaET) this.transport.release()
    this.hasPending = !!p.pending
    const session = this.epoch
    this.notice = '正在读取聊天…'
    try {
      const directory = await this.api.directory(p)
      const catalog = directory.threads
      if (session !== this.epoch) return
      this.canCreate = directory.canCreateThreads === true
      this.catalog = catalog
      this.notice = catalog.length === 0 ? '暂无可用聊天' : ''
    } catch {
      if (session === this.epoch) this.notice = '无法连接，请检查网关地址、配对和网络'
    }
  }

  private open(row: ThreadName): void {
    this.closeDrawer()
    if (this.page === 'chat' && this.chat === row.id) return
    this.page = 'chat'
    this.following = true
    this.chat = row.id
    this.next = this.nextChoices.get(this.draftKey())
    this.uploads = this.staged.get(this.draftKey()) || []
    this.skill = this.chosenSkills.get(this.draftKey())
    this.title = row.name
    this.anchorPosition = 0
    this.messages = []
    this.anchors = []
    this.draft = this.drafts.get(this.draftKey()) ?? ''
    this.delivery = ''
    this.connect()
  }

  private draftKey(): string {
    return this.profiles[this.current].fingerprint + ':' + this.chat
  }

  private setDraft(value: string): void {
    this.draft = value
    if (value) this.drafts.set(this.draftKey(), value)
    else this.drafts.delete(this.draftKey())
    this.refreshHint()
  }

  private refreshHint(): void {
    const next = this.hasPending || this.busy || this.uploads.length || this.skill ? '' : recommendation(this.thread, this.draft)
    const key = next ? this.chat + ':' + this.thread?.promptSuggestion?.turnId : ''
    if (this.hintKey === key && this.suggestion === next) return
    this.hintKey = key
    this.suggestion = next
    if (next) {
      const session = this.epoch
      setTimeout(() => {
        if (session === this.epoch && this.hintKey === key && this.suggestion === next) {
          this.hintScroller.scrollEdge(Edge.Top)
        }
      }, 50)
    }
  }

  private followBottom(): void {
    if (!this.following || !this.foreground) return
    const session = this.epoch
    clearTimeout(this.scrollTimer)
    this.scrollTimer = setTimeout(() => {
      if (session === this.epoch && this.following && this.foreground) this.scroller.scrollEdge(Edge.Bottom)
    }, 16)
  }

  private reduceMotion(): boolean {
    try {
      return (deviceInfo.sdkApiVersion >= 23 && accessibility.isAnimationReduceEnabledSync()) ||
        accessibility.isOpenTouchGuideSync()
    } catch { return false }
  }

  private renderThread(t: Thread, incremental: boolean = false): void {
    const candidate = revealTurn(this.thread, t, incremental && this.foreground && this.following)
    const rows = this.timelineRows.update(t.turns, candidate && !this.reduceMotion() ? candidate : '')
    if (rows) {
      const anchors: Anchor[] = []
      rows.forEach((row: DisplayRow, i: number) => {
        const r = row.line
        if (r.user) anchors.push({index: i, text: r.text.slice(0, 300) || r.files?.[0]?.name || '图片', response: ''})
        else if (anchors.length && !r.tools && r.text) anchors[anchors.length - 1].response = r.text.slice(0, 300)
      })
      this.anchors = anchors
      const tailChanged = this.messages.length !== rows.length ||
        this.messages[this.messages.length - 1]?.key !== rows[rows.length - 1]?.key
      this.messages = rows
      if (tailChanged && rows.length > 0) this.followBottom()
    }
    this.thread = t
    if (t.ready && !t.metadataOnly && t.modelSelectionMode !== 'nextTurn' && this.next) {
      this.nextChoices.delete(this.draftKey())
      this.next = undefined
    }
    this.refreshHint()
  }

  private async connect(retryMs: number = 750): Promise<void> {
    this.stop()
    if (!this.foreground || this.page !== 'chat') return
    const session = this.epoch
    const p = this.profiles[this.current]
    const id = this.chat
    const window = new ChatWindow(id)
    let historyAllowed = true
    this.notice = '正在同步…'
    try {
      await this.api.select(p, id)
      if (session !== this.epoch) return
      let triedHistory = false
      while (session === this.epoch) {
        const state = await this.api.state(p, window.version, this.foreground)
        if (session !== this.epoch) return
        const t = window.apply(state)
        if (!t) {
          this.thread = undefined
          this.refreshHint()
          continue
        }
        clearTimeout(this.receiptTimer)
        retryMs = 750
        if (!this.foreground) {
          const completed = this.reminders.finished(t)
          if (completed || !t.ready) {
            this.reminders.end(completed)
            this.stop()
            return
          }
          continue
        }
        if (t.ready || t.turns.length > 0) {
          historyAllowed = false
          this.renderThread(t, state.sync === 'delta')
        }
        if (t.ready) {
          this.notice = !t.writable ? '实时 · 只读' : t.activeTurnId ?
            t.activity?.label || '正在运行' : '实时 · 已连接'
        } else {
          this.thread = undefined
          this.refreshHint()
          if (historyAllowed && !triedHistory) {
            triedHistory = true
            // A slow archive must neither delay a live update nor replace one.
            this.api.history(p, id).then((saved: Thread) => {
              if (session !== this.epoch || !historyAllowed || !this.foreground) return
              this.renderThread(saved)
              if (this.messages.length) this.notice = '仅可查看历史 · 等待桌面'
            }).catch(() => {})
          }
          this.notice = this.messages.length ? '仅可查看历史 · 等待桌面' : '等待桌面连接'
        }
      }
    } catch {
      if (session !== this.epoch) return
      clearTimeout(this.receiptTimer)
      historyAllowed = false
      this.thread = undefined
      this.refreshHint()
      if (!this.foreground) { this.stop(); return }
      this.notice = '连接中断 · 暂停发送，正在重试'
      this.timer = setTimeout(() => {
        if (session === this.epoch) this.connect(Math.min(6000, retryMs * 2))
      }, retryMs)
    }
  }

  private async settle(p: Profile, result: string, submitted?: Thread): Promise<void> {
    if (result !== 'accepted' && result !== 'failed' && result !== 'forget') {
      this.delivery = result === 'pending' ? '电脑正在接收' : '结果未知，请核对原聊天'
      return
    }
    const pending = p.pending
    if (!pending) return
    const clean = JSON.parse(JSON.stringify(p)) as Profile
    clean.pending = undefined
    await saveProfile(clean)
    this.profiles[this.current] = clean
    this.hasPending = false
    const sent = this.submitting.get(pending.id)
    this.submitting.delete(pending.id)
    if (result === 'accepted' && sent && ['start', 'steer', 'queue'].includes(sent.op)) {
      const key = p.fingerprint + ':' + pending.threadId
      if (this.drafts.get(key) === sent.text) this.drafts.delete(key)
      this.staged.get(key)?.forEach((item: Upload) => { this.thumbnails.delete(item.id) })
      this.staged.delete(key)
      this.chosenSkills.delete(key)
      if (sent.op === 'start') this.nextChoices.delete(key)
      if (this.chat === pending.threadId) {
        if (this.draft === sent.text) this.setDraft('')
        this.uploads = []
        this.skill = undefined
        if (sent.op === 'start') this.next = undefined
        if (this.foreground && !this.following) this.scroller.scrollEdge(Edge.Bottom)
        this.following = true
      }
    }
    this.delivery = result === 'accepted' ? '电脑已接收' : result === 'failed' ? '未发出，已保留草稿' : '已关闭记录'
    if (pending.op === 'model' && this.sheet === 'model' && this.thread?.ready) {
      // The desktop pushes a new snapshot when a legacy model change applies.
      // Keep the anchored controls mounted while waiting for that snapshot.
      if (result === 'accepted') this.delivery = ''
    } else if (pending.op !== 'new-thread' && pending.threadId === this.chat && this.page === 'chat' && this.foreground) {
      if (!this.thread?.ready) this.connect()
      else if (result === 'accepted' && submitted === this.thread) {
        // Keep the pending long poll and image downloads. Hide old controls
        // until the next live state; older gateways may not wake a waiter.
        const session = this.epoch
        this.thread = undefined
        this.receiptTimer = setTimeout(() => {
          if (session === this.epoch && this.foreground && !this.thread) this.connect()
        }, 1500)
      }
    }
  }

  private async submit(command: Command): Promise<boolean> {
    const t = this.thread
    const p = this.profiles[this.current]
    if (this.busy || !this.foreground || !t || t.id !== this.chat || p.pending || !canCommand(t, command)) return false
    this.busy = true
    const epoch = this.epoch
    const op: Operation = { id: util.generateRandomUUID(), threadId: this.chat, op: command.op }
    p.pending = op
    this.delivery = '提交中…'
    try {
      await saveProfile(p)
      this.hasPending = true
      if (epoch !== this.epoch || !this.foreground || !this.thread || !canCommand(this.thread, command) ||
        (op.op === 'answer' && JSON.stringify(t.questions) !== JSON.stringify(this.thread.questions)) ||
        (op.op === 'approve' && JSON.stringify(t.approvals) !== JSON.stringify(this.thread.approvals)) ||
        this.thread.activeTurnId !== t.activeTurnId) {
        await this.settle(p, 'failed')
        return false
      }
      if (['start', 'steer', 'queue'].includes(command.op)) this.submitting.set(op.id, command)
      const submitted = this.thread
      const status = await this.api.command(p, submitted, command)
      await this.settle(p, status, submitted)
      return status === 'accepted'
    } catch {
      if (!this.hasPending) p.pending = undefined
      this.delivery = this.hasPending ? '发送结果待确认，请核对回执' : '安全存储不可用，未发出'
      return false
    } finally { this.busy = false; this.refreshHint() }
  }

  private outgoing(queue: boolean = false): Command {
    const op = queue ? 'queue' : operationFor(this.thread)
    const command: Command = { op: op, threadId: this.chat, text: this.draft }
    if (op === 'steer') command.turnId = this.thread?.activeTurnId
    if (op === 'start' && this.next) {
      command.model = this.next.model
      command.effort = this.next.effort
    }
    if (this.uploads.length) command.attachmentIds = this.uploads.map((u: Upload) => u.id)
    if (this.skill) command.skillId = this.skill.id
    return command
  }

  private canSend(queue: boolean = false): boolean {
    return this.foreground && !this.busy && !this.hasPending && canCommand(this.thread, this.outgoing(queue))
  }

  private confirmCommand(title: string, message: string, c: Command): void {
    if (this.busy || this.hasPending || !canCommand(this.thread, c)) return
    const session = this.epoch
    this.getUIContext().showAlertDialog({
      title: title, message: message,
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '确认', action: () => { if (session === this.epoch) this.submit(c) } }
    })
  }

  private async createChat(): Promise<void> {
    const p = this.profiles[this.current]
    const base = this.catalog.find((row: ThreadName) => row.id === this.baseId)
    if (!this.canCreate || !base || this.busy || !this.foreground || p.pending) return
    this.busy = true
    const session = this.epoch
    p.pending = { id: util.generateRandomUUID(), threadId: base.id, op: 'new-thread' }
    try {
      await saveProfile(p)
      this.hasPending = true
      if (session !== this.epoch || !this.foreground) {
        await this.settle(p, 'failed')
        return
      }
      const created = await this.api.create(p, this.newName)
      if (!created.name) created.name = this.newName.trim() || '新聊天'
      created.groupName = base.groupName
      created.groupId = base.groupId
      await this.settle(p, 'accepted')
      this.closeSheet()
      if (!this.catalog.some((row: ThreadName) => row.id === created.id)) this.catalog.unshift(created)
      this.open(created)
    } catch {
      if (!this.hasPending) p.pending = undefined
      this.closeSheet()
      this.closeDrawer()
      this.delivery = this.hasPending ? '新聊天结果待确认，请核对回执' : '无法安全保存请求，未新建聊天'
    } finally { this.busy = false }
  }

  private closeSheet(): void {
    this.modalEpoch++
    this.sheet = ''
    this.etName = ''
    this.etSecret = ''
    this.etPeers = ''
    this.sheetStatus = ''
    this.photo = undefined
    this.file = undefined
    this.preview = ''
    this.zoom = 1
  }

  private async showMenu(kind: string): Promise<void> {
    if (this.busy || this.current < 0) return
    this.closeSheet()
    if (kind === 'model') this.nextOnly = this.thread?.modelSelectionMode === 'nextTurn'
    this.sheet = kind
    const seq = this.modalEpoch
    const p = this.profiles[this.current]
    const t = this.thread
    if (kind === 'create') {
      this.newName = ''
      this.baseId = this.chat || this.catalog[0]?.id || ''
      return
    }
    if (kind === 'queue' || kind === 'search' || kind === 'status' || kind === 'help') return
    this.sheetStatus = '正在读取…'
    try {
      if (kind === 'model' && t) {
        if (this.hasPending || !t.ready || !t.capabilities?.model) { this.closeSheet(); return }
        this.pickerSession = this.epoch
        const box = await this.api.models(p, t.id)
        if (seq !== this.modalEpoch) return
        if (!this.thread?.ready || !this.thread.capabilities?.model || this.thread.id !== t.id ||
          this.pickerSession !== this.epoch) { this.closeSheet(); return }
        this.models = box.models
        this.nextOnly = t.modelSelectionMode === 'nextTurn'
        this.desktopModel = {
          model: (this.nextOnly ? t.model : box.current?.model) || t.model || '',
          effort: (this.nextOnly ? t.reasoningEffort : box.current?.effort) || t.reasoningEffort || '',
          serviceTier: (this.nextOnly ? t.serviceTier : box.current?.serviceTier) || t.serviceTier || 'default'
        }
        if (!this.models.length) { this.sheetStatus = '电脑没有提供可用模型'; return }
      } else if (kind === 'usage') {
        const usage = await this.api.usage(p)
        if (seq !== this.modalEpoch) return
        this.limits = usage
        if (!usage.available) { this.sheetStatus = '当前账号暂无可用用量信息'; return }
      } else if (kind === 'skills') {
        const skills = await this.api.skills(p, this.chat)
        if (seq !== this.modalEpoch) return
        this.skills = skills
        if (!skills.length) { this.sheetStatus = '当前项目暂无可用技能'; return }
      }
      this.sheetStatus = ''
    } catch {
      if (seq === this.modalEpoch) this.sheetStatus = '无法从电脑读取，请稍后重试'
    }
  }

  private async saveModel(choice?: ModelChoice): Promise<boolean> {
    const t = this.thread
    if (!t?.ready || !t.capabilities?.model || this.pickerSession !== this.epoch || t.id !== this.chat ||
      (t.modelSelectionMode === 'nextTurn') !== this.nextOnly || this.busy || this.hasPending || !this.foreground) {
      this.closeSheet()
      this.getUIContext().getPromptAction().showToast({message: '聊天状态已变化，请重新选择'})
      return false
    }
    if (this.nextOnly) {
      this.next = choice
      if (choice) this.nextChoices.set(this.draftKey(), choice)
      else this.nextChoices.delete(this.draftKey())
      return true
    }
    if (!choice) return false
    const c: Command = {op: 'model', threadId: t.id, model: choice.model, effort: choice.effort}
    if (choice.serviceTier) c.serviceTier = choice.serviceTier
    const accepted = await this.submit(c)
    if (this.hasPending) this.closeSheet()
    return accepted
  }

  private chooseSkill(row?: Skill): void {
    this.skill = row
    if (row) this.chosenSkills.set(this.draftKey(), row)
    else this.chosenSkills.delete(this.draftKey())
    this.closeSheet()
    this.refreshHint()
  }

  private menuEntries(): MenuElement[] {
    const menu: MenuElement[] = [
      { value: '定位对话', action: () => { this.showMenu('search') } },
      { value: '同步聊天', action: () => { this.connect() } },
      { value: '回到最新', action: () => { this.following = true; this.scroller.scrollEdge(Edge.Bottom) } },
      { value: '账号用量', action: () => { this.showMenu('usage') } },
      { value: this.remind ? '关闭任务提醒' : '开启任务提醒', action: () => { this.toggleReminders() } },
      { value: '连接方式', action: () => { this.networkSettings() } },
      { value: '切换电脑', action: () => { this.drawer = true; this.computers = true } }
    ]
    const compact: Command = { op: 'compact', threadId: this.chat }
    if (canCommand(this.thread, compact)) menu.push({ value: '压缩上下文', action: () => {
      this.confirmCommand('压缩上下文？', '电脑将整理这条会话的上下文。', compact)
    } })
    return menu
  }

  private modelTitle(): string {
    const id = this.next?.model || this.thread?.model
    return (this.thread?.serviceTier === 'priority' ? '⚡ ' : '') +
      (id ? modelLabel(id) : this.thread?.capabilities?.model ? '选择模型' : 'Codex')
  }

  private limitLabel(limit: Limit): string {
    const mins = limit.windowDurationMins || 0
    if (mins >= 10080 && mins % 10080 === 0) return (mins / 10080) + ' 周'
    if (mins >= 1440 && mins % 1440 === 0) return (mins / 1440) + ' 天'
    if (mins >= 60 && mins % 60 === 0) return (mins / 60) + ' 小时'
    return mins ? mins + ' 分钟' : '当前周期'
  }

  private async toggleReminders(): Promise<void> {
    if (this.remind) {
      this.remind = false
      this.delivery = '已关闭任务提醒'
      return
    }
    try {
      this.remind = await this.reminders.allow(this.getUIContext().getHostContext() as common.UIAbilityContext)
    } catch { this.remind = false }
    this.delivery = this.remind ? '已开启 · 仅在系统允许的短时后台内提醒' : '请在系统设置中允许 Codex LAN 发送通知'
  }

  private async attach(pictures: boolean): Promise<void> {
    if (this.busy || this.hasPending || !this.thread?.capabilities?.attachments || this.uploads.length >= 8) return
    const p = this.profiles[this.current]
    const id = this.chat
    this.busy = true
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      const uris = await chooseFiles(context, pictures, 8 - this.uploads.length)
      for (let i = 0; i < uris.length && this.uploads.length < 8; i++) {
        if (id !== this.chat || p !== this.profiles[this.current]) return
        this.delivery = '上传附件 ' + (i + 1) + ' / ' + uris.length
        const item = await readPicked(uris[i])
        const size = this.uploads.reduce((sum: number, u: Upload) => sum + u.size, 0)
        if (size + item.bytes.byteLength > 67108864) throw Error('文件过大')
        const upload = await this.api.upload(p, id, item.name, item.bytes)
        if (upload.kind === 'image') {
          try { this.thumbnails.set(upload.id, await decodeImage(item.bytes, 140)) } catch {}
        }
        this.uploads = this.uploads.concat([upload])
        this.staged.set(this.draftKey(), this.uploads)
      }
      this.delivery = ''
    } catch { this.delivery = '未完成上传。请选择常见图片或文档，单件不超过 32 MiB，合计不超过 64 MiB。' }
    finally {
      this.busy = false
      if (!this.thread && this.foreground && this.page === 'chat') this.connect()
      this.refreshHint()
    }
  }

  private async unstage(upload: Upload): Promise<void> {
    if (this.busy || this.hasPending) return
    this.busy = true
    this.thumbnails.delete(upload.id)
    this.uploads = this.uploads.filter((u: Upload) => u.id !== upload.id)
    this.staged.set(this.draftKey(), this.uploads)
    try { await this.api.remove(this.profiles[this.current], this.chat, upload) }
    catch { this.delivery = '已移出草稿，电脑暂存文件将在到期后清理' }
    finally { this.busy = false; this.refreshHint() }
  }

  private async readFile(file: FileRef): Promise<ArrayBuffer> {
    // The gateway allows at most two concurrent file reads per process.
    const session = this.epoch
    if (this.activeReads >= 2) {
      await new Promise<void>((resolve) => { this.fileWaiters.push(() => resolve()) })
    } else this.activeReads++
    try {
      if (session !== this.epoch || !this.foreground) throw Error('聊天已切换')
      return await this.api.file(this.profiles[this.current], this.chat, file)
    } finally {
      const wake = this.fileWaiters.shift()
      if (wake) wake()
      else this.activeReads--
    }
  }

  private async viewFile(file: FileRef): Promise<void> {
    this.closeSheet()
    const seq = this.modalEpoch
    this.sheet = 'file'
    this.file = file
    if (file.kind !== 'image' && file.kind !== 'text') return
    this.sheetStatus = '正在读取…'
    try {
      const data = await this.readFile(file)
      if (seq !== this.modalEpoch) return
      if (file.kind === 'image') {
        const map = await decodeImage(data, 2560)
        if (seq !== this.modalEpoch) { await map.release(); return }
        this.photo = map
      } else {
        this.preview = buffer.from(data.slice(0, 131072)).toString('utf-8') +
          (data.byteLength > 131072 ? '\n… 仅预览前 128 KiB，保存后可查看全文。' : '')
      }
      this.sheetStatus = ''
    } catch { if (seq === this.modalEpoch) this.sheetStatus = '电脑暂时无法提供此文件' }
  }

  private async exportFile(): Promise<void> {
    if (!this.file || this.busy) return
    const file = this.file
    this.busy = true
    try {
      const data = await this.readFile(file)
      if (file.id !== this.file?.id) return
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      if (await saveAs(context, file.name, data)) {
        this.closeSheet()
        this.delivery = '文件已保存'
      }
    } catch { this.delivery = '未能保存文件'; this.closeSheet() }
    finally {
      this.busy = false
      if (!this.thread && this.foreground && this.page === 'chat') this.connect()
    }
  }

  private async checkReceipt(forget: boolean): Promise<void> {
    if (this.busy || !this.hasPending) return
    this.busy = true
    const p = this.profiles[this.current]
    try {
      const refresh = p.pending?.op === 'new-thread'
      await this.settle(p, forget ? 'forget' : await this.api.receipt(p))
      if (refresh && !this.hasPending) this.choose(this.current)
    } catch { this.delivery = '暂时无法核对，请稍后再试' }
    finally { this.busy = false; this.refreshHint() }
  }

  private back(): void {
    this.parseInvitation('')
    if (this.current >= 0) this.choose(this.current)
    else { this.page = 'home'; this.notice = '' }
  }

  onBackPress(): boolean {
    if (this.busy) return true
    if (this.sheet) { this.closeSheet(); return true }
    if (this.computers) { this.computers = false; return true }
    if (this.drawer) { this.closeDrawer(); return true }
    if (this.page === 'home') return false
    this.back()
    return true
  }

  private closeDrawer(): void {
    this.drawer = false
    this.computers = false
    this.typing = false
  }

  private addComputer(): void {
    this.stop()
    this.closeDrawer()
    this.notice = ''
    this.page = 'pair'
  }

  private groups(): ChatGroup[] {
    const sections = new Map<string, ChatGroup>()
    const filter = this.query.trim().toLowerCase()
    const result: ChatGroup[] = []
    this.catalog.forEach((row: ThreadName) => {
      const name = row.groupName || '其他会话'
      if (filter && !row.name.toLowerCase().includes(filter) && !name.toLowerCase().includes(filter)) return
      const key = this.current + ':' + (row.groupId || name)
      let section = sections.get(key)
      if (!section) {
        section = { id: key, name: name, rows: [] }
        sections.set(key, section)
        result.push(section)
      }
      section.rows.push(row)
    })
    return result
  }

  private expanded(id: string): boolean {
    return !!this.query.trim() || !this.folded.includes(id)
  }

  private acceptHint(): void {
    if (!this.busy && !this.hasPending && this.suggestion &&
      this.suggestion === recommendation(this.thread, this.draft)) this.setDraft(this.suggestion)
  }

  private startTyping(): void {
    if (this.busy) return
    this.typing = true
    setTimeout(() => {
      if (this.typing && !this.drawer && this.page === 'chat') {
        this.getUIContext().getFocusController().requestFocus(this.editorId)
      }
    }, 40)
  }

  @Builder
  private receiptBar() {
    if (this.delivery || this.hasPending) {
      Column({ space: 4 }) {
        Text(this.delivery || '这台电脑有一条待确认的消息').fontSize(12).fontColor(this.muted())
        if (this.hasPending) {
          Row() {
            Button('核对回执').enabled(!this.busy).onClick(() => this.checkReceipt(false))
              .backgroundColor(this.ink()).fontColor(this.canvas()).height(36)
            Button('已核对原聊天').enabled(!this.busy).onClick(() => {
              this.getUIContext().showAlertDialog({
                title: '关闭待确认记录？',
                message: '请先核实原消息是否已在电脑上出现。关闭会保留你的草稿，不会重发。',
                primaryButton: { value: '取消', action: () => {} },
                secondaryButton: { value: '关闭记录', action: () => { this.checkReceipt(true) } }
              })
            }).fontColor(this.accent()).backgroundColor(Color.Transparent)
          }
        }
      }.padding(8).width('100%')
    }
  }

  @Builder
  private panelIcon() {
    Row() {
      Row().width(1.5).height('100%').backgroundColor(this.ink()).margin({left: 5})
    }.width(20).height(16).border({width: 1.5, radius: 3, color: this.ink()})
  }

  @Builder
  private computerIcon() {
    Column() {
      Row().width(20).height(14).border({width: 1.5, color: this.muted(), radius: 3})
      Row().width(2).height(3).backgroundColor(this.muted())
      Row().width(10).height(1.5).backgroundColor(this.muted()).borderRadius(1)
    }
  }

  @Builder
  private heading() {
    Row({space: 5}) {
      Row() {
        this.panelIcon()
      }.width(46).height(46).justifyContent(FlexAlign.Center).accessibilityText('会话列表')
        .onClick(() => { this.drawer = true })
      Column() {
        Text(this.title).fontSize(17).fontWeight(FontWeight.Bold).fontColor(this.ink()).height(27)
          .maxLines(1).textOverflow({overflow: TextOverflow.Ellipsis})
        Row({space: 6}) {
          Row().width(6).height(6).borderRadius(3).backgroundColor(this.thread?.ready ? '#39C66D' : '#FF9F0A')
          Text((this.names[this.current] || '电脑') + ' · ' + (this.notice || '正在同步…'))
            .fontColor(this.muted()).fontSize(12).maxLines(1).layoutWeight(1)
            .textOverflow({overflow: TextOverflow.Ellipsis})
        }.height(21)
      }.alignItems(HorizontalAlign.Start).layoutWeight(1).onClick(() => { this.drawer = true })
      Text('•••').fontSize(12).fontWeight(FontWeight.Bold).fontColor(this.ink())
        .width(46).height(46).textAlign(TextAlign.Center).accessibilityText('会话选项')
        .enabled(!this.busy).bindMenu(this.menuEntries())
    }.width('100%').height(56)
  }

  @Builder
  private groupHeader(group: ChatGroup) {
    Row({space: 10}) {
      Stack({alignContent: Alignment.BottomStart}) {
        Row().width(10).height(9).border({width: 1.5, radius: 2, color: this.muted()}).margin({bottom: 7})
        Row().width(19).height(13).border({width: 1.5, radius: 2, color: this.muted()}).backgroundColor(this.panel())
      }.width(21).height(17)
      Text(group.name).fontSize(15).fontColor(this.muted()).layoutWeight(1).maxLines(1)
        .textOverflow({overflow: TextOverflow.Ellipsis})
      Text(group.rows.length.toString()).fontSize(12).fontColor(this.muted())
      Text(this.expanded(group.id) ? '﹀' : '›').fontSize(this.expanded(group.id) ? 13 : 20)
        .fontColor(this.muted()).width(15).textAlign(TextAlign.Center)
    }.height(48).width('100%').padding({left: 9, right: 12}).onClick(() => {
      if (this.query.trim()) return
      if (this.expanded(group.id)) this.folded.push(group.id)
      else this.folded = this.folded.filter((id: string) => id !== group.id)
    })
  }

  @Builder
  private directory() {
    Column() {
      Row() {
        Text('Codex').fontSize(21).fontWeight(FontWeight.Bold).fontColor(this.ink()).layoutWeight(1)
        if (this.canCreate && this.catalog.length) {
          Button('新建').fontColor(this.ink()).backgroundColor(Color.Transparent).fontSize(15).height(44)
            .enabled(!this.busy && !this.hasPending).onClick(() => { this.query = ''; this.showMenu('create') })
        }
        if (this.drawer) {
          Text('×').fontSize(24).fontColor(this.ink()).textAlign(TextAlign.Center).width(44).height(44)
            .accessibilityText('关闭会话列表').onClick(() => this.closeDrawer())
        } else {
          Button('刷新').fontSize(15).fontColor(this.muted()).backgroundColor(Color.Transparent)
            .enabled(!this.busy).onClick(() => this.restore())
        }
      }.width('100%').height(56).padding({left: 8})
      Search({value: this.query, placeholder: '搜索会话'})
        .width('100%').height(48).borderRadius(13).backgroundColor(this.field())
        .placeholderColor(this.muted()).fontColor(this.ink()).textFont({size: 16})
        .searchIcon({size: 20, color: this.muted()})
        .onChange((value: string) => { this.query = value }).margin({top: 8, bottom: 12})
      if (!this.drawer && this.notice) {
        Text(this.notice).fontSize(13).fontColor(this.muted()).padding(8)
      }
      if (!this.drawer) { this.receiptBar() }
      List() {
        ForEach(this.groups(), (group: ChatGroup) => {
          ListItem() { this.groupHeader(group) }
          if (this.expanded(group.id)) {
            ForEach(group.rows, (row: ThreadName) => {
              ListItem() {
                Row({space: 8}) {
                  Text(row.name).fontColor(this.ink()).fontSize(15).maxLines(1)
                    .textOverflow({overflow: TextOverflow.Ellipsis}).layoutWeight(1)
                  if (row.id === this.chat && this.thread?.ready) {
                    Row().width(6).height(6).borderRadius(3).backgroundColor('#38AD78')
                  }
                }.width('100%').height(46).padding({left: 40, right: 10}).borderRadius(11)
                  .backgroundColor(row.id === this.chat ? (this.dark() ? '#363636' : '#E9E9EB') : Color.Transparent)
              }.onClick(() => { if (!this.busy) this.open(row) })
            }, (row: ThreadName) => row.id)
          }
        })
        if (this.query.trim() && !this.groups().length) {
          ListItem() { Text('没有找到匹配的会话').fontSize(15).fontColor(this.muted()).padding(12) }
        }
      }.layoutWeight(1).width('100%').scrollBar(BarState.Off)
      Divider().color(this.dark() ? '#353535' : '#E5E5E5')
      Text('连接方式   ·   ' + (this.profiles[this.current]?.viaET ? '内置 ET' : '局域网直连') + '   ›')
        .fontColor(this.muted()).fontSize(14).height(44).width('100%').padding({left:10})
        .onClick(() => this.networkSettings())
      if (this.computers) {
        List() {
          ForEach(this.names, (name: string, index: number) => {
            ListItem() {
              Text(name + (index === this.current ? '  ✓' : '')).fontSize(15)
                .fontColor(index === this.current ? this.accent() : this.ink()).height(44)
                .width('100%').padding({left: 10}).maxLines(1).textOverflow({overflow: TextOverflow.Ellipsis})
            }.onClick(() => { if (!this.busy) this.choose(index) })
          }, (name: string, index: number) => index.toString() + name)
        }.width('100%').height(Math.min(176, this.names.length * 44))
      }
      Row({space: 12}) {
        Row({space: 12}) {
          this.computerIcon()
          Text(this.names[this.current]).fontSize(15).fontColor(this.ink()).maxLines(1).layoutWeight(1)
            .textOverflow({overflow: TextOverflow.Ellipsis})
          Text(this.computers ? '⌄' : '›').fontSize(19).fontColor(this.muted())
        }.layoutWeight(1).height(56).onClick(() => { this.computers = !this.computers })
        Text('＋').fontSize(22).fontColor(this.ink()).width(44).height(44).textAlign(TextAlign.Center)
          .enabled(!this.busy).accessibilityText('添加电脑').onClick(() => this.addComputer())
      }.padding({left: 10}).width('100%')
    }.width('100%').height('100%').backgroundColor(this.panel())
      .padding({left: 14, right: 14, top: 4, bottom: 9})
  }

  @Builder
  private welcome() {
    Scroll() {
      Column({space: 14}) {
        Text('连接你的电脑').fontSize(28).fontWeight(FontWeight.Bold).fontColor(this.ink())
        Text('在电脑端生成二维码，用手机扫码连接。').fontSize(15).fontColor(this.muted())
        Column({space: 14}) {
          Button('＋  添加电脑', {type: ButtonType.Normal}).borderRadius(16).height(48).width('100%')
            .fontSize(16).fontColor(this.canvas()).backgroundColor(this.accent())
            .enabled(!this.busy).onClick(() => this.addComputer())
          Text('支持扫码或粘贴配对信息').fontSize(13).fontColor(this.muted())
        }.width('100%').padding(16).borderRadius(22).backgroundColor(this.dark() ? '#1C1C1C' : '#F3F3F5')
        Row({space: 10}) {
          this.computerIcon()
          Text('连接方式').fontSize(16).fontColor(this.ink()).fontWeight(FontWeight.Medium)
        }.margin({top: 6})
        Text('请让手机与电脑接入同一局域网，或使用已连接的 EasyTier 网络。')
          .fontSize(15).fontColor(this.muted()).lineHeight(23)
        if (this.notice) {
          Text(this.notice).fontSize(13).fontColor(this.muted())
          Button('重新读取').backgroundColor(this.field()).fontColor(this.ink())
            .enabled(!this.busy).onClick(() => this.restore())
        }
      }.padding(20).width('100%').alignItems(HorizontalAlign.Start)
    }.width('100%').height('100%').align(Alignment.TopStart)
  }

  @Builder
  private setup() {
    if (this.page === 'home') {
      this.welcome()
    } else {
      Scroll() {
        this.pairingForm()
      }.width('100%').height('100%').align(Alignment.TopStart).scrollBar(BarState.Off)
    }
  }

  @Builder
  private pairingForm() {
    Column({space: 12}) {
      Row({space: 5}) {
        Text('‹').fontSize(30).width(36).height(44).textAlign(TextAlign.Center).fontColor(this.ink())
          .onClick(() => { if (!this.busy) this.back() }).accessibilityText('返回')
        Text('添加电脑').fontSize(20).fontWeight(FontWeight.Bold).fontColor(this.ink()).layoutWeight(1)
      }.width('100%').height(56)
      if (this.notice) { Text(this.notice).fontSize(13).fontColor(this.muted()) }
      Text('扫描电脑上的配对二维码，或粘贴完整配对信息。将沿用当前网络和已有 EasyTier 配置。')
        .fontColor(this.muted()).fontSize(15).lineHeight(23)
      Button('扫码添加电脑', {type: ButtonType.Normal}).borderRadius(16)
        .enabled(!this.busy).backgroundColor(this.accent()).fontColor(this.canvas())
        .height(48).width('100%').onClick(() => this.scan())
      TextInput({ text: this.pairingText, placeholder: '粘贴配对信息' })
        .type(InputType.Password).showPasswordIcon(false).fontColor(this.ink()).placeholderColor(this.muted())
        .backgroundColor(this.field()).borderRadius(13).height(48)
        .onChange((value: string) => { this.parseInvitation(value); this.notice = '' })
      if (this.etOffered) {
        Row() {
          Text('导入组网并使用内置 ET').fontColor(this.ink()).fontSize(15).layoutWeight(1)
          Toggle({type:ToggleType.Switch, isOn:this.importET}).onChange((v:boolean) => this.importET = v)
        }.width('100%').height(44)
      }
      Button('验证并配对').enabled(!this.busy && !!this.pairingText.trim())
        .backgroundColor(this.field()).fontColor(this.accent()).height(48).width('100%').onClick(() => this.pair())
    }.padding({left: 18, right: 18, bottom: 16, top: 4}).width('100%')
  }

  // Read state in the rendered Text/Row so a reused ForEach item also updates.
  @Builder
  private choice(label: string, active: () => boolean) {
    Row({space: 8}) {
      Text(label).fontSize(16).fontColor(this.ink()).layoutWeight(1)
      Text(active() ? '✓' : '').fontColor(this.accent()).fontWeight(FontWeight.Bold).fontSize(17)
    }.width('100%').height(44).padding({left: 11, right: 11}).borderRadius(12)
      .backgroundColor(active() ? this.field() : Color.Transparent)
  }

  @Builder
  private caption(text: () => string) {
    Text(text()).fontColor(this.muted()).fontSize(13).padding({left: 11, top: 7, bottom: 4})
  }

  private popupBottom(): number {
    return Math.max(119, this.modelTop - this.viewportY - (this.nextOnly ? 6 : 8))
  }

  @Builder
  private modelPopup() {
    Stack({alignContent: Alignment.TopStart}) {
      Row().width('100%').height('100%').backgroundColor(Color.Transparent)
        .onClick(() => { if (!this.busy) this.closeSheet() })
      Column() {
        if (this.sheetStatus) {
          Text(this.sheetStatus).width('100%').fontSize(14).fontColor(this.muted()).padding(16)
            .backgroundColor(this.panel()).borderRadius(18)
        } else {
          ModelMenu({models: this.models, desktop: this.desktopModel, draft: this.next, dark: this.dark(),
            available: this.popupBottom() - 9, nextTurn: this.nextOnly,
            save: (choice?: ModelChoice) => this.saveModel(choice), dismiss: () => { this.closeSheet() }})
        }
      }.width(menuWidth(this.viewportWidth, this.nextOnly))
        .position({x: menuLeft(this.viewportWidth, this.modelRight - this.viewportX, this.nextOnly), y: this.popupBottom()})
        .translate({y: '-100%'})
        .transition(TransitionEffect.scale({x: 0.82, y: 0.82, centerX: '90%', centerY: '100%'})
          .combine(TransitionEffect.OPACITY).animation({duration: 200, curve: Curve.EaseOut}))
    }.width('100%').height('100%')
  }

  @Builder
  private limitBar(limit: Limit) {
    Column({space: 8}) {
      Row() {
        Text(this.limitLabel(limit)).fontSize(16).fontColor(this.ink()).layoutWeight(1)
        Text('剩余 ' + Math.round(limit.remainingPercent) + '%').fontSize(15).fontColor(this.ink())
      }.width('100%')
      Progress({ value: limit.remainingPercent, total: 100, type: ProgressType.Linear })
        .color(this.accent()).backgroundColor(this.field()).width('100%')
      if (limit.resetsAt) {
        Text(new Date(limit.resetsAt * 1000).toLocaleString() + ' 重置').fontSize(13).fontColor(this.muted())
      }
    }.width('100%').padding(12).alignItems(HorizontalAlign.Start)
  }

  @Builder
  private createForm() {
    TextInput({text: this.newName, placeholder: '聊天名称（选填）'}).maxLength(80).fontColor(this.ink())
      .backgroundColor(this.field()).onChange((value: string) => { this.newName = value })
    this.caption(() => '选择项目')
    ForEach(this.groups(), (group: ChatGroup) => {
      Column() {
        this.choice(group.name, () => group.rows.some((row: ThreadName) => row.id === this.baseId))
      }.width('100%').onClick(() => { this.baseId = group.rows[0].id })
    })
    Button('新建聊天').fontSize(15).height(44).width('100%').fontColor(this.canvas()).backgroundColor(this.ink())
      .margin({top: 11, bottom: 8}).enabled(!this.busy && !this.hasPending && !!this.baseId)
      .onClick(() => this.createChat())
  }

  @Builder
  private queueList() {
    ForEach(this.thread?.queuedMessages || [], (r: Queued) => {
      Row({space: 8}) {
        Text(r.text || '附件消息').fontColor(this.ink()).fontSize(15).layoutWeight(1)
        if (r.removable && this.thread?.capabilities?.queue) {
          Button('移除').fontSize(14).fontColor(this.accent()).backgroundColor(Color.Transparent)
            .enabled(!this.busy && !this.hasPending).onClick(() => {
              this.closeSheet()
              this.confirmCommand('从队列移除？', r.text, {op: 'queue-remove', threadId: this.chat, messageId: r.id})
            })
        }
      }.width('100%').padding(10)
    })
  }

  @Builder
  private filePreview() {
    if (this.photo) {
      Scroll() {
        Image(this.photo).width((100 * this.zoom) + '%').objectFit(ImageFit.Contain)
      }.constraintSize({maxHeight: 420}).scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
        .gesture(PinchGesture().onActionStart(() => { this.zoomStart = this.zoom })
          .onActionUpdate((e: GestureEvent) => { this.zoom = Math.min(4, Math.max(1, this.zoomStart * e.scale)) }))
        .onClick(() => { this.zoom = this.zoom > 1 ? 1 : 2 })
    } else if (this.preview) {
      Text(this.preview).fontSize(14).fontFamily('monospace').fontColor(this.ink()).copyOption(CopyOptions.LocalDevice)
    }
    Button('保存到文件').fontSize(15).height(44).width('100%').fontColor(this.canvas()).backgroundColor(this.ink())
      .margin({top: 11, bottom: 8}).enabled(!this.busy).onClick(() => this.exportFile())
  }

  private sheetTitle(): string {
    switch (this.sheet) {
      case 'help': return '可用命令'
      case 'status': return '会话状态'
      case 'search': return '快捷定位 · 已加载记录'
      case 'network': return '连接方式'
      case 'usage': return '账号用量'
      case 'skills': return '选择技能'
      case 'create': return '新建聊天'
      case 'queue': return '排队消息'
      case 'file': return this.file?.name || '文件'
      default: return ''
    }
  }

  @Builder
  private menuSheet() {
    Stack({alignContent: Alignment.Bottom}) {
      Row().width('100%').height('100%').backgroundColor('#77000000').onClick(() => {
        if (!this.busy) this.closeSheet()
      })
      Column() {
        Row() {
          Text(this.sheetTitle()).fontSize(18).fontWeight(FontWeight.Bold).fontColor(this.ink())
            .maxLines(2).layoutWeight(1).textOverflow({overflow: TextOverflow.Ellipsis})
          Text('×').fontSize(25).fontColor(this.ink()).textAlign(TextAlign.Center).width(44).height(44)
            .accessibilityText('关闭').onClick(() => { if (!this.busy) this.closeSheet() })
        }.width('100%').height(54).padding({left: 10})
        Scroll() {
          Column({space: 4}) {
            if (this.sheetStatus) {
              Text(this.sheetStatus).fontSize(15).fontColor(this.muted()).padding(16)
            } else if (this.sheet === 'search') {
              if (this.anchors.length) { this.jumpList() } else { this.caption(() => '暂无可定位的提问') }
            } else if (this.sheet === 'help') {
              this.shortcuts(this.commandMenu())
            } else if (this.sheet === 'status') {
              this.caption(() => this.names[this.current] + ' · ' + this.notice)
              this.caption(() => this.modelTitle() + ' ' + effortLabel(this.next?.effort || this.thread?.reasoningEffort || ''))
              this.caption(() => '已加载 ' + this.anchors.length + ' 条提问')
            } else if (this.sheet === 'network') {
              this.networkForm()
            } else if (this.sheet === 'usage') {
              if (this.limits?.stale) { this.caption(() => '当前展示的是上一次同步的用量') }
              if (this.limits?.primary) { this.limitBar(this.limits.primary) }
              if (this.limits?.secondary) { this.limitBar(this.limits.secondary) }
            } else if (this.sheet === 'create') {
              this.createForm()
            } else if (this.sheet === 'queue') {
              this.queueList()
            } else if (this.sheet === 'file') {
              this.filePreview()
            } else if (this.sheet === 'skills') {
              ForEach(this.skills, (row: Skill) => {
                Column({space: 3}) {
                  Text(row.name).fontSize(16).fontColor(this.ink()).fontWeight(FontWeight.Medium)
                  if (row.description) { Text(row.description).fontSize(14).fontColor(this.muted()) }
                }.width('100%').padding(12).alignItems(HorizontalAlign.Start).onClick(() => this.chooseSkill(row))
              })
            }
          }.width('100%').alignItems(HorizontalAlign.Start)
        }.width('100%').constraintSize({maxHeight: '76%'}).scrollBar(BarState.Off)
      }.width('100%').constraintSize({maxWidth: 650}).padding({left: 14, right: 14, top: 6, bottom: 15})
        .borderRadius({topLeft: 24, topRight: 24}).backgroundColor(this.canvas())
    }.width('100%').height('100%')
  }

  private attachmentMenu(): MenuElement[] {
    const items: MenuElement[] = []
    if (this.thread?.capabilities?.attachments && this.uploads.length < 8) {
      items.push({value: '选择图片', action: () => { this.attach(true) }})
      items.push({value: '选择文件', action: () => { this.attach(false) }})
    }
    if (this.thread?.capabilities?.skills) items.push({value: '选择技能', action: () => { this.showMenu('skills') }})
    return items
  }

  @Builder
  private chips() {
    Scroll() {
      Row({space: 7}) {
        if (this.skill) {
          Text('$' + this.skill.name + '   ×').fontColor(this.accent()).fontSize(14).backgroundColor(this.field())
            .borderRadius(12).padding(10).onClick(() => this.chooseSkill())
        }
        ForEach(this.uploads, (u: Upload) => {
          Row({space: 7}) {
            if (this.thumbnails.has(u.id)) {
              Image(this.thumbnails.get(u.id)).width(39).height(39).borderRadius(8).objectFit(ImageFit.Cover)
            } else {
              Text(u.name).fontSize(14).fontColor(this.ink()).maxLines(1).constraintSize({maxWidth: 155})
                .textOverflow({overflow: TextOverflow.Ellipsis}).padding({left: 5})
            }
            Text('×').fontSize(17).fontColor(this.muted()).textAlign(TextAlign.Center).height(36).width(28)
              .accessibilityText('移除 ' + u.name).onClick(() => this.unstage(u))
          }.padding(4).backgroundColor(this.field()).borderRadius(12)
        })
      }
    }.width('100%').align(Alignment.Start).scrollable(ScrollDirection.Horizontal).scrollBar(BarState.Off)
      .enabled(!this.hasPending && !this.busy)
  }

  @Builder
  private composerRow() {
    Row({space: 7}) {
      if (this.attachmentMenu().length) {
        Text('＋').textAlign(TextAlign.Center).width(39).height(40).fontSize(23).fontColor(this.ink())
          .accessibilityText('附件和技能').enabled(!this.busy && !this.hasPending).bindMenu(this.attachmentMenu())
      }
      Text() {
        Span(this.modelTitle()).fontColor(this.ink())
        Span(' ' + effortLabel(this.next?.effort || this.thread?.reasoningEffort || ''))
          .fontColor(['persistent', 'ultra'].includes(this.next?.effort || this.thread?.reasoningEffort || '') ?
            (this.dark() ? '#CAA7FF' : '#7642BD') : this.muted())
        if (this.thread?.capabilities?.model) { Span('  ⌄').fontColor(this.muted()) }
      }.fontSize(13).layoutWeight(1).height(40).maxLines(1).textAlign(TextAlign.End)
        .textOverflow({overflow: TextOverflow.Ellipsis})
        .accessibilityText(this.thread?.capabilities?.model ? '选择模型与思考强度' : this.modelTitle() + '，请在电脑上切换')
        .onAreaChange((old: Area, area: Area) => {
          this.modelRight = Number(area.globalPosition.x) + Number(area.width)
          this.modelTop = Number(area.globalPosition.y)
        }).onClick(() => {
          if (this.thread?.capabilities?.model && !this.hasPending) this.showMenu('model')
        })
      if (this.thread?.activeTurnId && this.thread?.capabilities?.queue && this.canSend(true)) {
        Button('排队').fontSize(13).height(36).fontColor(this.ink()).backgroundColor(this.field())
          .onClick(() => this.submit(this.outgoing(true)))
      }
      if (this.thread?.activeTurnId && this.thread?.capabilities?.interrupt) {
        Button('■', {type: ButtonType.Circle}).height(36).width(36).fontSize(15)
          .accessibilityText('停止任务').fontColor(this.ink()).backgroundColor(this.field())
          .enabled(!this.busy && !this.hasPending).onClick(() => {
            this.confirmCommand('停止当前任务？', '电脑会中断本轮运行。', {
              op: 'interrupt', threadId: this.chat, turnId: this.thread?.activeTurnId
            })
          })
      }
      Button('↑', {type: ButtonType.Circle}).height(38).width(38).fontSize(23)
        .fontColor(this.canvas()).fontWeight(FontWeight.Medium).backgroundColor(this.ink())
        .accessibilityText(operationFor(this.thread) === 'steer' ? '插话' : '发送消息')
        .enabled(this.canSend()).onClick(() => this.sendOrCommand())
    }.width('100%').height(44)
  }

  @Builder
  private requests() {
    if (this.thread?.questions?.length) {
      ForEach(this.thread.questions.slice(0, 1), (f: Form) => {
        RequestCard({ form: f, threadId: this.chat, dark: this.dark(),
          allowed: !this.hasPending && !this.busy && !f.readOnly && !f.submitting && f.turnId === this.thread?.activeTurnId && !!this.thread?.capabilities?.answer,
          submit: (c: Command) => { this.submit(c) } })
      })
    } else if (this.thread?.approvals?.length) {
      ForEach(this.thread.approvals.slice(0, 1), (r: Approval) => {
        RequestCard({ approval: r, threadId: this.chat, dark: this.dark(),
          allowed: !this.hasPending && !this.busy && !r.submitting && r.turnId === this.thread?.activeTurnId && !!this.thread?.capabilities?.approvals,
          submit: (c: Command) => { this.submit(c) } })
      })
    } else if (this.thread?.attentionRequests?.length) {
      Text(this.thread.attentionRequests[0].title || '请在电脑上处理待确认操作').fontSize(14)
        .fontColor(this.accent()).padding(10)
    }
    if (this.thread?.queuedMessages?.length) {
      Text('排队中 · ' + this.thread.queuedMessages.length + ' 条消息   ›').fontSize(14)
        .fontColor(this.accent()).padding(9).onClick(() => this.showMenu('queue'))
    }
  }

  @Builder
  private composer() {
    Column() {
      if (this.skill || this.uploads.length) { this.chips() }
      Row() {
        if (this.usingHint()) {
          Scroll(this.hintScroller) {
            Text(this.suggestion).width('100%').fontColor(this.muted()).lineHeight(25).fontSize(16)
              .wordBreak(WordBreak.BREAK_ALL)
          }.layoutWeight(1).constraintSize({maxHeight: 100}).scrollBar(BarState.Off)
            .scrollable(ScrollDirection.Vertical).margin({top: 10, bottom: 12, left: 10, right: 9})
            .onClick(() => this.startTyping())
          Button('填入').fontSize(14).fontColor(this.accent()).backgroundColor(Color.Transparent)
            .padding({left: 8, right: 8}).constraintSize({minWidth: 48}).height(46)
            .onClick(() => this.acceptHint())
            .gesture(LongPressGesture().onAction(() => {
              const preview = this.suggestion
              this.getUIContext().showAlertDialog({
                title: '推荐指令', message: preview,
                primaryButton: {value: '取消', action: () => {}},
                secondaryButton: {value: '填入输入框', action: () => {
                  if (this.suggestion === preview) this.acceptHint()
                }}
              })
            }))
        } else {
          TextArea({text: this.draft, placeholder: '和 Codex 一起工作'}).id(this.editorId)
            .onChange((value: string) => this.setDraft(value))
            .onFocus(() => { this.typing = true }).onBlur(() => { this.typing = false })
            .backgroundColor(Color.Transparent).maxLines(6).fontSize(16).fontColor(this.ink())
            .placeholderColor(this.muted()).enabled(!this.busy).layoutWeight(1)
            .padding({left: 10, right: 9, top: 10, bottom: 12}).constraintSize({minHeight: 46})
        }
      }.alignItems(VerticalAlign.Top).width('100%')
      this.composerRow()
    }.padding({left: 5, top: 4, right: 8, bottom: 5}).width('100%')
      .backgroundColor(this.dark() ? '#333333' : '#FFFFFF')
      .border({width: 1, color: this.dark() ? '#3B3B3B' : '#DCDCDC', radius: 19})
  }

  private jump(index: number): void {
    this.closeSheet()
    if (index < 0 || index >= this.messages.length) return
    this.following = false
    this.scroller.scrollToIndex(index, false, ScrollAlign.START)
  }

  private commandMenu(): Shortcut[] {
    const items: Shortcut[] = [
      {name: 'status', label: '查看连接和会话状态'},
      {name: 'usage', label: '查看账号用量'},
      {name: 'search', label: '定位对话'},
      {name: 'sync', label: '重新同步会话'},
      {name: 'settings', label: '电脑与连接设置'},
      {name: 'help', label: '查看命令帮助'}
    ]
    if (this.thread?.capabilities?.model) items.unshift({name: 'model', label: '模型和思考强度'})
    if (this.thread?.capabilities?.skills) items.push({name: 'skills', label: '选择电脑上的技能'})
    if (this.canCreate) items.push({name: 'new', label: '新建聊天'})
    if (this.thread?.queuedMessages?.length) items.push({name: 'queue', label: '排队消息'})
    if (canCommand(this.thread, {op: 'compact', threadId: this.chat})) {
      items.push({name: 'compact', label: '压缩会话上下文'})
    }
    return items
  }

  private matches(): Shortcut[] {
    if (!this.draft.startsWith('/') || this.draft.length > 129) return []
    const prefix = this.draft.slice(1).toLowerCase()
    return this.commandMenu().filter((entry: Shortcut) => entry.name.startsWith(prefix))
  }

  private enterCommand(name: string): void {
    if (this.busy || this.hasPending) return
    this.setDraft('')
    this.typing = false
    this.getUIContext().getFocusController().clearFocus()
    if (name === 'sync') this.connect()
    else if (name === 'settings') this.networkSettings()
    else if (name === 'new') { this.query = ''; this.showMenu('create') }
    else if (name === 'compact') this.confirmCommand('压缩上下文？', '电脑将整理这条会话的上下文。',
      { op: 'compact', threadId: this.chat })
    else this.showMenu(name)
  }

  private sendOrCommand(): void {
    const action = this.matches().find((entry: Shortcut) => '/' + entry.name === this.draft.toLowerCase())
    if (action) this.enterCommand(action.name)
    else this.submit(this.outgoing())
  }

  @Builder
  private shortcuts(options: Shortcut[]) {
    Scroll() {
      Column() {
        ForEach(options, (entry: Shortcut) => {
          Row() {
            Text('/' + entry.name).fontSize(15).fontColor(this.ink()).width(105)
            Text(entry.label).fontSize(14).fontColor(this.muted()).layoutWeight(1)
          }.width('100%').height(41).padding({left: 13, right: 10})
            .onClick(() => { this.closeSheet(); this.enterCommand(entry.name) })
        })
      }.width('100%')
    }.width('100%').constraintSize({maxHeight: 172}).backgroundColor(this.panel()).borderRadius(15)
      .margin({bottom: 5}).scrollBar(BarState.Off)
  }

  @Builder
  private jumpList() {
    ForEach(this.anchors, (entry: Anchor, i: number) => {
      Text((i + 1) + '.  ' + entry.text).fontSize(15).maxLines(2).textOverflow({overflow: TextOverflow.Ellipsis})
        .fontColor(this.ink()).padding(11).width('100%').borderRadius(10)
        .backgroundColor(this.anchorPosition === i ? this.field() : Color.Transparent).onClick(() => this.jump(entry.index))
    })
  }

  @Builder
  private timeline() {
    Stack({alignContent: Alignment.End}) {
      List({scroller: this.scroller}) {
        ForEach(this.messages, (row: DisplayRow) => {
          ListItem() {
            Message({ row: row.line, dark: this.dark(), load: (file: FileRef) => this.readFile(file),
              show: (file: FileRef) => { this.viewFile(file) }, start: row.start,
              latest: row.start ? this.messages[this.messages.length - 1]?.line.text || '' : '',
              active: !!row.start && this.foreground && this.following && !!this.thread?.ready,
              onGrow: () => this.followBottom() })
          }
        }, (row: DisplayRow) => row.key)
        if (this.thread?.activity?.summary) {
          ListItem() {
            Text(this.thread.activity.summary).fontColor(this.muted()).fontSize(14).lineHeight(21).padding({top: 6})
          }
        }
      }.width('100%').height('100%').padding({left: 9, right: this.anchors.length > 2 ? 21 : 9, top: 6, bottom: 14})
        .scrollBar(BarState.Off).onScrollStop(() => { this.following = this.scroller.isAtEnd() })
        .onScrollIndex((first: number) => {
          let active = 0
          for (let i = 0; i < this.anchors.length && this.anchors[i].index <= first; i++) active = i
          if (this.anchorPosition !== active) this.anchorPosition = active
        })
      if (this.anchors.length >= 3) {
        ConversationRail({ dark: this.dark(), anchors: this.anchors, active: this.anchorPosition,
          jump: (index: number) => this.jump(index), directory: () => { this.showMenu('search') } })
      }
      if (!this.following && this.messages.length) {
        Button('↓', {type: ButtonType.Circle}).height(38).width(38).fontSize(19)
          .fontColor(this.ink()).backgroundColor(this.field()).accessibilityText('回到最新')
          .position({x: '50%', y: '100%'}).translate({x: -19, y: -42})
          .onClick(() => { this.following = true; this.scroller.scrollEdge(Edge.Bottom) })
      }
    }.width('100%').layoutWeight(1)
    if (this.thread?.activeTurnId && this.thread?.activity?.startedAtMs) {
      ActivityClock({start: this.thread.activity.startedAtMs,
        persistent: this.thread.activity.persistent ?? (this.thread.reasoningEffort === 'persistent'), dark: this.dark()})
    }
  }

  @Builder
  private chatPage() {
    Column() {
      this.heading()
      this.timeline()
      this.receiptBar()
      this.requests()
      if (this.matches().length && !this.hasPending) { this.shortcuts(this.matches()) }
      this.composer()
    }.width('100%').constraintSize({maxWidth: 790}).height('100%')
      .padding({left: 10, right: 10, top: 3, bottom: 9})
  }

  build() {
    Stack() {
      // Only the backdrop extends under system bars. Interactive rows keep the safe insets.
      Row().width('100%').height('100%').backgroundColor(this.canvas())
        .expandSafeArea([SafeAreaType.SYSTEM], [SafeAreaEdge.TOP, SafeAreaEdge.BOTTOM])
      if (this.page === 'chat') {
        this.chatPage()
      } else if (this.page === 'pair' || this.current < 0) {
        this.setup()
      } else {
        this.directory()
      }
      if (this.drawer) {
        Row() {
          Column() { this.directory() }.width('100%').constraintSize({maxWidth: 480})
          Blank().height('100%').onClick(() => this.closeDrawer())
        }.width('100%').height('100%').backgroundColor('#55000000')
          .transition(TransitionEffect.move(TransitionEdge.START))
      }
      if (this.sheet === 'model') { this.modelPopup() }
      else if (this.sheet) { this.menuSheet() }
    }.width('100%').height('100%').onAreaChange((old: Area, area: Area) => {
      this.viewportWidth = Number(area.width)
      this.viewportX = Number(area.globalPosition.x)
      this.viewportY = Number(area.globalPosition.y)
    })
  }
}
