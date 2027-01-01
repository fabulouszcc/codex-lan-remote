import { common } from '@kit.AbilityKit'
import { image } from '@kit.ImageKit'
import { FileRef, Line, TimelineRow, ReplyStart } from '../gateway/Protocol'
import { Block, Part, markdown, ReplyReveal } from '../gateway/Markdown'
import { decodeImage } from '../gateway/Media'

@Component
struct InlinePicture {
  file: FileRef = { id: '', kind: '', name: '' }
  load: (file: FileRef) => Promise<ArrayBuffer> = () => Promise.reject(Error('不可用'))
  show: (file: FileRef) => void = () => {}
  @Prop dark: boolean
  @State private pixels: image.PixelMap | undefined = undefined
  @State private failed: boolean = false
  @State private ratio: number = 1.5
  private running: boolean = false
  private generation: number = 0

  private async fetchImage(): Promise<void> {
    if (this.running || this.pixels || this.failed) return
    this.running = true
    const version = this.generation
    try {
      const map = await decodeImage(await this.load(this.file), 900)
      const size = (await map.getImageInfo()).size
      if (version !== this.generation) { await map.release(); return }
      this.ratio = Math.max(0.9, Math.min(3, size.width / size.height))
      this.pixels = map
    } catch { if (version === this.generation) this.failed = true }
    finally { this.running = false }
  }

  aboutToDisappear(): void {
    this.generation++
    this.pixels = undefined
  }

  build() {
    Stack() {
      if (this.pixels) {
        Image(this.pixels).objectFit(ImageFit.Contain).width('100%').height('100%').alt(this.file.name)
      } else if (this.failed) {
        Text('查看图片 · ' + this.file.name).fontSize(14).fontColor(this.dark ? '#DDDDE2' : '#515154')
      } else {
        LoadingProgress().width(27).height(27)
      }
    }.width('100%').aspectRatio(this.ratio).borderRadius(14).clip(true)
      .backgroundColor(this.dark ? '#262628' : '#F4F4F6').onClick(() => this.show(this.file))
      .onVisibleAreaChange([0.0], (visible: boolean) => { if (visible) this.fetchImage() })
  }
}

@Component
export struct Message {
  row: Line = {user: false, text: ''}
  load: (file: FileRef) => Promise<ArrayBuffer> = () => Promise.reject(Error('不可用'))
  show: (file: FileRef) => void = () => {}
  @Prop dark: boolean
  @State private expanded: boolean = false
  start?: ReplyStart
  onGrow: () => void = () => {}
  @Prop @Watch('updateReply') latest: string
  @Prop @Watch('updateReply') active: boolean
  @State private blocks: Block[] = []
  private reveal?: ReplyReveal
  private timer: number = -1

  aboutToAppear(): void {
    if (!this.start) {
      if (!this.row.tools) this.blocks = markdown(this.row.text)
      return
    }
    // A delayed mount after scrolling back must not replay a cached suffix.
    const fresh = this.active && Date.now() - this.start.at < 400
    this.reveal = new ReplyReveal(fresh ? this.start.prefix : this.latest, this.row.phase === 'commentary')
    this.updateReply()
  }

  aboutToDisappear(): void {
    clearTimeout(this.timer)
    this.reveal = undefined
  }

  private updateReply(): void {
    if (!this.reveal) return
    this.reveal.append(this.latest, Date.now())
    clearTimeout(this.timer)
    if (!this.active) this.reveal.finish()
    this.paintReply()
  }

  private paintReply(): void {
    if (!this.reveal) return
    const now = Date.now()
    const pending = this.reveal.advance(now)
    this.blocks = this.reveal.frame(now)
    this.timer = pending ? setTimeout(() => this.paintReply(), this.reveal.delay(now)) : -1
  }

  private tint(part: Part, color: string): string {
    return part.alpha === undefined ? color : '#' + part.alpha.toString(16).padStart(2, '0') + color.slice(1)
  }

  private muted(): string { return this.dark ? '#AAA9AD' : '#66666B' }
  private ink(): string { return this.dark ? '#F3F3F3' : '#202020' }
  private panel(): string { return this.dark ? '#27272A' : '#F4F4F6' }
  private link(): string { return this.dark ? '#96BCFF' : '#185ABB' }

  private openLink(url: string): void {
    if (!new RegExp('^https?://[^\\s]+$', 'i').test(url)) return
    this.getUIContext().showAlertDialog({
      title: '打开外部链接？', message: url,
      primaryButton: { value: '取消', action: () => {} },
      secondaryButton: { value: '打开', action: () => {
        const context = this.getUIContext().getHostContext() as common.UIAbilityContext
        context.openLink(url, { appLinkingOnly: false }).catch(() => {
          this.getUIContext().getPromptAction().showToast({ message: '未找到可打开该链接的应用' })
        })
      } }
    })
  }

  @Builder
  private code(text: string, label: string) {
    Column({space: 5}) {
      if (label) { Text(label).fontColor(this.muted()).fontSize(12) }
      Scroll() {
        Text(text).fontFamily('monospace').fontSize(14).fontColor(this.ink()).lineHeight(21)
          .copyOption(CopyOptions.LocalDevice)
      }.scrollable(ScrollDirection.Horizontal).align(Alignment.Start).width('100%').scrollBar(BarState.Off)
    }.alignItems(HorizontalAlign.Start).padding(11).borderRadius(11).width('100%').backgroundColor(this.panel())
  }

  @Builder
  private rich(block: Block) {
    if (block.kind === 'code' || block.kind === 'table') {
      this.code(block.text || '', block.label || '')
    } else if (block.kind === 'rule') {
      Divider().color(this.muted()).opacity(0.35)
    } else {
      Text() {
        ForEach(block.parts, (part: Part) => {
          if (part.href) {
            Span(part.text).fontColor(this.tint(part, this.link()))
              .decoration({type: TextDecorationType.Underline, color: this.tint(part, this.link())})
              .onClick(() => this.openLink(part.href || ''))
          } else {
            Span(part.text).fontWeight(part.style === 'strong' || block.kind === 'heading' ? FontWeight.Bold : FontWeight.Normal)
              .fontStyle(part.style === 'italic' ? FontStyle.Italic : FontStyle.Normal)
              .fontFamily(part.style === 'code' ? 'monospace' : 'HarmonyOS Sans')
              .decoration({type: part.style === 'strike' ? TextDecorationType.LineThrough : TextDecorationType.None})
              .fontColor(this.tint(part, block.kind === 'quote' ? this.muted() : this.ink()))
          }
        })
      }.fontSize(block.kind === 'heading' ? 19 : 16).lineHeight(block.kind === 'heading' ? 28 : 24)
        .copyOption(CopyOptions.LocalDevice).wordBreak(WordBreak.BREAK_WORD)
        .padding({left: block.kind === 'quote' ? 10 : 0})
        .border({width: {left: block.kind === 'quote' ? 2 : 0}, color: this.muted()})
    }
  }

  @Builder
  private details() {
    Row({space: 7}) {
      Text(this.row.tools?.[0].toolType === 'imageView' ? '▧' : '⌘').fontColor(this.muted()).fontSize(16)
      Text(this.row.text).fontColor(this.muted()).fontSize(14).lineHeight(20)
      Text(this.expanded ? '⌄' : '›').fontColor(this.muted()).fontSize(17)
    }.constraintSize({minHeight: 31}).onClick(() => { this.expanded = !this.expanded })
    if (this.expanded) {
      ForEach(this.row.tools, (tool: TimelineRow) => {
        Text((tool.title || '') + (tool.status === 'failed' ? ' · 失败' : ''))
          .fontColor(this.muted()).fontSize(13)
        if (tool.input) { this.code(tool.input, '') }
        if (tool.output) { this.code(tool.output, '输出') }
      })
    }
  }

  build() {
    Column({space: 6}) {
      ForEach(this.row.quotes || [], (quote: string) => {
        Text(quote).fontColor(this.muted()).fontSize(14).lineHeight(20).maxLines(4)
          .textOverflow({overflow: TextOverflow.Ellipsis}).padding(9).backgroundColor(this.panel()).borderRadius(9)
      })
      if (this.row.tools) { this.details() }
      ForEach(this.row.files || [], (file: FileRef) => {
        if (file.kind === 'image') {
          InlinePicture({file: file, load: this.load, show: this.show, dark: this.dark})
            .width(this.row.user ? '76%' : '92%')
        } else if (!this.row.tools || this.expanded) {
          Text('▤   ' + file.name + '    ›').fontColor(this.link()).backgroundColor(this.panel())
            .fontSize(14).maxLines(2).textOverflow({overflow: TextOverflow.Ellipsis})
            .padding(12).borderRadius(12).onClick(() => this.show(file))
        }
      })
      if (!this.row.tools && this.row.text) {
        Column({space: 6}) {
          ForEach(this.blocks, (block: Block) => { this.rich(block) })
        }.alignItems(HorizontalAlign.Start).constraintSize({maxWidth: this.row.user ? '92%' : '100%'})
          .padding(this.row.user ? {left: 14, right: 14, top: 9, bottom: 9} : 0)
          .borderRadius(this.row.user ? 19 : 0)
          .backgroundColor(this.row.user ? (this.dark ? '#1A4075' : '#DCEAFF') : Color.Transparent)
      }
    }.alignItems(this.row.user ? HorizontalAlign.End : HorizontalAlign.Start)
      .width('100%').padding({top: this.row.tools ? 2 : 8, bottom: this.row.tools ? 2 : 7})
      .onSizeChange((before: SizeOptions, after: SizeOptions) => {
        if (this.active && before.height !== after.height) this.onGrow()
      })
  }
}
