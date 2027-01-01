import https from 'node:https';
import { MobileAttachments, validateAttachmentIds } from './mobile-attachments.mjs';
import { randomBytes, createHash, timingSafeEqual } from 'node:crypto';
import { gzipSync } from 'node:zlib';
import { mobileStateWindow,prioritizeThreads } from './state-sync.mjs';
import { findChatFile, readChatFile } from './chat-files.mjs';

// Never forward raw desktop input, upload paths or composer metadata supplied
// by a client. Only the gateway can resolve attachment IDs into local files.
const commandFields = new Set(['threadId','op','text','attachmentIds','skillId','model','effort','serviceTier',
  'messageId','requestId','turnId','decision','answers']);
const hash = value => createHash('sha256').update(value).digest('hex');
function fail(status, message) { return Object.assign(new Error(message), { status }); }
async function body(request) {
  if (!request.headers['content-type']?.startsWith('application/json')) throw fail(415, '需要 JSON 请求');
  let size = 0; const chunks = [];
  for await (const chunk of request) {
    size += chunk.length;
    if (size > 65536) throw fail(413, '请求过大');
    chunks.push(chunk);
  }
  try { const value = JSON.parse(Buffer.concat(chunks)); if (!value || Array.isArray(value) || typeof value !== 'object') throw 0; return value; }
  catch { throw fail(400, '无效 JSON'); }
}
function reply(response, status, value) {
  if (response.destroyed || response.writableEnded) return;
  let bytes = Buffer.from(JSON.stringify(value));
  const acceptsGzip = String(response.req?.headers['accept-encoding'] || '').split(',').some(part => {
    const [encoding, ...params] = part.trim().split(';');
    return encoding === 'gzip' && !params.some(p => /^\s*q\s*=\s*0(?:\.0*)?\s*$/.test(p));
  });
  const compressed = acceptsGzip && bytes.length >= 2048;
  if (compressed) bytes = gzipSync(bytes, { level: 1 });
  response.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store', 'x-content-type-options': 'nosniff',
    vary: 'Accept-Encoding', 'content-length': bytes.length, ...(compressed ? { 'content-encoding': 'gzip' } : {}) });
  response.end(bytes);
}

// Each paired device has its own bounded receipt history. Keep in-flight
// operations separate: a busy device cannot evict a request still executing.
// An ambiguous desktop timeout is never treated as permission to resend.
const validOperationId = id => typeof id === 'string' && /^[a-zA-Z0-9-]{16,80}$/.test(id);
class Receipts {
  constructor(now) {
    this.now = now;
    this.pending = new Map();
    this.finished = new Map();
    this.uncertain = new Map();
  }
  prune(rows, ttl, limit) {
    const cutoff = this.now() - ttl;
    for (const [key,row] of rows) {
      if (rows.size <= limit && row.at > cutoff) break;
      rows.delete(key);
    }
  }
  trim() {
    this.prune(this.finished, 24*60*60*1000, 2048);
    this.prune(this.uncertain, 7*24*60*60*1000, 4096);
  }
  get(id) {
    this.trim();
    return this.pending.get(id) || this.finished.get(id) || this.uncertain.get(id);
  }
  run(id, payloadHash, op, threadId, execute) {
    const prior = this.get(id);
    if (prior) {
      if (prior.payloadHash !== payloadHash) throw fail(409, '操作编号已被其他请求使用');
      if (prior.status === 'pending') return prior.promise;
      if (prior.status === 'accepted') return Promise.resolve(prior.value);
      throw Object.assign(fail(prior.errorStatus, prior.message), {notDelivered:prior.status === 'failed'});
    }
    if (this.pending.size >= 64) throw Object.assign(fail(429, '操作正在执行，请稍后再试'), {notDelivered:true});
    const meta = { payloadHash, op, threadId };
    const finish = fields => {
      this.pending.delete(id);
      const rows = fields.status === 'unknown' ? this.uncertain : this.finished;
      rows.set(id, { ...meta, ...fields, at:this.now() });
      this.trim();
    };
    const promise = Promise.resolve().then(execute).then(value => {
      finish({ status:'accepted', value });
      return value;
    }, error => {
      finish({ status:error.notDelivered === true ? 'failed' : 'unknown',
        errorStatus:error.status || 409, message:error.message });
      throw error;
    });
    this.pending.set(id, { ...meta, status:'pending', promise });
    return promise;
  }
}

// No generic RPC proxy. Only explicitly configured chats and supported operations.
export function createGateway({ tls, bridge, uploads = new MobileAttachments(), desktopVersion = '', deviceName = 'Codex 电脑', deviceId, connectionAddresses = {}, devices = [], saveDevices = async () => {}, pairingCode = randomBytes(16).toString('hex'), pairingTtlMs = 600000, now = Date.now }) {
  const sessions = new Map(devices.map(device => [device.tokenHash, device]));
  const syncWindows = new Map();
  const selections=new Map();
  let pairingUntil = now() + pairingTtlMs;
  const attempts = new Map(), receipts = new Map(), locks = new Map();
  function forDevice(session) {
    if (!sessions.has(session)) throw fail(401,'设备授权已撤销');
    if (!receipts.has(session)) receipts.set(session, new Receipts(now));
    return receipts.get(session);
  }
  function stateInfo() {
    return {version, desktopVersion, deviceId, connectionAddresses,
      desktopConnected:bridge.client?.initialized === true};
  }
  let persistence = Promise.resolve();
  const mutateSessions = change => {
    const operation = persistence.catch(() => {}).then(async () => {
      const previous = new Map(sessions);
      try { change(); await saveDevices([...sessions.values()]); }
      catch (error) { sessions.clear(); for (const [key, value] of previous) sessions.set(key, value); throw error; }
    });
    persistence = operation;
    return operation;
  };
  let version = 0, fileReads = 0, historyReads = 0;
  const waiters = new Set();
  let publishTimer, lastPublished = -Infinity;
  const publish = () => {
    publishTimer = null;
    lastPublished = performance.now();
    version++;
    for (const wake of [...waiters]) wake();
  };
  // Wake a waiting phone immediately after a quiet period. A burst of
  // desktop patches still produces a bounded number of mobile snapshots.
  const changed = () => {
    if (publishTimer) return;
    const remaining = 120 - (performance.now() - lastPublished);
    if (remaining <= 0) return publish();
    publishTimer = setTimeout(publish, remaining);
    publishTimer.unref();
  };
  bridge.on('changed', changed);
  const handle = async (request, response) => {
    let validatingCommand = false;
    try {
      // Native client only. Prevent browser-origin requests and CSRF pairing.
      if (request.headers.origin || request.headers['sec-fetch-site']) throw fail(403, '仅允许已配对客户端');
      const url = new URL(request.url, 'https://localhost');
      if (request.method === 'GET' && url.pathname === '/v1/info') {
        reply(response, 200, { protocol: 1, desktopVersion, deviceName, deviceId, pairingOpen: now() < pairingUntil }); return;
      }
      if (request.method === 'POST' && url.pathname === '/v1/pair') {
        if (now() >= pairingUntil) throw fail(403, '配对码已过期，请重启连接服务生成新码');
        const ip = request.socket.remoteAddress;
        let rate = attempts.get(ip);
        if (!rate || now() - rate.start > 60000) {
          rate = { start: now(), count: 0 };
          if (attempts.size >= 256) attempts.delete(attempts.keys().next().value);
          attempts.set(ip, rate);
        }
        if (++rate.count > 5) throw fail(429, '配对尝试过多，请一分钟后重试');
        const input = await body(request);
        if (typeof input.code !== 'string' || !timingSafeEqual(Buffer.from(hash(input.code)), Buffer.from(hash(pairingCode)))) throw fail(403, '配对码不正确');
        // Re-pairing a pinned computer with a valid existing credential should
        // survive a lost response. Never identify a device by its model name.
        if (input.replaceToken !== undefined && (typeof input.replaceToken !== 'string' || !/^[a-f0-9]{64}$/.test(input.replaceToken)))
          throw fail(400,'原配对凭据格式无效');
        const previous = input.replaceToken ? hash(input.replaceToken) : null;
        let token;
        try { await mutateSessions(() => {
          const old = previous && sessions.get(previous);
          if (old) {
            token = input.replaceToken;
            sessions.set(previous,{...old, pairedAt:now(), lastSeen:now()});
            return;
          }
          if (sessions.size >= 16) throw fail(409, '设备数量已达上限，请在电脑清理授权');
          token = randomBytes(32).toString('hex');
          const device = { tokenHash:hash(token), name:String(input.name || 'Android').slice(0,60), createdAt:now() };
          sessions.set(device.tokenHash,device);
        }); } catch (error) { if (error.status === 409) throw error; throw fail(500, '保存配对失败'); }
        reply(response, 200, { token, deviceId, deviceName, protocol: 1 }); return;
      }
      const token = request.headers.authorization?.match(/^Bearer ([a-f0-9]{64})$/)?.[1];
      const sessionHash = token && hash(token);
      if (!sessionHash || !sessions.has(sessionHash)) throw fail(401, '请先配对');
      sessions.get(sessionHash).lastSeen = now();
      if (request.method === 'GET' && url.pathname === '/v1/receipt') {
        const id = url.searchParams.get('id');
        if (!validOperationId(id)) throw fail(400,'缺少有效操作编号');
        const row = receipts.get(sessionHash)?.get(id);
        // No prompt, answer, attachment, error text or other device's result.
        reply(response,200,row ? {status:row.status,op:row.op,threadId:row.threadId} : {status:'unknown'});
        return;
      }
      if (url.pathname === '/v1/attachments' || url.pathname === '/v1/commands') {
        const threadId = url.searchParams.get('threadId');
        if (!threadId) throw fail(400,'缺少聊天编号');
        if (url.pathname === '/v1/attachments' && request.method === 'DELETE') {
          await uploads.cancel(url.searchParams.get('id'),sessionHash,threadId);
          reply(response,200,{deleted:true}); return;
        }
        const authorized = () => sessions.has(sessionHash) &&
          (bridge.canSend?.(threadId) ?? bridge.snapshot().some(row=>row.id===threadId && row.ready && row.writable));
        if (!authorized()) throw fail(403,'请先选择已连接且可发送的聊天');
        if (url.pathname === '/v1/commands' && request.method === 'GET') {
          let list;
          try { list = await bridge.commands(threadId); }
          catch { throw fail(409,'无法读取电脑技能，请稍后刷新'); }
          if (!authorized()) throw fail(403,'设备或聊天授权已变化');
          reply(response,200,list); return;
        }
        if (url.pathname === '/v1/attachments' && request.method === 'POST') {
          if (request.headers['content-type']?.split(';')[0].trim() !== 'application/octet-stream')
            throw fail(415,'请上传原始文件内容');
          const file = await uploads.receive(request,{name:url.searchParams.get('name'),session:sessionHash,threadId,authorized});
          reply(response,200,file); return;
        }
        throw fail(405,'不支持此操作');
      }
      if (request.method === 'GET' && url.pathname === '/v1/file') {
        const thread=bridge.snapshot().find(thread=>thread.id===url.searchParams.get('threadId'));
        if(!thread)throw fail(403,'聊天不在授权范围内');
        const reference=findChatFile(thread,url.searchParams.get('id'));
        if(fileReads>=2)throw fail(429,'文件正在读取，请稍后重试');
        fileReads++;
        try{
          const bytes=await readChatFile(reference,bridge.fileRoot?.(thread.id));
          if(!sessions.has(sessionHash))throw fail(401,'设备授权已撤销');
          if(response.destroyed)return;
          response.writeHead(200,{'content-type':'application/octet-stream','cache-control':'no-store','x-content-type-options':'nosniff','content-length':bytes.length});response.end(bytes);return;
        }finally{fileReads--;}
      }
      if (request.method === 'DELETE' && url.pathname === '/v1/session') {
        try { await mutateSessions(() => sessions.delete(sessionHash)); } catch { throw fail(500, '撤销失败'); }
        receipts.delete(sessionHash);syncWindows.delete(sessionHash);selections.delete(sessionHash);await uploads.clear(sessionHash);
        changed(); reply(response, 200, { revoked: true }); return;
      }
      if (request.method === 'GET' && url.pathname === '/v1/threads') {
        reply(response, 200, { threads: await bridge.catalog(),canCreateThreads:!!bridge.allowSelectedChats&&!!bridge.chatCreator }); return;
      }
      if(request.method==='POST'&&url.pathname==='/v1/threads/new'){
        const input=await body(request),id=request.headers['idempotency-key'];
        if(typeof input.baseThreadId!=='string'||input.name!==undefined&&(typeof input.name!=='string'||input.name.length>80))throw fail(400,'请选择项目，会话名称最多 80 字符');
        if(!validOperationId(id))throw fail(400,'缺少有效操作编号');
        const digest=hash(JSON.stringify(['new-thread',input]));
        try {
          const created=await forDevice(sessionHash).run(id,digest,'new-thread',input.baseThreadId,()=>{
            if(!sessions.has(sessionHash))throw fail(401,'设备授权已撤销');
            return bridge.createThread(input);
          });
          if(!sessions.has(sessionHash))throw fail(401,'设备授权已撤销');
          selections.set(sessionHash,created.id);reply(response,200,created);
        } catch(error){throw fail(error.status||409,error.message);}
        return;
      }
      if (request.method === 'GET' && url.pathname === '/v1/history') {
        if(historyReads>=2)throw fail(429,'历史正在同步，请稍后重试');historyReads++;
        try { const thread=await bridge.history(url.searchParams.get('threadId'));if(!sessions.has(sessionHash))throw fail(401,'设备授权已撤销');reply(response,200,{thread}); }
        catch(error){throw fail(error.status||403,error.message);}finally{historyReads--;}return;
      }
      if (request.method === 'GET' && url.pathname === '/v1/usage') {
        reply(response, 200, await bridge.usage()); return;
      }
      if (request.method === 'GET' && url.pathname === '/v1/models') {
        const threadId=url.searchParams.get('threadId');
        if(!bridge.snapshot().some(thread=>thread.id===threadId))throw fail(403,'聊天不在授权范围内');
        try{reply(response,200,await bridge.modelOptions(threadId));}catch(error){throw fail(400,error.message);}return;
      }
      if (request.method === 'POST' && url.pathname === '/v1/select') {
        const input = await body(request);
        if (typeof input.threadId !== 'string') throw fail(400, '需要聊天 ID');
        try { await bridge.openThread(input.threadId); } catch (error) { throw fail(error.code === 'THREAD_NOT_FOUND' ? 404 : error.status === 503 ? 503 : 403, error.message); }
        selections.set(sessionHash,input.threadId);
        bridge.selectPrediction?.(input.threadId);
        changed(); reply(response, 200, { selected: input.threadId }); return;
      }
      if (request.method === 'GET' && url.pathname === '/v1/state') {
        if (url.searchParams.get('after') === String(version) && (url.searchParams.get('delta') !== '1' || syncWindows.has(sessionHash))) {
          if (waiters.size >= 32) throw fail(429, '连接过多');
          // Only the server-side, authorized selection is eligible. Do not
          // hold priority after a cancelled request, disconnect or timeout.
          const selected = selections.get(sessionHash);
          const release = selected && url.searchParams.get('live') === '1'
            ? bridge.watchThread?.(selected) : undefined;
          try {
            await new Promise(resolve => {
              const done = () => { clearTimeout(timer); waiters.delete(done); response.off('close', done); resolve(); };
              const timer = setTimeout(done, 20000); waiters.add(done); response.once('close', done);
            });
          } finally { release?.(); }
          if (response.destroyed) return;
        }
        if (!sessions.has(sessionHash)) throw fail(401, '设备授权已撤销');
        if (url.searchParams.get('delta') === '1') {
          const result = mobileStateWindow(prioritizeThreads(bridge.snapshot(selections.get(sessionHash) ?? null),selections.get(sessionHash)), syncWindows.get(sessionHash), version, url.searchParams.get('after'));
          syncWindows.set(sessionHash, result.baseline);
          reply(response, 200, { ...stateInfo(), ...result.payload });
        } else reply(response, 200, { ...stateInfo(), threads: prioritizeThreads(bridge.snapshot(selections.get(sessionHash) ?? null),selections.get(sessionHash)) });
        return;
      }
      if (request.method === 'POST' && url.pathname === '/v1/command') {
        validatingCommand = true;
        const input = await body(request);
        if (typeof input.threadId !== 'string' || !['start', 'steer', 'queue', 'queue-remove', 'interrupt', 'approve', 'model', 'answer', 'compact'].includes(input.op)) throw fail(400, '不支持的操作');
        const messaging = ['start','steer','queue'].includes(input.op);
        if (Object.keys(input).some(key=>!commandFields.has(key))) throw fail(400,'操作包含不支持的参数');
        if ('attachmentIds' in input) {
          if (!messaging) throw fail(400,'此操作不支持附件');
          validateAttachmentIds(input.attachmentIds);
        }
        if ('skillId' in input && (!['start','steer'].includes(input.op) || typeof input.skillId !== 'string' ||
          !/^[a-f0-9]{64}$/.test(input.skillId))) throw fail(400,'技能编号无效或此操作不支持技能');
        if (messaging && (typeof input.text !== 'string' || input.text.length > 16000 ||
          (!input.text.trim() && !input.skillId && !input.attachmentIds?.length))) throw fail(400,'消息应为 1–16000 字符');
        // Native next-turn overrides are a pair of strings. Only the bridge
        // maps effort to the desktop's thinking parameter after validation.
        if (input.op !== 'model' && 'serviceTier' in input) throw fail(400, '此操作不接受该模型参数');
        if (input.op !== 'model' && ('model' in input || 'effort' in input)) {
          if (input.op !== 'start' || typeof input.model !== 'string' || !input.model.trim()
            || typeof input.effort !== 'string' || !input.effort.trim()) throw fail(400, '仅新任务可同时指定模型和思考强度');
        }
        if (!bridge.snapshot().some(thread => thread.id === input.threadId)) throw fail(403, '聊天不在授权范围内');
        const id = request.headers['idempotency-key'];
        if (!validOperationId(id)) throw fail(400, '缺少有效操作编号');
        validatingCommand = false;
        const digest = hash(JSON.stringify(['command',input]));
        try {
          const value = await forDevice(sessionHash).run(id,digest,input.op,input.threadId,async () => {
            const prior = locks.get(input.threadId) || Promise.resolve();
            const work = prior.catch(() => {}).then(async () => {
              const action = { at:new Date().toISOString(), deviceName:sessions.get(sessionHash)?.name,
                threadId:input.threadId, op:input.op, requestId:input.requestId, decision:input.decision };
              let dispatched = false;
              try {
                const dispatch = attachments => {
                  if (!sessions.has(sessionHash)) throw fail(401,'设备授权已撤销');
                  dispatched = true;
                  return bridge.command(input.threadId,attachments ? {...input,attachments} : input);
                };
                const result = input.attachmentIds?.length
                  ? await uploads.submit(input.attachmentIds,sessionHash,input.threadId,dispatch) : await dispatch();
                if (input.op === 'answer' && ['desktop-form','delegation'].includes(result?.delivery))
                  action.delivery = result.delivery;
                server.emit('controlAction', { ...action, ok:true }); return result;
              } catch (error) {
                if (!dispatched) error.notDelivered = true;
                server.emit('controlAction', { ...action, ok:false });
                throw error;
              }
            });
            locks.set(input.threadId,work);
            try { return await work; }
            finally { if (locks.get(input.threadId) === work) locks.delete(input.threadId); }
          });
          reply(response,200,value);
        } catch (error) { throw Object.assign(fail(error.status || 409,error.message),{notDelivered:error.notDelivered===true}); }
        return;
      }
      throw fail(404, '接口不存在');
    } catch (error) {
      reply(response, error.status || 500, { error:error.status ? error.message : '服务请求失败',
        ...((validatingCommand || error.notDelivered === true) ? {notDelivered:true} : {}) });
    }
  };
  const createListener = () => {
    const listener = https.createServer({ ...tls, minVersion:'TLSv1.2', maxHeaderSize:8192 }, handle);
    listener.requestTimeout = 30000; listener.headersTimeout = 10000; listener.maxConnections = 40;
    return listener;
  };
  const server = createListener();
  server.on('close', () => { uploads.clear(); clearTimeout(publishTimer); bridge.off('changed', changed); for (const wake of [...waiters]) wake(); });
  return {
    createListener,
    server,
    get pairingCode() { return pairingCode; },
    get pairingUntil() { return pairingUntil; },
    rotatePairing() { pairingCode = randomBytes(16).toString('hex'); pairingUntil = now() + pairingTtlMs; attempts.clear(); return { code: pairingCode, expiresAt: pairingUntil }; },
    listDevices() { return [...sessions.values()].map(device => ({ id: device.tokenHash.slice(0, 24), name: device.name, createdAt: device.createdAt, pairedAt:device.pairedAt, lastSeen: device.lastSeen, recentlyOnline: !!device.lastSeen && now() - device.lastSeen < 45000 })); },
    async revokeDevice(id) {
      const key = [...sessions.keys()].find(key => key.slice(0, 24) === id);
      if (!key) throw fail(404, '设备不存在');
      await mutateSessions(() => sessions.delete(key)); receipts.delete(key);syncWindows.delete(key);selections.delete(key);await uploads.clear(key); changed(); return { revoked: true };
    },
  };
}
