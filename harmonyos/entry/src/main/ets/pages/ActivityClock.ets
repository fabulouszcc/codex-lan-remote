import { elapsed } from '../gateway/Protocol'

@Component
export struct ActivityClock {
  @Prop start: number
  @Prop persistent: boolean
  @Prop dark: boolean
  @State private now: number = Date.now()
  private timer: number = -1

  aboutToAppear(): void {
    this.timer = setInterval(() => { this.now = Date.now() }, 1000)
  }
  aboutToDisappear(): void { clearInterval(this.timer) }

  build() {
    Row({space: 8}) {
      if (this.persistent) { Divider().layoutWeight(1) }
      Text((this.persistent ? '处理中  ' : '') + elapsed(this.now - this.start)).fontSize(13)
        .fontColor(this.dark ? '#A8A8AB' : '#66666B')
      if (this.persistent) { Divider().layoutWeight(1) }
    }.padding({left: 10, right: 10, top: 6, bottom: 4}).width('100%')
  }
}
