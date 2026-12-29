const $ = id => document.getElementById(id);
const token = location.hash.slice(1) || sessionStorage.getItem('codex-lan-admin');
if (token) sessionStorage.setItem('codex-lan-admin', token);
history.replaceState(null, '', location.pathname);
const names = { existing: '局域网', external: '已有 EasyTier', bundled: '内置 EasyTier' };
const profiles = {};
const localNetworks = new Map();
const localHelp = '检测运行中的 EasyTier，或手选虚拟网卡仅配对。';
let latest, editing, busy = false, dirty = false, unapplied = false, expiryTimer, feedbackTimer;
let deviceStamp, refreshId = 0, pairingRevision = 0, pendingPairing, adminSuggested = false;
let baseRevision, baseline, conflict = false, retryAt, retryMessage;

async function call(path, body) {
  const response = await fetch('/api/' + path, {
    method: body === undefined ? 'GET' : 'POST', redirect: 'error',
    headers: { authorization: 'Bearer ' + token, ...(body === undefined ? {} : { 'content-type': 'application/json' }) },
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  const result = await response.json();
  if (!response.ok) throw Object.assign(Error(result.error || '操作未完成'), {status:response.status});
  return result;
}
function feedback(text, error = false) {
  clearTimeout(feedbackTimer);
  $('feedback').textContent = text;
  $('feedback').className = error ? 'error' : '';
  if (!error) feedbackTimer = setTimeout(() => { $('feedback').textContent = ''; }, 5000);
}
function mode() { return $('settings').elements.network.value; }
function clearPairing() {
  pairingRevision++;
  clearTimeout(expiryTimer);
  pendingPairing = null;
  $('pairing').hidden = true;
  $('qrTitle').textContent = '';
  $('qrInstructions').textContent = '';
  $('expires').textContent = '';
  $('pairingJson').hidden = true;
  $('pairingJson').value = '';
  $('qr').replaceChildren();
  $('paired').hidden = true;
  $('paired').textContent = '';
}
function isVirtual(row) { return /easytier|^et_|tun|tap|vpn|wireguard|vmnet|tailscale|zerotier|^vEthernet|virtualbox|^bridge|docker/i.test(row.name); }
function privateIP(row) { return /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(row.address); }
function localImportRequest() {
  const address = $('lanAdapter').value;
  const network = localNetworks.get(address);
  if (mode() !== 'external' || !network?.canImport ||
      !latest.addresses.some(row => row.address === address)) return null;
  // Pin the user's choice even if another settings window switches the gateway.
  return {localEasyTier:true, localAddress:address, localNetworkId:network.id};
}
async function readLocalEt() {
  localNetworks.clear();
  $('localEtNote').textContent = '正在读取本机 EasyTier…';
  let result;
  try { result = await call('local-et'); }
  catch { result = { networks:[], note:'无法读取本机 ET 配置，仍可手动选择虚拟网卡。' }; }
  for (const {id, address, name, prefix, canImport, note} of result.networks) {
    // Import is unambiguous only if one local network owns this address.
    if (localNetworks.has(address)) {
      localNetworks.set(address, {canImport:false, note:'多个网络共用此地址，仅支持普通配对。'});
    } else localNetworks.set(address, {id, name, prefix, canImport:canImport === true && !!id, note});
  }
  const count = localNetworks.size, previous = $('lanAdapter').value;
  $('localEtNote').textContent = count === 1 ? '检测到 1 个本机 EasyTier 网络。'
    : count > 1 ? '找到 ' + count + ' 个网络，请选择要使用的地址。'
    : result.note || '未检测到本机 ET 配置，仍可手动选择虚拟网卡。';
  const host = count === 1 ? localNetworks.keys().next().value
    : count && !localNetworks.has(previous) ? '' : previous;
  if (host !== previous) dirty = true;
  populateAdapters(host);
}
function populateAdapters(savedHost) {
  const rows = latest.addresses.slice();
  const external = mode() === 'external';
  const priority = row => (isVirtual(row) === external ? 2 : 0) + (privateIP(row) ? 1 : 0) +
    (external && /easytier|^et_/i.test(row.name) ? 4 : 0) + (external && localNetworks.has(row.address) ? 8 : 0);
  rows.sort((a, b) => priority(b) - priority(a));
  const options = [new Option(rows.length ? '选择网络地址' : '未找到网络接口', '')];
  for (const row of rows) {
    const local = external && localNetworks.get(row.address);
    const label = local ? (local.name || 'EasyTier') + ' · ' + row.address + (local.prefix ? '/' + local.prefix : '')
      : row.address + '  (' + row.name + ')';
    options.push(new Option(label, row.address));
  }
  const missing = !!savedHost && !rows.some(row => row.address === savedHost);
  if (missing) options.push(new Option(savedHost + '  (当前不可用)', savedHost));
  const signature = JSON.stringify(options.map(option => [option.text, option.value]));
  if ($('lanAdapter').dataset.signature !== signature) {
    $('lanAdapter').replaceChildren(...options);
    $('lanAdapter').dataset.signature = signature;
  }
  const host = savedHost || (external && localNetworks.size > 1 ? '' :
    rows.find(row => privateIP(row) && isVirtual(row) === external)?.address || '');
  $('lanAdapter').value = host;
  $('lanAdapter').setCustomValidity(missing ? '此地址当前不可用，请刷新或重新选择。' : '');
  const selected = rows.find(row => row.address === host);
  const local = selected && external && localNetworks.get(host);
  if (pendingPairing && !selected) clearPairing();
  $('modeHint').className = selected ? '' : 'error';
  const hint = $('modeHint');
  if (missing) hint.textContent = '所选地址不可用。请恢复网络，或选择其他网卡。';
  else if (!selected && external && localNetworks.size > 1) hint.textContent = '请选择一个网络地址。';
  else if (!selected) hint.textContent = external ? '请先连接已有组网，再选择电脑虚拟网卡。' : '请连接局域网，或从列表中选择电脑地址。';
  else if (local?.canImport) hint.textContent = '可导入这台电脑的组网配置。手机地址将由 DHCP 自动分配。';
  else if (local) hint.textContent = local.note || '仅提供普通配对码，请先让手机加入同一网络。';
  else if (external) hint.textContent = '请核对电脑虚拟网卡。手机需要组网配置时，点「使用本机 ET 配置」。';
  else hint.textContent = isVirtual(selected) ? '已选虚拟网卡，请确认手机能从同一组网访问。' : '让手机和电脑连接同一路由器，再用手机扫码。';
}
function populateSecondary(savedHost) {
  const enabled = mode() !== 'existing';
  $('secondaryRow').hidden = $('lanHost').disabled = !enabled;
  const primary = mode() === 'bundled' ? $('cidr').value.split('/')[0] : $('lanAdapter').value;
  const options = [new Option('关闭局域网直连', '')];
  const available = latest.addresses.filter(row => privateIP(row) && row.address !== primary);
  for (const row of available) options.push(new Option(row.address + '  (' + row.name + ')', row.address));
  const missing = !!savedHost && !available.some(row => row.address === savedHost);
  if (missing) options.push(new Option(savedHost + (savedHost === primary ? '  (与主地址相同)' : '  (当前不可用)'),savedHost));
  const signature = JSON.stringify(options.map(option => [option.text,option.value]));
  if ($('lanHost').dataset.signature !== signature) {
    $('lanHost').replaceChildren(...options);
    $('lanHost').dataset.signature = signature;
  }
  $('lanHost').value = savedHost || '';
  $('secondaryHint').textContent = missing && savedHost !== primary
    ? '保留此地址，网卡恢复后将自动重试。也可更换或关闭直连。'
    : '两个入口共用远控端口。只在信任的局域网上开启直连。';
}
function updateScope() {
  const all = $('allowSelectedChats').checked;
  const count = $('threadIds').value.trim().split(/\r?\n/).filter(line => line.trim()).length;
  $('threadRow').hidden = all;
  $('accessHint').textContent = all ? '全部聊天' : count ? '仅限 ' + count + ' 个会话' : '尚未指定聊天';
  $('scopeHint').textContent = all ? '已配对手机可查看、选择和新建本机聊天。'
    : '已配对手机只能访问列出的聊天，无法新建会话。';
}
function needsApply() {
  if (dirty || !latest?.gateway.running || mode() !== latest.gateway.mode || mode() !== latest.config?.mode) return true;
  if (typeof latest.pendingApply === 'boolean') return latest.pendingApply;
  if (unapplied) return true;
  return latest.gateway.address !== 'https://' + latest.config.host + ':' + latest.config.port;
}
function needsRetry() {
  return !!latest && !latest.paused && (['waiting','starting'].includes(latest.recovery?.state) ||
    Object.keys(latest.gateway.listenerErrors || {}).length > 0);
}
function updateActions() {
  const ready = !!latest && !busy;
  const bundled = mode() === 'bundled';
  const apply = needsApply();
  for (const id of ['refreshAdapters','readLocalEt','stop','stopEt','permissions','restartAdmin','diagnose','checkAgain','mergeConfig','reloadConfig']) $(id).disabled = !ready;
  for (const id of ['pair','saveOnly','saveStart','resume']) $(id).disabled = !ready || conflict;
  $('configConflict').hidden = !conflict;
  $('autoStart').disabled = !ready || $('autoStartRow').hidden;
  $('followCodex').disabled = !ready || $('followCodexRow').hidden;
  if (!busy) $('followCodex').checked = latest?.followCodex === true;
  $('resume').hidden = conflict || !latest?.config?.host || !(apply || needsRetry());
  $('resume').textContent = latest?.config?.mode !== mode() ? '切换到' + names[mode()] :
    dirty ? '保存并启用' : latest?.pendingApply ? '立即应用' : needsRetry() ? '立即重试' : '启动已有连接';
  $('adminRow').hidden = !latest?.capabilities?.elevate || !(bundled || adminSuggested);
  $('adminHint').textContent = bundled ? '首次创建虚拟网卡可能需要管理员权限。可在填写组网信息前申请。'
    : '如 Windows 要求管理员权限，请在这里申请后重试。';
  const external = mode() === 'external';
  $('pairWithEt').hidden = !external;
  $('pairWithEt').disabled = !ready || !external || conflict;
  $('pair').textContent = external ? '仅配对' : apply ? '启用并生成二维码' : pendingPairing ? '重新生成二维码' : '生成配对二维码';
  $('pairHint').textContent = external
    ? (apply ? '生成二维码时会启用所选地址。' : '') + '手机已入网选「仅配对」。需要导入配置选「入网并配对」，二维码和复制内容含组网密钥，请勿分享。'
    : bundled ? '二维码含组网密钥，请勿分享。手机将自动获取虚拟地址。'
    : latest?.config?.host && latest.config.mode !== mode() ? '切换后，请在手机上为这台电脑选择相同的网络和地址。'
    : apply ? '自动保存并启用所选网络。已经配对的手机无需重新扫码。'
      : '仅限自己的手机扫码。生成新码后旧码失效，已配对设备不受影响。';
}
function showMode(preservePairing = false) {
  if (editing && editing !== 'bundled') profiles[editing] = {host:$('lanAdapter').value, port:$('lanPort').value};
  editing = mode();
  const bundled = editing === 'bundled';
  $('localEtRow').hidden = editing !== 'external';
  if (!preservePairing) {
    localNetworks.clear();
    $('localEtNote').textContent = localHelp;
  }
  $('lanSettings').hidden = $('lanSettings').disabled = bundled;
  $('portRow').hidden = $('lanPort').disabled = bundled;
  $('etPortRow').hidden = $('etPort').disabled = !bundled;
  $('bundled').hidden = $('bundled').disabled = !bundled;
  $('etAdvanced').hidden = $('etAdvanced').disabled = !bundled;
  if (!bundled) {
    populateAdapters(profiles[editing]?.host);
    $('lanPort').value = profiles[editing]?.port ?? 9443;
  }
  populateSecondary($('lanHost').value);
  if (!preservePairing) clearPairing();
  updateActions();
}
function populate(state, preservePairing = false) {
  const config = state.config || {};
  const caps = state.capabilities || {};
  editing = undefined;
  for (const key of Object.keys(profiles)) delete profiles[key];
  $('modes').disabled = false;
  $('bundledChoice').hidden = !caps.bundledEasyTier;
  $('bundledChoice').querySelector('input').disabled = !caps.bundledEasyTier;
  $('permissionRow').hidden = !['win32','darwin'].includes(state.platform);
  $('permissions').textContent = state.platform === 'darwin' ? '打开系统设置' : '打开防火墙';
  $('permissionHint').textContent = state.platform === 'darwin'
    ? '出现系统提示时允许本地网络和传入连接。可在「隐私与安全性 → 本地网络」中检查。'
    : '出现防火墙提示时，允许此插件在专用网络中通信。';
  $('autoStartRow').hidden = !caps.autoStart;
  $('autoStart').checked = !!caps.autoStart && !!config.autoStart;
  $('name').value = config.name || (state.platform === 'darwin' ? '我的 Mac' : '我的 Windows 电脑');
  $('codexBinary').value = config.codexBinary || state.detectedCodexBinary || '';
  $('threadIds').value = (config.threads || []).map(t => t.id).join('\n');
  const unconfigured = !config.host && !config.threads?.length;
  $('allowSelectedChats').checked = unconfigured || config.allowSelectedChats === true ||
    (config.allowSelectedChats === undefined && !config.threads?.length);
  updateScope();
  Object.assign(profiles, config.profiles || {});
  let selected = config.mode || 'existing';
  if (selected === 'bundled' && !caps.bundledEasyTier) selected = 'external';
  if (config.host && config.mode === selected) profiles[selected] = {host:config.host,port:config.port};
  $('settings').elements.network.value = selected;
  const et = config.easytier || {};
  $('etName').value = et.name || '';
  $('cidr').value = et.cidr || '';
  $('peers').value = (et.peers || []).join('\n');
  $('listenPort').value = et.listenPort || 11011;
  $('rpcPort').value = et.rpcPort || 15899;
  $('etPort').value = profiles.bundled?.port || 9443;
  saved();
  conflict = unapplied = false;
  showMode(preservePairing);
  populateSecondary(config.lanHost);
  baseRevision = state.configRevision;
  baseline = fields();
}
// Rebase only fields actually changed in this window. Switching the network
// also selects its adapter and port, while changing the name must not restore
// a previous adapter, access policy or credential.
const formFields = ['name','codexBinary','allowSelectedChats','threadIds','autoStart','lanAdapter','lanHost','lanPort',
  'etName','cidr','peers','listenPort','rpcPort','etPort','clearSecret','networkSecret'];
const checkFields = new Set(['allowSelectedChats','autoStart','clearSecret']);
function fields() {
  const values = {mode:mode()};
  for (const id of formFields) values[id] = checkFields.has(id) ? !!$(id).checked : $(id).value;
  return values;
}
function resolveConflict(keepEdits) {
  const edits = fields(), original = baseline;
  const changed = new Set(formFields.filter(id => edits[id] !== original[id]));
  const modeChanged = edits.mode !== original.mode;
  populate(latest);
  if (keepEdits && (modeChanged || changed.size)) {
    const networkChange = modeChanged || [...changed].some(id => !['name','codexBinary','allowSelectedChats','threadIds','autoStart'].includes(id));
    if (networkChange && mode() !== edits.mode) {
      $('settings').elements.network.value = edits.mode;
      showMode();
    }
    if (modeChanged && edits.mode !== 'bundled') { changed.add('lanAdapter'); changed.add('lanPort'); }
    if (changed.has('threadIds')) changed.add('allowSelectedChats');
    if (changed.has('allowSelectedChats') && !edits.allowSelectedChats) changed.add('threadIds');
    for (const id of changed) {
      if (id === 'lanAdapter') populateAdapters(edits[id]);
      else if (id === 'lanHost') populateSecondary(edits[id]);
      else $(id)[checkFields.has(id) ? 'checked' : 'value'] = edits[id];
    }
    dirty = true;
    updateScope();
    feedback('已合并本页修改，请核对后保存。');
  } else feedback('已载入最新设置。');
  renderStatus(latest);
}
function renderDevices(gateway) {
  if (pendingPairing) {
    if (pendingPairing.address !== gateway.address) clearPairing();
    else {
      // A newly started gateway also lists previously paired, offline phones.
      // A verified re-pair keeps its identity and changes only pairedAt.
      const found = gateway.devices.find(device =>
        (!pendingPairing.prior.has(device.id) && device.createdAt >= pendingPairing.issuedAt) ||
        (device.pairedAt >= pendingPairing.issuedAt && device.pairedAt > (pendingPairing.prior.get(device.id) || 0)));
      if (found) {
        const renewed = pendingPairing.prior.has(found.id);
        clearPairing();
        $('paired').textContent = renewed ? '重新配对成功 · ' + found.name + ' 已更新连接，保留原设备。'
          : '配对成功 · ' + found.name + ' 已添加这台电脑，可以在手机上选择聊天。';
        $('paired').hidden = false;
      }
    }
  }
  const stamp = JSON.stringify([gateway.running,gateway.devices]);
  if (deviceStamp === stamp) return;
  deviceStamp = stamp;
  $('devices').replaceChildren();
  if (!gateway.devices.length) {
    const note = document.createElement('small');
    note.textContent = gateway.running ? '等待手机扫码。' : '启用连接后可查看和管理设备。';
    $('devices').append(note);
  }
  for (const device of gateway.devices) {
    const row = document.createElement('div'), info = document.createElement('div');
    row.className = 'device';
    info.textContent = device.name;
    const note = document.createElement('small');
    note.textContent = device.recentlyOnline ? '最近 45 秒内有连接' : '已配对';
    info.append(note);
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = '移除设备';
    button.onclick = () => {
      if (confirm('移除这台设备？设备将立即断开，再次连接需要重新配对。')) {
        clearPairing();
        action(() => call('revoke',{id:device.id}), '已移除设备');
      }
    };
    row.append(info,button);
    $('devices').append(row);
  }
}
async function refresh() {
  const id = ++refreshId;
  const state = await call('status');
  if (id !== refreshId) return;
  renderStatus(state);
}
function scopeText(scope) {
  return scope.allowSelectedChats === true || (scope.allowSelectedChats === undefined && !scope.threads?.length)
    ? '全部聊天' : '仅限 ' + (scope.threads?.length || 0) + ' 个会话';
}
function scopeList(label, scope) {
  if (!scope || scope.allowSelectedChats || !scope.threads?.length) return '';
  return label + '\n' + scope.threads.map(row => [row.name,row.id].filter(Boolean).join(' · ')).join('\n');
}
function health(id, text, tone = '') {
  $(id).textContent = text;
  $(id).className = tone;
}
function countdown() {
  const seconds = Math.ceil((retryAt - Date.now()) / 1000);
  const time = retryAt ? (seconds > 0 ? seconds + ' 秒后重试' : '正在复查') : '';
  $('retryNotice').textContent = [retryMessage, time].filter(Boolean).join(' · ');
  $('retryNotice').hidden = !$('retryNotice').textContent;
}
function overview(state, chats, ready, paused, missingBinary) {
  const {config, gateway:g, recovery} = state;
  const errors = g.listenerErrors || {};
  const routeMode = g.mode || config?.mode;
  const routes = [];
  function route(key, label, bound, host) {
    if (!bound && !host && !errors[key]) return;
    const endpoint = bound ? bound.replace('https://','') : '';
    const adapter = endpoint?.split(':')[0] || host;
    const present = adapter && state.addresses.some(row => row.address === adapter);
    routes.push({label, endpoint, present, text:label + ' · ' + (endpoint || host || '') +
      ' · ' + (errors[key] || (endpoint ? '正在监听' : present ? '网卡可用，未监听' : '未找到网卡'))});
  }
  const current = state.pendingApply ? null : config;
  route('easytier','EasyTier',g.easytierAddress || (routeMode !== 'existing' && g.address),
    routeMode !== 'existing' && current?.host);
  route('lan','局域网',g.lanAddress || (routeMode === 'existing' && g.address),
    routeMode === 'existing' ? current?.host : current?.lanHost);
  const listeners = routes.filter(row => row.endpoint);
  const online = routes.filter(row => row.present).length;
  const recent = g.devices.filter(device => device.recentlyOnline).length;
  const writable = ready.filter(chat => chat.writable).length;
  const historical = chats.some(chat => chat.historyReady);
  const partial = g.running && !!Object.keys(errors).length;
  const path = listeners.map(row => row.label).join(' + ') || names[routeMode];
  const summary = writable ? writable + ' 个会话可发送' : ready.length ? '会话只读'
    : historical ? '仅可查看历史' : g.desktopConnected ? (chats.length ? '会话未就绪' : '等待选择聊天') : '桌面未连接';
  $('headline').textContent = g.running ? path + ' · ' + summary : paused ? '连接已暂停' :
    needsRetry() ? '正在恢复' + (names[routeMode] || '连接') : config?.host ? '启动已保存的连接' : '选择网络，配对手机';
  health('badge', state.pendingApply ? '待应用' : partial ? '部分可用' : g.running ? '已启用'
    : needsRetry() ? '等待网络' : paused ? '连接已暂停' : '未启用',
    'badge' + (state.pendingApply || partial ? ' caution' : g.running ? ' online' : ''));
  health('adapterState', !routes.length ? '未选择' : online === routes.length ? '可用' : online ? '部分可用' : '未就绪',
    !routes.length ? '' : online === routes.length ? 'ok' : 'caution');
  health('gatewayState', partial ? '部分监听' : g.running ? '已监听' : paused ? '已暂停' : '未监听',
    partial || needsRetry() && !g.running ? 'caution' : g.running ? 'ok' : '');
  health('desktopState', writable ? '可发送' : ready.length ? '只读' : historical ? '历史可读' : g.desktopConnected ? '已连接' : '未连接',
    writable || g.desktopConnected && !chats.length ? 'ok' : g.running ? 'caution' : '');
  health('phoneState', recent ? recent + ' 台活跃' : g.devices.length ? '未活跃' : g.running ? '未配对' : '未知',recent ? 'ok' : '');
  $('service').hidden = !listeners.length;
  $('activeMode').textContent = '监听地址';
  $('address').textContent = listeners.map(row => row.label + '  ' + row.endpoint).join('\n');
  $('stop').hidden = !(g.running || needsRetry());
  $('activeScope').textContent = state.activeScope ? '当前允许 · ' + scopeText(state.activeScope)
    : g.running ? '当前范围请在电脑确认' : '未开放手机访问';
  $('savedScope').hidden = !config?.host || !!state.activeScope && !state.pendingApply;
  $('savedScope').className = state.pendingApply ? 'caution' : '';
  $('savedScope').textContent = config?.host ? '已保存 · ' + scopeText(config) +
    (state.pendingApply ? '，修改尚未生效' : '，启动后生效') : '';
  const scopeDetails = [scopeList('当前生效',state.activeScope),
    !$('savedScope').hidden && scopeList('已保存',config)].filter(Boolean).join('\n\n');
  $('scopeList').textContent = scopeDetails;
  $('scopeDetails').hidden = !scopeDetails;
  const issues = [errors.easytier && 'EasyTier · ' + errors.easytier, errors.lan && '局域网 · ' + errors.lan].filter(Boolean);
  retryMessage = paused ? '' : issues.join('，') || recovery?.lastError || (needsRetry() ? '正在等待网络' : '');
  retryAt = needsRetry() ? Date.parse(recovery?.nextRetryAt || g.nextListenerCheckAt) : null;
  countdown();
  $('diagnosticTitle').textContent = '连接诊断 · ' + new Date().toLocaleTimeString();
  $('routeDetails').textContent = routes.map(row => row.text).join('\n') || '尚未配置网络地址。';
  $('phoneDetails').textContent = g.running ? '已配对 ' + g.devices.length + ' 台，最近 45 秒内有 ' + recent + ' 台联系过网关。'
    : '网关未监听，暂时无法确认手机状态。';
  $('nextStep').textContent = conflict ? '请先合并或载入其他窗口的新设置。'
    : state.pendingApply ? '当前连接仍使用原配置。请核对聊天范围并应用已保存的设置。'
    : paused ? '可直接恢复原连接，无需重新扫码。'
    : !config?.host ? '选择网络并生成配对二维码。'
    : missingBinary ? '请在高级设置中指定桌面程序路径。'
    : needsRetry() ? '检查对应网卡和端口后点击「立即重试」，已配对手机无需重新扫码。'
    : !g.running ? '请先启动已有连接。'
    : !g.desktopConnected && !ready.length ? '请确认 Codex 桌面应用正在运行。'
    : !recent ? '请在手机上检查网络及所选电脑，再打开聊天。'
    : !writable ? '请打开对应桌面会话，确认聊天范围和发送权限。'
    : '桌面会话可以发送消息。';
}
function renderStatus(state) {
  latest = state;
  const { gateway, easytier } = state;
  const revised = !!editing && state.configRevision !== baseRevision;
  if (!editing || revised && !dirty) populate(state, !!pendingPairing?.awaitingRevision);
  else {
    if (revised) conflict = true;
    if (editing !== 'bundled') populateAdapters($('lanAdapter').value);
    populateSecondary($('lanHost').value);
  }
  if (pendingPairing) pendingPairing.awaitingRevision = false;
  $('networkSecret').placeholder = state.config?.hasSecret ? '留空保留已保存的密钥' : '可选';
  $('clearSecretRow').hidden = !state.config?.hasSecret;
  $('computer').textContent = state.config?.name || $('name').value;
  $('version').textContent = 'Codex LAN Remote  ' + (state.version || '');
  const canFollow = state.platform === 'darwin' && state.capabilities?.followCodex === true;
  $('followCodexRow').hidden = !canFollow;
  if (canFollow) {
    $('runMode').textContent = state.pluginOwned ? '插件托管' : state.foreground ? '临时前台运行' : '独立后台运行';
    $('runMode').classList.toggle('online',state.pluginOwned);
    $('followCodexHint').textContent = (state.followCodex
      ? 'Codex 加载插件时自动恢复已保存的连接。'
      : 'Codex 加载插件后需手动启动连接。') +
      (state.foreground && !state.pluginOwned ? '本次请保留启动窗口。' : '');
  } else if (state.platform === 'darwin' && !state.pluginOwned) {
    $('version').textContent += state.foreground ? ' · 前台运行，保留启动窗口' : ' · 独立后台';
  }
  const paused = state.paused ?? (canFollow && state.config?.host && !gateway.running && !needsRetry());
  if (!gateway.running && (pendingPairing || !$('paired').hidden)) clearPairing();
  const chats = gateway.chats || [], ready = chats.filter(t => t.ready && gateway.desktopConnected !== false);
  const native = ready.find(t => t.connectionMode === 'native');
  const missingBinary = !state.detectedCodexBinary && !$('codexBinary').value.trim();
  overview(state,chats,ready,paused,missingBinary);
  $('locateBinary').hidden = !missingBinary;
  $('desktopStatus').textContent = missingBinary ? '未找到桌面程序。请安装或指定桌面内置 Codex 路径。'
    : paused ? '可在下方启动已有连接，已配对的手机无需重新扫码。'
    : !gateway.running ? '请保持 Codex 桌面应用打开，配对后选择聊天。' : !chats.length ? '等待手机选择聊天'
    : !ready.length ? (chats.some(t => t.historyReady) ? '历史可读，等待桌面会话就绪' : '正在连接桌面会话')
    : (native ? '定时刷新' : '实时同步') + ' · ' + ready.length + ' 个会话已就绪，' + ready.filter(t => t.writable).length + ' 个可发送。' + (native?.connectionNotice || '');
  if (state.platform === 'darwin' && gateway.running && !ready.length) {
    if (gateway.desktopConnected === false) {
      $('desktopStatus').textContent = (chats.some(t => t.historyReady) ? '历史可读。' : '') +
        '网关已启动，正在重连 Codex 桌面。' +
        (state.pluginOwned ? '' : '若持续失败，请停止手机连接后台，再从 Codex 前台运行「恢复手机实时连接.command」。');
    } else if (chats.some(t => t.historyReady)) {
      $('desktopStatus').textContent += '。请在 Mac 上打开相应聊天。';
    }
  }
  $('etStatus').textContent = '内置组网 · ' + easytier.state + (easytier.version ? ' · ' + easytier.version : '');
  $('stopEt').hidden = !easytier.owned;
  renderDevices(gateway);
  $('events').replaceChildren(...state.events.slice().reverse().map(item => {
    const row = document.createElement('div');
    row.className = 'event';
    row.textContent = new Date(item.at).toLocaleTimeString() + ' · ' + item.message;
    return row;
  }));
  if (!state.events.length) $('events').textContent = '暂无运行记录';
  updateActions();
}
async function action(operation, success, onResult = refresh) {
  if (busy) return;
  feedback('');
  busy = true;
  refreshId++;
  $('settings').inert = true;
  updateActions();
  try {
    const result = await operation();
    await onResult(result);
    if (success) feedback(success);
  } catch (error) {
    if (error.status === 409) { conflict = dirty; clearPairing(); }
    // A save and the following start are distinct mutations. Even a failed
    // start may leave a new saved revision and the old runtime still active.
    if (error.status) await refresh().catch(unavailable);
    if (/管理员/.test(error.message)) adminSuggested = true;
    if (/尚未应用/.test(error.message)) unapplied = true;
    if (/Codex 程序|桌面应用内/.test(error.message)) $('locateBinary').hidden = false;
    feedback(error.message,true);
  }
  finally { busy = false; $('settings').inert = false; updateActions(); }
}
function draft() {
  const selected = mode(), bundled = selected === 'bundled';
  for (const field of $('settings').querySelectorAll('input,select,textarea')) {
    if (!field.validity.valid && !field.matches(':disabled')) {
      const group = field.closest('details');
      if (group) group.open = true;
      field.reportValidity();
      return;
    }
  }
  const all = $('allowSelectedChats').checked;
  const ids = all ? [] : [...new Set($('threadIds').value.split(/\r?\n/).map(s => s.trim()).filter(Boolean))];
  if (!all && !ids.length) {
    $('advanced').open = true;
    $('threadIds').focus();
    feedback('请选择全部聊天或指定至少一个聊天 ID。',true);
    return;
  }
  return {
    mode:selected, name:$('name').value.trim(), host:bundled ? $('cidr').value.trim().split('/')[0] : $('lanAdapter').value,
    port:Number($(bundled ? 'etPort' : 'lanPort').value), codexBinary:$('codexBinary').value.trim(),
    allowSelectedChats:all, autoStart:$('autoStart').checked,
    ...(selected !== 'existing' && $('lanHost').value !== (latest.config?.lanHost || '') ? {lanHost:$('lanHost').value} : {}),
    threads:ids.map(id => ({ id, name:latest.config?.threads?.find(t => t.id === id)?.name || '桌面聊天' })),
    ...(bundled ? {
      networkSecret:$('networkSecret').value, clearSecret:$('clearSecret').checked,
      easytier:{name:$('etName').value,cidr:$('cidr').value,peers:$('peers').value.split(/\r?\n/).map(s => s.trim()).filter(Boolean),listenPort:Number($('listenPort').value),rpcPort:Number($('rpcPort').value)}
    } : {})
  };
}
function saved() {
  dirty = false;
  $('networkSecret').value = '';
  $('clearSecret').checked = false;
}
function saveSettings(start) {
  if (conflict || !latest) return;
  const input = draft();
  if (!input) return;
  clearPairing();
  return action(async () => {
    const result = await call('config',{...input,expectedRevision:baseRevision});
    saved();
    unapplied = true;
    if (start) { await call('start',{expectedRevision:result.configRevision}); unapplied = false; }
  }, start ? '连接已启用' : '已保存，当前运行的连接保持不变');
}
$('settings').onsubmit = event => { event.preventDefault(); saveSettings(true); };
$('followCodex').onchange = () => {
  if ($('followCodex').disabled) return;
  const enabled = $('followCodex').checked;
  return action(() => call('follow-codex',{enabled}),
    (enabled ? '已开启' : '已关闭') + '「随 Codex 启动」，当前连接保持不变。', renderStatus);
};
$('saveOnly').onclick = () => saveSettings(false);
$('mergeConfig').onclick = () => resolveConflict(true);
$('reloadConfig').onclick = () => resolveConflict(false);
function diagnose() {
  return action(() => refresh().catch(unavailable), '', () => {});
}
$('diagnose').onclick = () => {
  const show = $('diagnosis').hidden;
  $('diagnosis').hidden = !show;
  $('diagnose').textContent = show ? '收起诊断' : '一键诊断';
  $('diagnose').setAttribute('aria-expanded',String(show));
  if (show) return diagnose();
};
$('checkAgain').onclick = diagnose;
$('resume').onclick = () => {
  if (conflict) return;
  if (dirty || latest.config.mode !== mode()) return saveSettings(true);
  return action(async () => {
    await call('start',{expectedRevision:baseRevision});
    unapplied = false;
  },'连接已启动，原配对继续有效');
};
$('stop').onclick = () => {
  if (confirm('停止手机连接？已配对设备会断开，已有网络不受影响。'))
    action(() => call('stop',{}),'连接已停止');
};
$('stopEt').onclick = () => {
  if (confirm('停止插件启动的 EasyTier？通过该组网连接的手机会断开。'))
    action(() => call('easytier-stop',{}),'内置组网已停止');
};
$('restartAdmin').onclick = () => {
  if (confirm('请在 Windows 中确认管理员权限。插件会重新启动并打开新的设置页，未保存的修改将丢失。'))
    return action(() => call('elevate',{}),'请在 Windows 中确认授权，随后使用新打开的设置页。');
};
$('permissions').onclick = () => action(() => call('permissions',{}),'请在系统设置中检查网络权限。');
$('locateBinary').onclick = () => {
  $('advanced').open = true;
  $('codexBinary').focus();
};
// Export belongs to this one click, never to a persisted form preference.
// A request for an onboarding code must never fall back to a pairing-only QR.
function generatePairing(join) {
  if (conflict) return;
  return action(async () => {
    clearPairing();
    const revision = pairingRevision, selected = mode();
    let localImport;
    if (join) {
      if (selected !== 'external') throw Error('请先选择「已有 EasyTier」。');
      if (!localNetworks.size) await readLocalEt();
      if (document.hidden || revision !== pairingRevision) return;
      localImport = localImportRequest();
      if (!localImport) {
        if (!localNetworks.size) throw Error($('localEtNote').textContent);
        throw Error(localNetworks.get($('lanAdapter').value)?.note || '请先选择可导入的本机 EasyTier 网络。');
      }
    }
    const apply = needsApply(), config = apply ? draft() : null;
    if (apply && !config) return;
    if (join) {
      const network = localNetworks.get(localImport.localAddress);
      if (!confirm('为「' + network.name + '」生成入网并配对二维码？\n电脑虚拟地址 ' + localImport.localAddress +
        '\n二维码和复制内容含组网密钥，请仅在自己的手机上使用。' + (apply ? '\n将保存并启用所选连接。' : ''))) return;
    }
    if (document.hidden || revision !== pairingRevision) return;
    const issuedAt = Date.now(), prior = new Map(latest.gateway.devices.map(device => [device.id,device.pairedAt]));
    const info = await call('pairing',{ expectedRevision:baseRevision,rotate:true,mode:selected,apply,...(apply ? {config} : {}),...localImport });
    if (apply) { saved(); unapplied = false; }
    if (document.hidden || revision !== pairingRevision) return;
    const onboard = join || selected === 'bundled', et = info.easytier;
    if (onboard) {
      if (info.networkMode !== 'easytier' || typeof et?.name !== 'string' || !et.name.trim() ||
          typeof et.secret !== 'string' || typeof et.peers !== 'string' || !et.peers.trim() ||
          et.dhcp !== true || typeof et.networkCidr !== 'string' ||
          (join && et.networkCidr.split('/')[0] !== localImport.localAddress)) {
        throw Error('未取得完整组网配置，未生成二维码。请重新读取网络后重试。');
      }
    } else if (et !== undefined || info.networkMode === 'easytier') {
      throw Error('返回的二维码类型与所选方式不一致，请重新生成。');
    }
    try {
      const qr = qrcode(0,'M');
      qr.addData(unescape(encodeURIComponent(JSON.stringify(info))));
      qr.make();
      $('qr').innerHTML = qr.createSvgTag({ scalable:true });
    } catch { throw Error('二维码生成失败，请检查插件资源或精简组网参数。'); }
    $('pairingJson').value = JSON.stringify(info);
    const expires = new Date(info.expiresAt);
    $('qrTitle').textContent = onboard ? '入网并配对 · ' + et.name :
      selected === 'external' ? '仅配对 · 不含组网配置' : '用 Codex LAN 扫码添加电脑';
    $('qrInstructions').textContent = onboard
      ? '新电脑用「扫码添加电脑」。已配对这台电脑时，打开「设置 → EasyTier 组网 → 扫码导入组网配置」。'
      : selected === 'external' ? '已入网的手机用「扫码添加电脑」。要导入组网配置，请改点「入网并配对」。'
      : '在手机首页或聊天右上角「⋯」中点「扫码添加电脑」。';
    $('expires').textContent = (onboard ? '含组网密钥，' : '') +
      '有效至 ' + expires.toLocaleTimeString() + '，请勿分享二维码。';
    $('pairing').hidden = false;
    pendingPairing = { address:info.address, prior, issuedAt, awaitingRevision:apply };
    $('pairing').scrollIntoView({block:'nearest'});
    expiryTimer = setTimeout(() => { clearPairing(); updateActions(); feedback('二维码已过期，请重新生成。'); }, Math.max(0,expires.getTime()-Date.now()));
  });
}
$('pair').onclick = () => generatePairing(false);
$('pairWithEt').onclick = () => generatePairing(true);
$('copy').onclick = async () => {
  try { await navigator.clipboard.writeText($('pairingJson').value); feedback('已复制配对信息，请仅在自己的手机上使用'); }
  catch { $('pairingJson').hidden = false; $('pairingJson').select(); feedback('请手动复制选中内容'); }
};
$('hideQr').onclick = () => { clearPairing(); updateActions(); };
function edited() {
  dirty = true;
  clearPairing();
  updateScope();
  updateActions();
}
$('settings').addEventListener('input', edited);
$('autoStart').onchange = edited;
for (const radio of $('settings').elements.network) radio.onchange = () => showMode();
$('lanAdapter').onchange = () => {
  dirty = true;
  clearPairing();
  populateAdapters($('lanAdapter').value);
  populateSecondary($('lanHost').value);
  updateActions();
};
$('readLocalEt').onclick = () => action(async () => { clearPairing(); await readLocalEt(); });
$('refreshAdapters').onclick = () => action(async () => {},'已刷新本机网络接口');
document.addEventListener('visibilitychange', () => {
  if (document.hidden) { clearPairing(); updateActions(); }
  else if (!busy) refresh().catch(unavailable);
});
function unavailable(error) {
  health('badge','后台不可用','badge caution');
  $('headline').textContent = '请重新打开手机连接设置';
  for (const id of ['adapterState','gatewayState','desktopState','phoneState']) health(id,'未知');
  $('service').hidden = $('savedScope').hidden = $('stop').hidden = $('diagnosis').hidden = true;
  $('diagnose').setAttribute('aria-expanded','false');
  $('diagnose').textContent = '一键诊断';
  $('scopeDetails').hidden = true;
  $('scopeList').textContent = '';
  $('activeScope').textContent = '无法确认当前生效的聊天范围';
  retryAt = null;
  retryMessage = '';
  countdown();
  latest = null;
  updateActions();
  $('followCodex').disabled = true;
  $('runMode').textContent = '状态未知';
  $('runMode').classList.remove('online');
  $('followCodexHint').textContent = '暂时无法读取启动偏好。';
  $('desktopStatus').textContent = '上次记录的地址可能已失效，请重新打开设置页。';
  clearPairing();
  feedback(error.message,true);
}
refresh().catch(unavailable);
let lastPoll = 0;
setInterval(() => {
  if (!document.hidden && retryAt) countdown();
  if (busy || document.hidden || Date.now() - lastPoll < (pendingPairing ? 1000 : 5000)) return;
  lastPoll = Date.now();
  refresh().catch(unavailable);
},1000);
