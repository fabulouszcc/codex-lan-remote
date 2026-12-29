export interface Anchor { index: number; text: string; response: string }

@Component
export struct ConversationRail {
  @Prop dark: boolean
  @Prop anchors: Anchor[]
  @Prop active: number
  jump: (index: number) => void = () => {}
  directory: () => void = () => {}
  @State private focused: number = -1
  @State private y: number = 0
  private railHeight: number = 1
  private cancelled: boolean = false

  private hit(touch: TouchObject): void {
    if (touch.x < -28) this.cancelled = true
    if (this.cancelled) { this.focused = -1; return }
    const pct = Math.max(0, Math.min(1, touch.y / this.railHeight))
    this.focused = Math.min(this.anchors.length - 1, Math.floor(pct * this.anchors.length))
    this.y = (this.railHeight - 120) * (pct - 0.5)
  }

  private markers(): number[] {
    const count = Math.min(22, this.anchors.length)
    const positions: number[] = []
    for (let i = 0; i < count; i++) positions.push(Math.floor(this.anchors.length * i / count))
    return positions
  }

  private highlighted(i: number): boolean {
    const current = this.focused >= 0 ? this.focused : this.active
    const points = this.markers()
    return points[i] <= current && (i + 1 === points.length || points[i + 1] > current)
  }

  build() {
    Row() {
      if (this.focused >= 0 && this.anchors[this.focused]) {
        Column({space: 6}) {
          Text((this.focused + 1) + ' / ' + this.anchors.length + '  ·  松手定位，左滑取消').fontSize(12)
            .fontColor(this.dark ? '#BABABC' : '#66666B')
          Text(this.anchors[this.focused].text).fontSize(15).fontColor(this.dark ? '#F3F3F4' : '#202022')
            .maxLines(3).textOverflow({overflow: TextOverflow.Ellipsis})
          if (this.anchors[this.focused].response) {
            Text(this.anchors[this.focused].response).fontSize(13).fontColor(this.dark ? '#BABABC' : '#66666B')
              .maxLines(2).textOverflow({overflow: TextOverflow.Ellipsis})
          }
        }.width('76%').padding(12).borderRadius(15).backgroundColor(this.dark ? '#313134' : '#F5F5F7')
          .alignItems(HorizontalAlign.Start).translate({y: this.y}).shadow({radius: 12, color: '#25000000'})
          .hitTestBehavior(HitTestMode.None)
      }
      Column() {
        ForEach(this.markers(), (entry: number, i: number) => {
          Row().height(2).width(this.highlighted(i) ? 13 : 7).borderRadius(1)
            .backgroundColor(this.highlighted(i) ? (this.dark ? '#E9E9EE' : '#303035') : '#88888880')
        })
      }.height('100%').width(36).padding({right: 5}).justifyContent(FlexAlign.SpaceAround)
        .alignItems(HorizontalAlign.End).accessibilityText('拖动定位提问，双击查看全部')
        .onAreaChange((old: Area, area: Area) => { this.railHeight = Math.max(1, Number(area.height)) })
        .onTouch((event: TouchEvent) => {
          if (event.type === TouchType.Down) this.cancelled = false
          if (event.type === TouchType.Cancel) this.focused = -1
          else if (event.type === TouchType.Up) {
            if (this.focused >= 0 && this.anchors[this.focused]) this.jump(this.anchors[this.focused].index)
            this.focused = -1
          } else if (event.touches.length) this.hit(event.touches[0])
        })
        .gesture(TapGesture({count: 2}).onAction(() => this.directory()))
    }.height(Math.min(242, Math.max(92, this.anchors.length * 14)))
      .constraintSize({maxHeight: '78%'}).justifyContent(FlexAlign.End)
  }
}
