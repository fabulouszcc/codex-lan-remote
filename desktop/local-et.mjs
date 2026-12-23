import { isIP } from 'node:net';
import { access, constants, stat } from 'node:fs/promises';
import { isAbsolute, join } from 'node:path';
import { createHmac, randomBytes } from 'node:crypto';
import { addresses, run, validateEasyTier } from './config.mjs';

// Only the native CLI can read its management protocol. Never pass a client
// supplied command, file, RPC endpoint or network configuration to it.
const selectionKey = randomBytes(32);
const privateNotice = '此网络不能直接导入。请先让手机加入相同网络，再生成普通配对码。';
async function findCli(platform, binDir) {
  const override = process.env.CODEX_LAN_ET_CLI;
  const files = platform === 'win32'
    ? [binDir && join(binDir,'easytier-cli.exe'),
       join(process.env.ProgramFiles || 'C:/Program Files', 'EasyTier', 'easytier-cli.exe')]
    : ['/usr/local/libexec/easytier/easytier-cli', '/opt/homebrew/bin/easytier-cli',
       '/usr/local/bin/easytier-cli', '/Applications/EasyTier.app/Contents/MacOS/easytier-cli'];
  for (const file of [override, ...files]) {
    if (!file || !isAbsolute(file)) continue;
    try {
      await access(file, constants.X_OK);
      if ((await stat(file)).isFile()) return file;
    } catch { /* An existing VPN without a CLI can still use address-only pairing. */ }
  }
}

// Decode only the single-line values produced by EasyTier's TOML serializer.
// Never treat arbitrary TOML, a masked secret or an unsupported identity as a
// portable password-based network.
function stringValue(value) {
  if (/^'[^'\r\n]*'$/.test(value)) return value.slice(1, -1);
  if (/^"(?:[^"\\]|\\.)*"$/.test(value)) return JSON.parse(value);
  throw Error('unsupported string');
}
function importProfile(text, address, prefix) {
  if (!text || typeof text !== 'string' || /"""|'''/.test(text)) return null;
  const fields = new Map(), peers = [];
  let section = '';
  for (let line of text.split(/\r?\n/)) {
    line = line.trim();
    if (!line || line.startsWith('#')) continue;
    if (line.startsWith('[')) {
      section = line;
      if (section === '[[peer]]') peers.push(null);
      if (section.startsWith('[peer.') || section.startsWith('[[peer.') || section.startsWith('[network_identity.')) return null;
      continue;
    }
    const entry = /^(\w+)\s*=\s*(.+)$/.exec(line);
    if (!entry) {
      if (['[network_identity]','[[peer]]','[secure_mode]'].includes(section)) return null;
      continue;
    }
    const [, key, raw] = entry;
    if (key === 'peer_public_key' || key === 'network_credential' || key === 'credential' ||
        (key === 'secure_mode' && raw !== 'false') ||
        (section === '[secure_mode]' && key === 'enabled' && raw !== 'false')) return null;
    if (section === '[network_identity]' && (key === 'network_name' || key === 'network_secret')) {
      if (fields.has(key)) return null;
      fields.set(key, stringValue(raw));
    } else if (section === '[[peer]]' && key === 'uri') {
      if (peers.at(-1) !== null) return null;
      peers[peers.length - 1] = stringValue(raw);
    }
  }
  const name=fields.get('network_name'), secret=fields.get('network_secret');
  if (!name || name !== name.trim() || secret === undefined || secret.length > 512 ||
      /^(?:\*+|<redacted>|\[redacted\]|redacted|<hidden>)$/i.test(secret) ||
      peers.some(peer => !peer || /\s/.test(peer))) return null;
  const cidr = address + '/' + prefix;
  validateEasyTier({host:address, port:9443, easytier:{name,cidr,peers,listenPort:11011,rpcPort:15899}});
  return {name,secret,dhcp:true,networkCidr:cidr,peers:peers.join('\n')};
}

export class LocalEasyTier {
  constructor({ platform=process.platform, binDir, interfaces=addresses, cli=findCli, execute=run }={}) {
    Object.assign(this,{ platform, binDir, interfaces, cli, execute });
  }
  async #read() {
    const binary = await this.cli(this.platform, this.binDir);
    if (!binary) return [];
    const local = this.interfaces();
    const configured = Number(process.env.CODEX_LAN_ET_RPC_PORT);
    const ports = Number.isInteger(configured) && configured > 0 && configured <= 65535 ? [configured] : [15888,15999];
    const batches = await Promise.all(ports.map(async port => {
      const rows = [];
      try {
        const {stdout} = await this.execute(binary,['-p','127.0.0.1:'+port,'--output','json','node'],
          {windowsHide:true,timeout:3500,maxBuffer:2*1024*1024});
        const result = JSON.parse(stdout);
        for (const entry of Array.isArray(result) ? result : [result]) {
          const node = entry?.result ?? entry;
          const raw = node?.ipv4_addr ?? node?.virtual_ipv4;
          if (typeof raw !== 'string') continue;
          const [address,length] = raw.split('/');
          if (isIP(address)!==4) continue;
          const adapter = local.find(row => row.address === address);
          if (!adapter) continue;
          const prefix = Number(length || adapter.cidr?.split('/')[1]);
          if (!Number.isInteger(prefix) || prefix<1 || prefix>32) continue;
          let profile;
          try { profile = importProfile(node.config,address,prefix); } catch { /* fall back to address pairing */ }
          // An opaque short-lived selection prevents another settings window
          // or a restarted instance with the same IP from changing the export.
          const id=createHmac('sha256',selectionKey).update(JSON.stringify([node.inst_id || entry.instance_id || port,address,prefix,profile])).digest('hex');
          rows.push({id,address,prefix,profile});
        }
      } catch { /* Even native error strings can contain the complete configuration. */ }
      return rows;
    }));
    return [...new Map(batches.flat().map(row => [row.id,row])).values()];
  }
  async list() {
    const rows = await this.#read();
    const networks = rows.map(({id,address,prefix,profile}) => {
      const canImport=!!profile && rows.filter(row=>row.address===address).length===1;
      return {id,address,prefix,name:profile?.name || 'EasyTier',canImport,note:canImport?'':privateNotice};
    });
    return {networks, note: networks.length?'':'未发现可读取的本机 ET 服务。已入网时可以手动选择虚拟网卡配对。'};
  }
  async forPairing(host, input) {
    if (input.mode !== 'external' || input.localAddress !== host || !input.localNetworkId)
      throw Error('请先选择要导入的本机 EasyTier 网络');
    const matches=(await this.#read()).filter(row => row.address===host);
    const selected=matches[0];
    if (matches.length!==1 || !selected.profile || selected.id!==input.localNetworkId)
      throw Error('本机 EasyTier 配置已变化或无法导入，请重新读取后选择网络');
    return selected.profile;
  }
}
