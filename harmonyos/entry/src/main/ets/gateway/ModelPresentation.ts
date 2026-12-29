export function modelLabel(value: string): string {
  const name = value.toLowerCase().startsWith('gpt-') ? 'GPT-' + value.slice(4) : value
  if (!name) return '跟随桌面'
  if (name === 'auto') return '自动'
  const last = name.lastIndexOf('-')
  const suffix = name.slice(last + 1).toLowerCase()
  if (last < 0 || !['sol', 'astra', 'luna', 'terra'].includes(suffix)) return name
  return name.slice(0, last) + ' ' + suffix.charAt(0).toUpperCase() + suffix.slice(1)
}

export function effortLabel(value: string): string {
  switch (value) {
    case 'none': return '无'
    case 'minimal': return '极低'
    case 'low': return '轻度'
    case 'medium': return '中'
    case 'high': return '高'
    case 'xhigh': return '极高'
    case 'max': return 'Max'
    case 'ultra': return 'Ultra'
    case 'persistent': return 'Persistent'
    default: return value
  }
}

// Match the Android model picker. The native API reserves Persistent for
// deliberate long presses. Legacy desktops expose all levels on one slider.
export function modelName(id: string, displayName?: string): string {
  const label = displayName?.trim()
  return modelLabel(!label || label === 'null' ? id : label)
}

export function steps(efforts: string[], current: string, nextTurn: boolean): string[] {
  const ultra = efforts.includes('ultra')
  return efforts.filter((item: string) => typeof item === 'string' && !!item &&
    (!nextTurn || item !== 'persistent') && (!ultra || item !== 'max' || current === 'max'))
}

export function stepIndex(levels: string[], selected: string): number {
  const position = levels.indexOf(selected)
  if (position >= 0) return position
  return selected === 'persistent' ? Math.max(0, levels.length - 1) : 0
}

export function initialEffort(efforts: string[], preferred: string, fallback: string): string {
  if (preferred && efforts.includes(preferred)) return preferred
  if (fallback && efforts.includes(fallback)) return fallback
  return efforts[0] || ''
}

export function menuWidth(width: number, nextTurn: boolean): number {
  return Math.max(1, Math.min(width - 24, nextTurn ? 256 : 320))
}

export function menuLeft(width: number, right: number, nextTurn: boolean): number {
  const margin = nextTurn ? 9 : 12
  return Math.max(margin, Math.min(width - margin, right) - menuWidth(width, nextTurn))
}
