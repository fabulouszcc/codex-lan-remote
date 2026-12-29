// Only validated primitive fields enter the generated TOML. The invitation
// parser stays independent so an existing network never imports a secret.
export interface ETNetwork {
  name: string
  secret: string
  peers: string
  cidr?: string
  dhcp?: boolean
  networkCidr?: string
}
interface RawQR {
  address: string
  networkMode?: string
  easytier?: ETNetwork
}

function ip(text: string): number {
  const parts = text.split('.')
  if (parts.length !== 4) return -1
  let result = 0
  for (let i = 0; i < 4; i++) {
    const n = Number(parts[i])
    if (!Number.isInteger(n) || n < 0 || n > 255 || n.toString() !== parts[i]) return -1
    result = result * 256 + n
  }
  return result
}

export function normalizeAddress(input: string): string {
  const text = input.trim()
  const pieces = (text.startsWith('https://') ? text.slice(8) : text).split(':')
  const port = pieces.length === 1 ? 9443 : Number(pieces[1])
  if (pieces.length > 2 || ip(pieces[0]) < 0 || !Number.isInteger(port) || port < 1 || port > 65535 ||
    (pieces.length === 2 && port.toString() !== pieces[1])) throw Error('电脑地址无效')
  return 'https://' + pieces[0] + ':' + port
}

export function checkedNetwork(net: ETNetwork, address: string): ETNetwork {
  if (normalizeAddress(address) !== address || typeof net.name !== 'string' || typeof net.secret !== 'string' ||
    typeof net.peers !== 'string' || !net.name.trim() || net.name.length > 128 || net.secret.length > 512 ||
    net.peers.length > 4096 || (net.dhcp !== undefined && typeof net.dhcp !== 'boolean')) throw Error('入网信息不完整')
  const host = address.slice(8).split(':')[0]
  const target = ip(host)
  const auto = net.dhcp === true
  const cidr = auto ? net.networkCidr || host + '/24' : net.cidr
  if (!cidr || typeof cidr !== 'string' || (auto && net.cidr !== undefined)) throw Error('网段无效')
  const fields = cidr.split('/')
  const bits = Number(fields[1])
  const local = ip(fields[0])
  if (fields.length !== 2 || !Number.isInteger(bits) || bits.toString() !== fields[1] || bits < 8 || bits > 30 ||
    local < 0 || target < 16777216 || (target >>> 24) === 127 || (target >>> 24) >= 224) throw Error('虚拟地址无效')
  const size = Math.pow(2, 32 - bits)
  const base = target - target % size
  if (target === base || target === base + size - 1 || local < base || local >= base + size ||
    (!auto && (local === base || local === target || local === base + size - 1))) throw Error('虚拟地址或网段不匹配')
  const peers = net.peers.split('\n').map((s: string) => s.trim()).filter((s: string) => !!s)
  if (!peers.length || peers.length > 16) throw Error('组网节点数量无效')
  for (let i = 0; i < peers.length; i++) {
    const uri = new RegExp('^(tcp|udp|wg|quic|wss?)://([a-zA-Z0-9.-]+|\\[[0-9a-fA-F:]+\\])(?::([0-9]{1,5}))?(?:/[^\\s]*)?$').exec(peers[i])
    if (!uri || (!uri[3] && !uri[1].startsWith('ws')) || Number(uri[3]) > 65535 || Number(uri[3]) === 0) {
      throw Error('组网节点地址无效')
    }
    const node = ip(uri[2])
    if (node >= base && node < base + size) throw Error('请填写实际节点地址')
  }
  return {name:net.name.trim(),secret:net.secret,peers:peers.join('\n'),dhcp:auto,
    cidr:auto ? undefined : cidr, networkCidr:auto ? cidr : undefined}
}

export function networkFromQR(raw: string): ETNetwork | undefined {
  if (raw.length > 8192) return undefined
  try {
    const data = JSON.parse(raw) as RawQR
    const net = data.easytier
    if (data.networkMode === 'easytier' && net) {
      if (net.dhcp === true && !net.networkCidr) return undefined
      if (net.dhcp !== true && net.networkCidr !== undefined) return undefined
      return checkedNetwork(net, data.address)
    }
  } catch { return undefined }
  return undefined
}

// Mandatory validation is separate from the optional choice to import a
// valid QR. A malformed ET QR must not silently select direct networking.
export function checkInvitationNetwork(raw: string): void {
  const data = JSON.parse(raw) as RawQR
  const mode = data.networkMode === undefined ? 'existing' : data.networkMode
  if (!['lan', 'existing', 'easytier'].includes(mode) ||
    (mode === 'easytier' ? !networkFromQR(raw) : data.easytier !== undefined)) throw Error('二维码中的组网配置无效')
}

function quote(text: string): string {
  return JSON.stringify(text).split('\u007f').join('\\u007f')
}

export function configFor(network: ETNetwork, address: string, instance: string, port: number): string {
  const net = checkedNetwork(network, address)
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw Error('本地端口不可用')
  return 'instance_name = ' + quote(instance) + '\nhostname = "codex-lan-harmony"\ndhcp = ' +
    (net.dhcp ? 'true' : 'false\nipv4 = ' + quote(net.cidr || '')) + '\nlisteners = []\n' +
    '[[port_forward]]\nbind_addr = "127.0.0.1:' + port + '"\ndst_addr = ' + quote(address.slice(8)) + '\nproto = "tcp"\n' +
    '[network_identity]\nnetwork_name = ' + quote(net.name) + '\nnetwork_secret = ' + quote(net.secret) +
    net.peers.split('\n').map((s: string) => '\n[[peer]]\nuri = ' + quote(s)).join('') +
    '\n[flags]\nno_tun = true\nuse_smoltcp = true\nenable_encryption = true\nenable_ipv6 = false\n'
}
