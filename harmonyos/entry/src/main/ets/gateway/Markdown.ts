// Parse a small display-only subset. Never render HTML or fetch Markdown
// resources. Image bytes must be supplied by a matching gateway FileRef.
export interface Part { text: string; style?: string; href?: string; alpha?: number }
export interface Block { kind: string; parts: Part[]; text?: string; label?: string }

function fragments(text: string): Part[] {
  const found: Part[] = []
  const pattern = new RegExp('(!?\\[[^\\]\\n]{1,300}\\]\\([^\\)\\n]{1,2048}\\)|[*][*][^*\\n]+[*][*]|`[^`\\n]+`|~~[^~\\n]+~~|[*][^*\\n]+[*])', 'g')
  let cursor = 0
  let match = pattern.exec(text)
  while (match && found.length < 256) {
    if (match.index > cursor) found.push({ text: text.slice(cursor, match.index) })
    const token = match[0]
    if (token.startsWith('[') || token.startsWith('![')) {
      const split = token.indexOf('](')
      const url = token.slice(split + 2, -1)
      const label = token.slice(token.indexOf('[') + 1, split)
      if (!token.startsWith('!') && new RegExp('^https?://[^\\s]+$', 'i').test(url)) {
        found.push({ text: label, style: 'link', href: url })
      } else found.push({ text: label })
    } else if (token.startsWith('**')) found.push({ text: token.slice(2, -2), style: 'strong' })
    else if (token.startsWith('~~')) found.push({ text: token.slice(2, -2), style: 'strike' })
    else found.push({ text: token.slice(1, -1), style: token.startsWith('`') ? 'code' : 'italic' })
    cursor = match.index + token.length
    match = pattern.exec(text)
  }
  if (cursor < text.length) found.push({ text: text.slice(cursor) })
  return found
}

export function markdown(source: string): Block[] {
  const result: Block[] = []
  const rows = source.split('\n')
  let i = 0
  while (i < rows.length) {
    if (result.length >= 200) {
      result.push({kind: 'text', parts: [{text: rows.slice(i).join('\n')}]})
      break
    }
    const line = rows[i++].trim()
    if (!line) continue
    const fence = line.slice(0, 3)
    if (fence === '```' || fence === '~~~') {
      const code: string[] = []
      while (i < rows.length && !rows[i].trim().startsWith(fence)) code.push(rows[i++])
      i++
      result.push({ kind: 'code', label: line.slice(3).trim(), parts: [], text: code.join('\n') })
      continue
    }
    if (line.startsWith('|') && rows[i]?.trim().startsWith('|')) {
      const table: string[] = [line]
      while (i < rows.length && rows[i].trim().startsWith('|')) table.push(rows[i++].trim())
      result.push({ kind: 'table', parts: [], text: table.join('\n') })
      continue
    }
    const header = new RegExp('^#{1,6} +').exec(line)
    if (header) result.push({ kind: 'heading', parts: fragments(line.slice(header[0].length)) })
    else if (line.startsWith('> ')) result.push({ kind: 'quote', parts: fragments(line.slice(2)) })
    else if (new RegExp('^[-*+] +').test(line)) result.push({ kind: 'list', parts: fragments('•  ' + line.slice(2)) })
    else if (line === '---' || line === '***') result.push({ kind: 'rule', parts: [] })
    else result.push({ kind: 'text', parts: fragments(line) })
  }
  return result
}

// Advance visible Markdown text, never the source spelling of links or emphasis.
// Keep one clock per live reply. A new packet extends the queue without restarting it.
const REPLY_TICK = 33
const MAX_DURATION = 5700
const MAX_FRAMES = 200
interface Batch { start: number; end: number; at: number }

// API 12 lacks Intl.Segmenter. Match whole emoji chains, flags, accents and
// variation selectors. Keep complex shaping runs together on this runtime.
function boundaries(suffix: string): number[] {
  const base = '(?:[\\u{1f1e6}-\\u{1f1ff}]{2}|[\\u0900-\\u11ff\\ua800-\\uaaff]+|.)'
  const marks = '[\\p{M}\\u{1f3fb}-\\u{1f3ff}\\u{e0020}-\\u{e007f}]*'
  const ends: number[] = []
  try {
    const cluster = new RegExp(base + marks + '(?:\\u200d' + base + marks + ')*\\u200d?', 'gsu')
    while (cluster.exec(suffix)) ends.push(cluster.lastIndex)
  } catch {
    // Even without Unicode properties, advance ordinary CJK/ASCII text
    // and keep any unsupported shaping runs intact.
    const fallback = new RegExp('[ -~\\u3400-\\u9fff][^ -~\\u3400-\\u9fff]*|[^ -~\\u3400-\\u9fff]+', 'g')
    while (fallback.exec(suffix)) ends.push(fallback.lastIndex)
  }
  return ends
}

function visibleBody(blocks: Block[]): string {
  return blocks.map((block: Block) => block.parts.map((part: Part) => part.text).join('')).join('')
}

export class ReplyReveal {
  private blocks: Block[] = []
  private target: string
  private shown: number
  private ends: number[] = []
  private next: number = 0
  private frames: number = 0
  private stride: number = 1
  private interval: number = REPLY_TICK
  private tick: number = -1
  private fadeMs: number
  private batches: Batch[] = []

  constructor(prefix: string, commentary: boolean = false) {
    this.fadeMs = commentary ? 150 : 220
    this.blocks = markdown(prefix)
    this.target = visibleBody(this.blocks)
    this.shown = this.target.length
  }

  append(source: string, now: number): void {
    this.advance(now)
    this.blocks = markdown(source)
    const text = visibleBody(this.blocks)
    const prefix = this.target
    this.target = text
    if (!text || !text.startsWith(prefix)) {
      this.finish()
      return
    }
    if (text === prefix) return
    // A later packet may add a modifier, accent or ZWJ sequence to the last
    // visible glyph. Merge it into the opaque prefix instead of tinting half.
    const base = Math.max(0, this.shown - 64)
    const ends = boundaries(text.slice(base)).map((end: number) => base + end)
    if (this.shown && !ends.includes(this.shown)) {
      this.shown = ends.find((end: number) => end > this.shown) ?? text.length
      this.batches = []
    }
    if (this.fadeMs === 150) {
      // Progress commentary fades as a unit without delaying any text.
      if (this.shown < text.length) this.batches.push({ start: this.shown, end: text.length, at: now })
      this.shown = text.length
    } else {
      const pending = this.next < this.ends.length
      this.ends = ends.filter((end: number) => end > this.shown)
      this.next = 0
      if (!pending && this.ends.length) this.expose(1, now)
      // Spread large packets across the entire budget rather than flushing
      // the backlog at the deadline. A completion does not reset this clock.
      const remaining = this.ends.length - this.next
      this.frames = Math.min(remaining, MAX_FRAMES)
      if (this.frames) {
        this.interval = Math.min(REPLY_TICK, Math.floor(MAX_DURATION / this.frames))
        this.stride = remaining / this.frames
        this.tick = pending ? Math.min(this.tick, now + this.interval) : now + this.interval
      }
    }
    if (this.tick < 0) this.tick = now
  }

  finish(): void {
    this.shown = this.target.length
    this.ends = []
    this.next = 0
    this.tick = -1
    this.frames = 0
    this.batches = []
  }

  private expose(count: number, at: number): void {
    this.next = Math.min(this.ends.length, this.next + count)
    const end = this.ends[this.next - 1]
    this.batches.push({start: this.shown, end: end, at: at})
    this.shown = end
  }

  delay(now: number): number {
    return this.frames ? Math.max(1, this.tick - now) : REPLY_TICK
  }

  advance(now: number): boolean {
    while (this.frames && this.tick <= now) {
      this.frames--
      const left = Math.floor(this.frames * this.stride)
      this.expose(this.ends.length - this.next - left, this.tick)
      this.tick += this.interval
    }
    this.batches = this.batches.filter((batch: Batch) => now - batch.at < this.fadeMs)
    if (!this.batches.length && this.next >= this.ends.length) { this.finish(); return false }
    return true
  }

  // Slice a styled span in visible character coordinates. Fade only newly
  // exposed runs. Older runs remain opaque and keep their existing styles.
  private slices(text: string, offset: number, now: number): Part[] {
    const stop = Math.min(this.shown, offset + text.length)
    if (offset >= stop) return []
    const result: Part[] = []
    let cursor = offset
    for (const batch of this.batches) {
      if (batch.end <= cursor) continue
      if (batch.start > cursor) {
        result.push({text: text.slice(cursor - offset, Math.min(stop, batch.start) - offset)})
        cursor = batch.start
      }
      if (cursor >= stop) break
      const part = text.slice(cursor - offset, Math.min(stop, batch.end) - offset)
      const fade = Math.max(0, Math.min(1, (now - batch.at + REPLY_TICK) / this.fadeMs))
      result.push({text: part, alpha: Math.round(255 * (1 - Math.pow(1 - fade, 1.5)))})
      cursor = batch.end
    }
    if (cursor < stop) result.push({text: text.slice(cursor - offset, stop - offset)})
    return result
  }

  frame(now: number): Block[] {
    if (this.tick < 0) return this.blocks
    const result: Block[] = []
    const solid = this.batches[0]?.start ?? this.shown
    let offset = 0
    for (const block of this.blocks) {
      // Code, tables and dividers appear intact as soon as their preceding
      // prose is visible. Existing paragraphs keep their original styles.
      if (!block.parts.length) { result.push(block); continue }
      if (offset >= this.shown) break
      const end = block.parts.reduce((n: number, part: Part) => n + part.text.length, offset)
      if (end <= solid) { result.push(block); offset = end; continue }
      const parts: Part[] = []
      for (const part of block.parts) {
        if (offset >= this.shown) break
        for (const piece of this.slices(part.text, offset, now)) {
          parts.push({text: piece.text, style: part.style, href: part.href, alpha: piece.alpha})
        }
        offset += part.text.length
      }
      result.push({kind: block.kind, parts: parts})
      if (end > this.shown) break
    }
    return result
  }
}
