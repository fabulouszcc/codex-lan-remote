import { Model, ModelChoice, ServiceTier } from '../gateway/Protocol'
import { modelName, effortLabel, steps, stepIndex, initialEffort } from '../gateway/ModelPresentation'
import { EffortTrack } from './EffortTrack'

// ArkUI Path.commands() interprets raw path coordinates as physical pixels.
// Draw in a logical 24-unit box so the stroke and shape scale together.
@Component
struct ModelGlyph {
  kind: string = ''
  @Prop @Watch('paintIcon') tint: string
  @Prop @Watch('paintIcon') filled: boolean = false
  private canvas: CanvasRenderingContext2D = new CanvasRenderingContext2D(new RenderingContextSettings(true))
  private ready: boolean = false

  private paintIcon(): void {
    if (!this.ready) return
    const c = this.canvas
    c.clearRect(0, 0, c.width, c.height)
    c.save()
    c.scale(c.width / 24, c.height / 24)
    c.lineWidth = this.kind === 'orbit' ? 2.4 : 1.95
    c.lineCap = 'round'
    c.lineJoin = 'round'
    c.strokeStyle = this.tint
    c.fillStyle = this.tint
    c.beginPath()
    if (this.kind === 'speed') {
      c.moveTo(13, 3)
      c.lineTo(5, 13)
      c.lineTo(11, 13)
      c.lineTo(9, 21)
      c.lineTo(19, 10)
      c.lineTo(13, 10)
      c.closePath()
    } else if (this.kind === 'reset') {
      c.arc(12, 12, 8, -145 * Math.PI / 180, 165 * Math.PI / 180)
      c.moveTo(4, 4)
      c.lineTo(4, 10)
      c.lineTo(10, 10)
    } else {
      c.moveTo(12, 12)
      c.bezierCurveTo(4, 0, 0, 16, 7, 16)
      c.bezierCurveTo(12, 16, 13, 8, 17, 8)
      c.bezierCurveTo(24, 8, 20, 24, 12, 12)
    }
    if (this.filled) c.fill()
    else c.stroke()
    c.restore()
  }

  build() {
    Canvas(this.canvas).width(this.kind === 'orbit' ? 19 : 20).height(this.kind === 'orbit' ? 19 : 20)
      .hitTestBehavior(HitTestMode.None).onReady(() => { this.ready = true; this.paintIcon() })
  }
}

@Component
export struct ModelMenu {
  models: Model[] = []
  desktop: ModelChoice = { model: '', effort: '' }
  draft?: ModelChoice
  nextTurn: boolean = true
  save: (choice?: ModelChoice) => Promise<boolean> = () => Promise.resolve(false)
  dismiss: () => void = () => {}
  @Prop dark: boolean
  @Prop available: number
  @State private selected: string = ''
  @State private confirmed: string = ''
  @State private preview: string = ''
  @State private fast: boolean = false
  @State private choosing: boolean = false
  @State private sending: boolean = false
  @State private tracking: boolean = false
  @State private levels: string[] = []
  @State private point: number = 0
  private origin: number = 0
  private cancelled: boolean = false
  private list: Scroller = new Scroller()

  aboutToAppear(): void {
    const current = this.draft || this.desktop
    this.selected = current.model
    this.fast = this.desktop.serviceTier === 'priority'
    if (!this.current() && !this.nextTurn) this.selected = this.models[0]?.model || ''
    this.showLevel(current.effort)
    if (!this.current()) this.openList()
  }

  private current(): Model | undefined {
    return this.models.find((m: Model) => m.model === this.selected)
  }

  private showLevel(level: string): void {
    const model = this.current()
    this.confirmed = model ? initialEffort(model.efforts, level, model.defaultEffort) : ''
    this.preview = this.confirmed
    this.levels = steps(model?.efforts || [], this.confirmed, this.nextTurn)
    this.point = stepIndex(this.levels, this.confirmed)
    this.tracking = false
    this.choosing = false
  }

  private title(): string {
    return modelName(this.selected, this.current()?.displayName) + '  ›'
  }

  private ink(): string { return this.dark ? '#F3F3F3' : '#202020' }
  private muted(): string { return this.dark ? '#AAA9AD' : '#66666B' }
  private extra(value: string): boolean { return value === 'ultra' || (this.nextTurn && value === 'persistent') }
  private tint(): string {
    if (!this.nextTurn) return this.extra(this.preview) ? '#B079FF' : '#4189FB'
    return this.extra(this.preview) ? (this.dark ? '#B47BFF' : '#7936C7') : (this.dark ? '#76B4FF' : '#1267C5')
  }
  private speedAvailable(): boolean {
    return !this.nextTurn && !!this.current()?.serviceTiers?.some((tier: ServiceTier) => tier.id === 'priority')
  }
  private tip(text: string): void {
    this.getUIContext().getPromptAction().showToast({message: text})
  }

  private openList(): void {
    if (this.sending) return
    this.choosing = true
    const index = this.models.findIndex((m: Model) => m.model === this.selected)
    if (index > 0) {
      setTimeout(() => {
        if (this.choosing) this.list.scrollTo({xOffset: 0,
          yOffset: Math.max(0, index * (this.nextTurn ? 42 : 36) - this.listHeight() / 2)})
      }, 50)
    }
  }

  private listHeight(): number {
    return Math.max(36, Math.min(this.available - (this.nextTurn ? 46 : 104),
      this.models.length * (this.nextTurn ? 42 : 36)))
  }

  private async choose(m: Model): Promise<void> {
    if (this.sending) return
    if (m.model === this.selected) { this.choosing = false; return }
    const preferred = m.model === this.desktop.model ? this.desktop.effort : this.confirmed
    const effort = initialEffort(m.efforts, this.nextTurn ? preferred : m.defaultEffort, m.defaultEffort)
    if (!effort) { this.tip('电脑未提供此模型可用的强度'); return }
    this.sending = true
    if (await this.save({model: m.model, effort: effort})) {
      this.selected = m.model
      this.showLevel(effort)
      if (!this.nextTurn) this.dismiss()
    }
    this.sending = false
  }

  private async resetChoice(): Promise<void> {
    if (this.sending) return
    if (!this.nextTurn) {
      const value = this.current()?.defaultEffort || ''
      if (this.levels.includes(value)) this.commit(value)
      return
    }
    if (await this.save(undefined)) {
      this.selected = this.desktop.model
      if (this.current()) this.showLevel(this.desktop.effort)
      else this.dismiss()
    }
  }

  private async commit(level: string, tier?: string): Promise<void> {
    if (this.sending || !this.current()?.efforts.includes(level)) return
    this.tracking = false
    this.preview = level
    this.point = level === 'persistent' && this.nextTurn ? this.point : stepIndex(this.levels, level)
    if (level === this.confirmed && !tier) return
    const choice: ModelChoice = { model: this.selected, effort: level }
    if (tier) choice.serviceTier = tier
    this.sending = true
    if (await this.save(choice)) {
      this.confirmed = level
      if (tier) this.fast = tier === 'priority'
    } else {
      this.preview = this.confirmed
      this.point = stepIndex(this.levels, this.confirmed)
    }
    this.sending = false
  }

  private toggleFast(): void {
    if (this.nextTurn) this.tip('当前桌面接口不支持从手机调整速度，请在电脑上切换。')
    else if (this.speedAvailable()) this.commit(this.confirmed, this.fast ? 'default' : 'priority')
  }

  private persistent(held: boolean): void {
    if (!this.current()?.efforts.includes('persistent')) {
      this.tip('当前桌面未提供 Persistent 选项，请在电脑上设置。')
    } else if (held) this.commit('persistent')
    else if (this.confirmed === 'persistent' && this.levels.length) this.commit(this.levels[this.point])
    else this.tip('继续按住即可启用 Persistent')
  }

  private touch(event: TouchEvent): void {
    if (event.type === TouchType.Down) {
      this.cancelled = false
      this.origin = this.point
    } else if (event.type === TouchType.Cancel) {
      this.cancelled = true
      this.tracking = false
      this.point = this.origin
      this.preview = this.confirmed
    }
  }

  private slide(position: number, mode: SliderChangeMode): void {
    if (this.cancelled || this.sending || !this.levels.length) return
    this.point = Math.min(this.levels.length - 1, Math.max(0, Math.round(position)))
    this.tracking = mode === SliderChangeMode.Begin || mode === SliderChangeMode.Moving
    this.preview = this.levels[this.point]
    if (!this.tracking) this.commit(this.preview)
  }

  @Builder
  private speedIcon() {
    Stack() {
      ModelGlyph({kind: 'speed', tint: this.fast ? this.tint() : this.muted(), filled: this.fast})
    }.width(this.nextTurn ? 40 : 34).height(this.nextTurn ? 40 : 34)
      .accessibilityText(this.fast ? '快速模式' : '标准速度')
      .backgroundColor(this.fast && !this.nextTurn ? (this.dark ? '#3B3B3B' : '#E5E5E8') : Color.Transparent)
      .borderRadius(10).enabled(this.nextTurn || this.speedAvailable())
      .opacity(!this.nextTurn && !this.speedAvailable() ? 0.35 : this.sending ? 0.55 : 1)
      .onClick(() => this.toggleFast())
  }

  @Builder
  private resetIcon() {
    Stack() {
      ModelGlyph({kind: 'reset', tint: this.muted()})
    }.width(this.nextTurn ? 40 : 34).height(this.nextTurn ? 40 : 34)
      .accessibilityText(this.nextTurn ? '重置为默认，跟随电脑' : '恢复默认推理强度')
      .onClick(() => this.resetChoice())
  }

  @Builder
  private orbit() {
    Stack() {
      Stack() {
        ModelGlyph({kind: 'orbit', tint: this.preview === 'persistent' ? '#8B47DF' : '#484848'})
      }.width(28).height(28).borderRadius(14).backgroundColor('#FFFFFF')
    }.width(40).height(44).accessibilityText('Persistent')
      .gesture(GestureGroup(GestureMode.Exclusive,
        LongPressGesture({duration: 500}).onAction(() => this.persistent(true)),
        TapGesture().onAction(() => this.persistent(false))))
  }

  @Builder
  private sliderBar() {
    Stack() {
      EffortTrack({index: this.point, count: this.levels.length, extra: this.extra(this.preview),
        fast: this.fast, dark: this.dark})
      Slider({value: this.point, min: 0, max: Math.max(1, this.levels.length - 1), step: 1, style: SliderStyle.OutSet})
        .width('100%').height('100%').blockSize({width: 28, height: 28}).opacity(0)
        .enabled(this.levels.length > 1 || (this.levels.length === 1 && this.confirmed !== this.levels[0]))
        .accessibilityText('思考强度，' + effortLabel(this.preview) + '，左右滑动调整')
        .onTouch((event: TouchEvent) => this.touch(event))
        .onChange((value: number, mode: SliderChangeMode) => this.slide(value, mode))
    }.height(this.nextTurn ? 44 : 46).layoutWeight(1)
  }

  @Builder
  private compact() {
    Row() {
      this.speedIcon()
      Column() {
        Text(effortLabel(this.preview) || '选择强度').fontSize(this.nextTurn ? 14 : 16)
          .fontWeight(this.nextTurn ? FontWeight.Bold : FontWeight.Normal)
          .fontColor(this.tint()).height(this.nextTurn ? 22 : 34).maxLines(1)
        if (this.nextTurn) {
          Text(this.title()).height(18).fontSize(13).fontColor(this.muted())
            .maxLines(1).textOverflow({overflow: TextOverflow.Ellipsis})
        }
      }.layoutWeight(1).padding({top: this.nextTurn ? 8 : 0})
        .accessibilityText('选择模型，' + this.selected + '，' + effortLabel(this.preview))
        .onClick(() => this.openList())
      this.resetIcon()
    }.alignItems(VerticalAlign.Top).width('100%')
    if (!this.nextTurn) {
      Text(this.title()).height(22).fontSize(13).fontColor(this.muted()).width('100%')
        .maxLines(1).textAlign(TextAlign.Center).onClick(() => this.openList())
    }
    if (this.nextTurn && this.extra(this.tracking ? this.confirmed : this.preview)) {
      Text('使用额度消耗更快').height(24).fontSize(12).fontColor(this.muted()).opacity(this.extra(this.preview) ? 1 : 0)
    }
    Row() {
      this.sliderBar()
      if (this.nextTurn) { this.orbit() }
    }.padding({left: this.nextTurn ? 8 : 0, right: this.nextTurn ? 2 : 0}).width('100%')
  }

  @Builder
  private choices() {
    Text('选择模型').fontSize(13).fontColor(this.muted()).height(34).width('100%')
      .padding({left: this.nextTurn ? 10 : 0}).onClick(() => { if (this.current()) this.choosing = false })
    if (!this.nextTurn) {
      Text('默认').fontSize(15).fontColor(this.ink()).width('100%').height(22)
      Text('推荐模型集').fontSize(13).fontColor(this.muted()).width('100%').height(24)
    }
    Scroll(this.list) {
      Column() {
        ForEach(this.models, (m: Model) => {
          Row() {
            Text(modelName(m.model, m.displayName)).fontSize(15).fontColor(this.ink())
              .layoutWeight(1).maxLines(1).textOverflow({overflow: TextOverflow.Ellipsis})
            if (this.selected === m.model) {
              Text('✓').fontSize(17).fontColor(this.ink()).textAlign(TextAlign.Center).width(22)
            }
          }.width('100%').height(this.nextTurn ? 42 : 36).padding({left: this.nextTurn ? 11 : 0, right: this.nextTurn ? 11 : 0})
            .accessibilityText('选择模型 ' + modelName(m.model, m.displayName) + (this.selected === m.model ? '，已选' : ''))
            .onClick(() => this.choose(m))
        }, (m: Model) => m.model)
      }.width('100%')
    }.height(this.listHeight()).width('100%').scrollBar(BarState.Off)
  }

  build() {
    Column() {
      if (this.choosing) { this.choices() }
      else { this.compact() }
    }.width('100%').enabled(!this.sending)
      .padding(this.nextTurn ? (this.choosing ? 5 : {left: 4, right: 4, top: 1, bottom: 3}) :
        (this.choosing ? {left: 14, right: 14, top: 10, bottom: 12} : {left: 12, right: 12, top: 4, bottom: 6}))
      .backgroundColor(this.dark ? (this.nextTurn ? '#2D2B2B' : '#2A2A2A') : '#FFFFFF')
      .border({width: this.nextTurn ? 0.5 : 1, color: this.dark ? '#414041' : '#DDDDDD', radius: this.nextTurn ? 18 : 22})
      .shadow({radius: 15, offsetY: 4, color: this.dark ? '#58000000' : '#29000000'})
  }
}
