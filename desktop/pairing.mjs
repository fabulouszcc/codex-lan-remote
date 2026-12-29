import { isIP } from 'node:net';
import { ipv4, validateEasyTier, dpapi, addresses } from './config.mjs';

// Exercise the real encoder before committing a profile or changing a running
// connection. The placeholder fields have the same byte lengths as the live QR.
export async function preflightPairing(config, input, previous, localNetwork, decrypt) {
  const base = { address: `https://${config.host}:${config.port}`, fingerprint:'0'.repeat(64),
    code:'0'.repeat(32), expiresAt:new Date().toISOString() };
  const draft = input.config;
  if (config.mode === 'bundled' && draft?.networkSecret !== undefined &&
      (typeof draft.networkSecret !== 'string' || draft.networkSecret.length > 512)) throw Error('组网密钥最多 512 字符');
  const supplied = config.mode === 'bundled' && !draft?.clearSecret && draft?.networkSecret;
  const secretCipher = draft?.clearSecret ? undefined : supplied ? true : previous?.secretCipher;
  await pairingInfo(base, { ...config, secretCipher }, input, supplied ? () => supplied : decrypt, undefined, localNetwork);
}

// Explicit pairing export only. Never add these credentials to public status or logs.
export async function pairingInfo(base, config, input, decrypt = value => dpapi(value, true), interfaces = addresses(), localNetwork) {
  if (!config || input.mode !== config.mode) throw Error('连接方式尚未应用，请先保存配置并应用启动');
  if (input.localEasyTier === true) {
    if (config.mode !== 'external' || !localNetwork || input.localAddress !== config.host ||
        localNetwork.networkCidr.split('/')[0] !== config.host) throw Error('请重新读取本机 EasyTier 网络');
    const {name, secret, networkCidr, peers} = localNetwork;
    return checkedSize({ ...base, networkMode:'easytier', easytier:{name, secret, dhcp:true, networkCidr, peers} });
  }
  if (config.mode !== 'bundled') {
    const virtual = interfaces.some(row => row.address === config.host && /easytier|^et_|tun|tap|vpn|wireguard|vmnet/i.test(row.name));
    return { ...base, networkMode: config.mode === 'external' || virtual ? 'existing' : 'lan' };
  }
  validateEasyTier(config);
  const cidr = String(input.phoneCidr || '').trim(), match = /^(\d+\.\d+\.\d+\.\d+)\/(\d+)$/.exec(cidr);
  const [desktopIp, prefix] = config.easytier.cidr.split('/'), mask = (0xffffffff << (32 - Number(prefix))) >>> 0;
  if (cidr) {
    if (!match || isIP(match[1]) !== 4 || Number(match[2]) !== Number(prefix)) throw Error('请填写与电脑同一虚拟子网的手机 IPv4 / 前缀');
    const ip = ipv4(match[1]), network = (ipv4(desktopIp) & mask) >>> 0;
    if (((ip & mask) >>> 0) !== network || ip === network || (ip | mask) >>> 0 === 0xffffffff || match[1] === desktopIp) throw Error('手机虚拟 IP 必须在同一子网，且不能与电脑、网络或广播地址重复');
  }
  const secret = config.secretCipher ? await decrypt(config.secretCipher) : '';
  const result = { ...base, networkMode: 'easytier', easytier: { name: config.easytier.name, secret,
    ...(cidr ? {cidr} : {dhcp:true, networkCidr:config.easytier.cidr}), peers: config.easytier.peers.join('\n') } };
  return checkedSize(result);
}
function checkedSize(result) {
  // Keep enough margin for one offline QR at error correction M (UTF-8 bytes).
  const fits = data => Buffer.byteLength(JSON.stringify(data), 'utf8') <= 1800;
  if (!fits(result)) {
    const peers = result.easytier.peers.split('\n');
    for (let count = peers.length - 1; count > 0; count--) {
      if (fits({ ...result, easytier:{ ...result.easytier, peers:peers.slice(0, count).join('\n') } })) {
        throw Error('组网参数过长，无法放入一个二维码。请保留前 ' + count + ' 个节点或手动配置');
      }
    }
    throw Error('组网参数过长，无法放入一个二维码。请缩短组网参数或手动配置');
  }
  return result;
}
