import { asset } from '@kit.AssetStoreKit'
import { buffer, util } from '@kit.ArkTS'
import { BusinessError } from '@kit.BasicServicesKit'
import { Profile, validProfile } from './Protocol'

const PREFIX = 'codex-lan:'
function encode(text: string): Uint8Array {
  return new util.TextEncoder().encodeInto(text)
}
function decode(bytes: Uint8Array): string {
  return buffer.from(bytes).toString('utf-8')
}

// Alias contains only a public certificate fingerprint. Token, display name,
// gateway address and pending receipt are stored together in one protected record.
export async function loadProfiles(): Promise<Profile[]> {
  const selector: asset.AssetMap = new Map()
  selector.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ATTRIBUTES)
  let records: asset.AssetMap[] = []
  try {
    records = await asset.query(selector)
  } catch (error) {
    if ((error as BusinessError).code === 24000002) return []
    throw Error('请解锁后重试')
  }
  const profiles: Profile[] = []
  for (let i = 0; i < records.length; i++) {
    const key = records[i].get(asset.Tag.ALIAS) as Uint8Array
    const alias = decode(key)
    if (!alias.startsWith(PREFIX)) continue
    const query: asset.AssetMap = new Map()
    query.set(asset.Tag.ALIAS, key)
    query.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ALL)
    const match = await asset.query(query)
    const serialized = decode(match[0].get(asset.Tag.SECRET) as Uint8Array)
    const p: Profile = JSON.parse(serialized) as Profile
    if (!validProfile(p) || alias !== PREFIX + p.fingerprint) throw Error('请核对电脑凭据')
    if (p.networkKey) {
      const count = p.networkChunks || 0
      if (!Number.isInteger(count) || count < 1 || count > 16) throw Error('组网数据不完整')
      const bytes: Uint8Array[] = []
      for (let index = 0; index < count; index++) {
        const keyQuery: asset.AssetMap = new Map()
        keyQuery.set(asset.Tag.ALIAS, encode(networkAlias(p, index)))
        keyQuery.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ALL)
        const result = await asset.query(keyQuery)
        bytes.push(result[0].get(asset.Tag.SECRET) as Uint8Array)
      }
      p.network = buffer.concat(bytes).toString('utf-8')
    }
    profiles.push(p)
  }
  return profiles
}

export async function saveProfile(p: Profile): Promise<void> {
  const profile = JSON.parse(JSON.stringify(p)) as Profile
  profile.network = undefined
  if (p.viaET && (!p.network || !p.networkKey)) throw Error('缺少组网配置')
  const data = encode(JSON.stringify(profile))
  if (!validProfile(p) || data.length > 1024) throw Error('电脑凭据格式错误')
  await store(PREFIX + p.fingerprint, data)
}

async function store(key: string, data: Uint8Array): Promise<void> {
  const attributes: asset.AssetMap = new Map()
  attributes.set(asset.Tag.ALIAS, encode(key))
  attributes.set(asset.Tag.SECRET, data)
  attributes.set(asset.Tag.CONFLICT_RESOLUTION, asset.ConflictResolution.OVERWRITE)
  attributes.set(asset.Tag.SYNC_TYPE, asset.SyncType.THIS_DEVICE)
  attributes.set(asset.Tag.ACCESSIBILITY, asset.Accessibility.DEVICE_UNLOCKED)
  await asset.add(attributes)
}

function networkAlias(p: Profile, index: number): string {
  return 'codex-et:' + p.fingerprint + ':' + p.networkKey + ':' + index.toString()
}

async function dropNetwork(p: Profile): Promise<void> {
  if (!p.networkKey) return
  for (let i = 0; i < (p.networkChunks || 0); i++) {
    const selector: asset.AssetMap = new Map()
    selector.set(asset.Tag.ALIAS, encode(networkAlias(p, i)))
    try { await asset.remove(selector) } catch { /* Unreferenced after commit. */ }
  }
}

// Keep the profile small enough for a pending command even with long peer
// lists. Write fresh encrypted chunks first, then switch the profile pointer.
export async function saveConnection(p: Profile, previous?: Profile): Promise<void> {
  if (!p.network || p.network === previous?.network) {
    p.networkKey = previous?.networkKey
    p.networkChunks = previous?.networkChunks
    await saveProfile(p)
    return
  }
  const bytes = encode(p.network)
  if (bytes.length > 16384) throw Error('组网配置过长')
  p.networkKey = util.generateRandomUUID()
  p.networkChunks = Math.ceil(bytes.length / 1024)
  try {
    for (let i = 0; i < p.networkChunks; i++) {
      await store(networkAlias(p, i), bytes.slice(i * 1024, (i + 1) * 1024))
    }
    await saveProfile(p)
  } catch {
    await dropNetwork(p)
    throw Error('无法保存组网信息')
  }
  if (previous) await dropNetwork(previous)
}
