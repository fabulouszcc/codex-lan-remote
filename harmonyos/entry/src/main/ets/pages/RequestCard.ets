import { Approval, Change, Command, Form, Question, Option, formAnswers } from '../gateway/Protocol'

// Mounted with a request-scoped ForEach key. A changed request or turn
// discards edits, while an unchanged snapshot preserves in-progress answers.
@Component
export struct RequestCard {
  form?: Form
  approval?: Approval
  threadId: string = ''
  submit: (c: Command) => void = () => {}
  @Prop allowed: boolean
  @Prop dark: boolean
  @State private minimized: boolean = false
  @State private field: number = 0
  @State private values: string[] = []
  @State private custom: boolean[] = []
  @State private drafts: string[] = []

  aboutToAppear(): void {
    const fields = this.form?.questions || []
    this.values = fields.map((q: Question) => q.isSecret ? '' : q.options?.[0]?.label || '')
    this.custom = fields.map((q: Question) => !q.options?.length)
    this.drafts = fields.map(() => '')
  }

  private ink(): string { return this.dark ? '#F6F6F7' : '#19191B' }
  private weak(): string { return this.dark ? '#A3A3A9' : '#63636A' }
  private accent(): string { return this.dark ? '#97BDFF' : '#215DB0' }
  private panel(): string { return this.dark ? '#29292B' : '#F8F8F9' }
  private selected(): string { return this.dark ? '#233E65' : '#E2EDFF' }
  private question(): Question | undefined { return this.form?.questions[this.field] }
  private decisionText(d: string): string {
    return d === 'accept' ? '允许' : d === 'decline' ? '拒绝' : '取消操作'
  }
  private title(): string {
    if (this.approval) return this.approval.kind === 'file' ? '确认文件修改' : '确认执行命令'
    return '等待回答' + ((this.form?.questions.length || 0) > 1 ?
      '   ' + (this.field + 1) + ' / ' + this.form?.questions.length : '')
  }
  private last(): boolean { return this.field + 1 === this.form?.questions.length }
  private collapse(): void {
    this.minimized = !this.minimized
    if (!this.minimized) return
    this.form?.questions.forEach((q: Question, i: number) => {
      if (q.isSecret) {
        this.values[i] = ''
        this.drafts[i] = ''
        this.field = Math.min(i, this.field)
      }
    })
  }
  private advance(): void {
    if (!this.form || !this.allowed) return
    if (!this.last()) { this.field++; return }
    const answers = formAnswers(this.form, this.values)
    if (!answers) return
    this.submit({ op: 'answer', threadId: this.threadId, turnId: this.form.turnId, requestId: this.form.id, answers: answers })
  }

  @Builder
  private questionField(q: Question) {
    Column({space: 8}) {
      Text(q.title).fontColor(this.ink()).fontWeight(FontWeight.Medium).fontSize(16).lineHeight(23)
        .width('100%').copyOption(q.isSecret ? CopyOptions.None : CopyOptions.LocalDevice)
      ForEach(q.options || [], (o: Option, index: number) => {
        Row({space: 9}) {
          Text((index + 1).toString()).fontColor(this.weak()).fontSize(14)
          Column({space: 3}) {
            Text(o.label).fontColor(this.ink()).fontSize(15).lineHeight(22)
            if (o.description) { Text(o.description).fontSize(13).lineHeight(19).fontColor(this.weak()) }
          }.alignItems(HorizontalAlign.Start).layoutWeight(1)
          if (!this.custom[this.field] && this.values[this.field] === o.label) {
            Text('✓').fontColor(this.accent()).fontSize(16)
          }
        }.width('100%').padding(10).borderRadius(11)
          .backgroundColor(!this.custom[this.field] && this.values[this.field] === o.label ?
            this.selected() : Color.Transparent)
          .enabled(this.allowed).onClick(() => { this.custom[this.field] = false; this.values[this.field] = o.label })
      })
      if (!q.options?.length || q.isOther) {
        TextInput({ text: this.drafts[this.field], placeholder: q.placeholder || (q.options?.length ? '其他回答' : '输入回答') })
          .maxLength(16000).type(q.isSecret ? InputType.Password : InputType.Normal).showPasswordIcon(!q.isSecret)
          .placeholderColor(this.weak()).fontColor(this.ink()).borderRadius(11).enabled(this.allowed)
          .onFocus(() => { this.custom[this.field] = true; this.values[this.field] = this.drafts[this.field] })
          .onChange((value: string) => {
            this.custom[this.field] = true
            this.drafts[this.field] = value
            this.values[this.field] = value
          })
      }
    }.width('100%').alignItems(HorizontalAlign.Start)
  }

  @Builder
  private review(r: Approval) {
    Column({space: 6}) {
      if (r.reason) { Text(r.reason).fontColor(this.ink()).fontSize(15) }
      if (r.cwd) { Text(r.cwd).fontColor(this.weak()).fontSize(13).copyOption(CopyOptions.LocalDevice) }
      if (r.command) {
        Text(r.command).fontColor(this.ink()).fontFamily('monospace').fontSize(14).copyOption(CopyOptions.LocalDevice)
      }
      ForEach(r.changes || [], (item: Change) => {
        Text(item.path).fontSize(14).fontColor(this.ink()).fontWeight(FontWeight.Medium).copyOption(CopyOptions.LocalDevice)
        if (item.diff) {
          Text(item.diff).fontSize(13).fontFamily('monospace').fontColor(this.weak()).copyOption(CopyOptions.LocalDevice)
        }
      })
    }.width('100%').alignItems(HorizontalAlign.Start)
  }

  build() {
    Column({space: 7}) {
      Row() {
        Text(this.minimized ? '继续处理 · ' + this.title() : this.title()).fontColor(this.accent())
          .fontSize(14).fontWeight(FontWeight.Medium).layoutWeight(1)
        Text(this.minimized ? '展开  ›' : '暂不回复').fontColor(this.weak()).fontSize(13)
      }.height(30).width('100%').onClick(() => this.collapse())
      if (!this.minimized) {
        Scroll() {
          if (this.approval) {
            this.review(this.approval)
          } else {
            Column() {
              ForEach(this.question() ? [this.question()] : [], (q: Question) => {
                this.questionField(q)
              }, (q: Question) => q.id)
            }
          }
        }.width('100%').constraintSize({maxHeight: 220}).scrollBar(BarState.Off)
        if (!this.allowed) {
          Text(this.form?.submitting || this.approval?.submitting ? '已提交，等待电脑确认' : '当前不可提交，请在电脑处理')
            .fontColor(this.weak()).fontSize(13)
        } else if (this.approval) {
          Row({space: 5}) {
            ForEach(this.approval.decisions.filter((d: string) => ['accept', 'decline', 'cancel'].includes(d)), (d: string) => {
              Button(this.decisionText(d)).fontSize(14).height(38).layoutWeight(1)
                .fontColor(d === 'accept' ? this.panel() : this.ink())
                .backgroundColor(d === 'accept' ? this.ink() : Color.Transparent)
                .onClick(() => {
                  if (this.approval) this.submit({ op: 'approve', threadId: this.threadId,
                    turnId: this.approval.turnId, requestId: this.approval.id, decision: d })
                })
            })
          }.width('100%')
        } else {
          Row({space: 10}) {
            if (this.field > 0) {
              Button('上一题').fontColor(this.ink()).backgroundColor(Color.Transparent).height(38)
                .onClick(() => { this.field-- })
            }
            Blank()
            Button(this.last() ? '提交' : '下一题').fontSize(15).height(38)
              .fontColor(this.panel()).backgroundColor(this.ink())
              .enabled(!!this.values[this.field]?.trim()).onClick(() => this.advance())
          }.width('100%')
        }
      }
    }.width('100%').padding({left: 13, right: 13, top: 7, bottom: 9}).borderRadius(17)
      .backgroundColor(this.panel()).margin({bottom: 7})
  }
}
