// The overlaid ArkUI Slider provides native keyboard and accessibility
// semantics. Drawing the track separately keeps the thumb and ticks in the
// same positions as the Android 24 vp track at every width.
@Component
export struct EffortTrack {
  @Prop @Watch('draw') index: number
  @Prop @Watch('draw') count: number
  @Prop @Watch('draw') dark: boolean
  @Prop @Watch('animateGlow') extra: boolean
  @Prop @Watch('animateGlow') fast: boolean
  private context: CanvasRenderingContext2D = new CanvasRenderingContext2D(new RenderingContextSettings(true))
  private mounted: boolean = false
  private timer: number = -1

  aboutToDisappear(): void {
    this.mounted = false
    clearInterval(this.timer)
  }

  private animateGlow(): void {
    clearInterval(this.timer)
    this.draw()
    if (this.mounted && this.extra) this.timer = setInterval(() => this.draw(), 40)
  }

  private dot(x: number, y: number, r: number, color: string): void {
    this.context.beginPath()
    this.context.arc(x, y, r, 0, Math.PI * 2)
    this.context.fillStyle = color
    this.context.fill()
  }

  private draw(): void {
    if (!this.mounted) return
    const c = this.context
    const w = c.width
    const y = c.height / 2
    if (w <= 28 || y < 12) return
    const n = Math.max(1, this.count)
    const x = n === 1 ? w / 2 : 14 + (w - 28) * this.index / (n - 1)
    c.clearRect(0, 0, w, 2 * y)
    c.save()
    c.beginPath()
    c.arc(12, y, 12, Math.PI * 0.5, Math.PI * 1.5)
    c.arc(w - 12, y, 12, Math.PI * 1.5, Math.PI * 2.5)
    c.closePath()
    c.clip()
    c.fillStyle = this.dark ? '#464546' : '#E7E7EA'
    c.fillRect(0, 0, w, y * 2)
    if (this.extra) {
      const gradient = c.createLinearGradient(0, 0, w, 0)
      gradient.addColorStop(0, '#004EE9')
      gradient.addColorStop(0.33, '#5849ED')
      gradient.addColorStop(0.67, '#A065FB')
      gradient.addColorStop(1, '#B67BFF')
      c.fillStyle = gradient
    } else c.fillStyle = '#4796FF'
    c.fillRect(0, 0, x, y * 2)
    if (this.extra) {
      const duration = this.fast ? 1400 : 2600
      const phase = (Date.now() % duration) / duration
      for (let i = 0; i < 20; i++) {
        const u = (i * 0.173 + phase * (this.fast ? 1.4 : 0.7)) % 1
        const px = 12 + u * (w - 24)
        if (px >= x) continue
        c.globalAlpha = 0.82 * (0.35 + 0.65 * Math.abs(Math.sin(i * 2.7 + phase * Math.PI * 2)))
        this.dot(px, y + Math.sin(i * 17.3) * 7, i % 5 === 0 ? 1.2 : 0.65, '#EDDFFF')
      }
      c.globalAlpha = 1
    }
    for (let i = 0; i < n; i++) {
      if (!this.extra || i > this.index) {
        this.dot(n === 1 ? x : 14 + (w - 28) * i / (n - 1), y, 2,
          i <= this.index ? 'rgba(255,255,255,0.44)' : '#939398')
      }
    }
    c.restore()
    this.dot(x, y + 0.5, 14.6, 'rgba(0,0,0,0.15)')
    this.dot(x, y, 14, '#FFFFFF')
  }

  build() {
    Canvas(this.context).width('100%').height('100%').hitTestBehavior(HitTestMode.None)
      .onReady(() => { this.mounted = true; this.animateGlow() })
      .onAreaChange(() => this.draw())
  }
}
