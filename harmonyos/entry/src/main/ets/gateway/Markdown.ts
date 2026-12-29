// Parse a small display-only subset. Never render HTML or fetch Markdown
// resources. Image bytes must be supplied by a matching gateway FileRef.
export interface Part { text: string; style?: string; href?: string }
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
