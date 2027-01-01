import { messageInput } from './mobile-skills.mjs';
import net from 'node:net';
import { lstat, readdir } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { EventEmitter } from 'node:events';
import { randomUUID } from 'node:crypto';
import { encodeFrame, FrameDecoder } from './desktop-ipc.mjs';
import { TOOL_DETAIL_LIMIT, TURN_DETAIL_LIMIT } from './turn-timeline.mjs';

// A long-running turn can contain megabytes of command output. Bound the
// cached native snapshot before cloning and signing it on each poll. Never
// trim user/assistant messages or self-delegation envelopes as tool output.
function compactItems(items) {
  let remaining = TURN_DETAIL_LIMIT;
  function take(text) {
    const result = text.slice(0, Math.min(remaining, TOOL_DETAIL_LIMIT));
    remaining -= result.length;
    return result;
  }
  return items.map(item => {
    if (item.type === 'reasoning') return { type: item.type, id: item.id, summary: item.summary };
    if (item.type !== 'commandExecution') return item;
    const copy = { ...item };
    if (typeof item.command === 'string') {
      copy.command = take(item.command);
      if (item.command.length !== copy.command.length) copy.commandTruncated = true;
    }
    if (typeof item.output?.text === 'string') {
      const text = take(item.output.text);
      copy.output = { text, truncated: item.output.truncated || text.length !== item.output.text.length };
    }
    return copy;
  });
}

// Desktop creates a private directory in the system /tmp, not the per-user
// TMPDIR. Reject symbolic links and endpoints shared with other users.
async function privateEntry(path, type) {
  const info = await lstat(path).catch(() => null);
  if (!info || info.uid !== process.getuid() || (info.mode & 0o077) !== 0) return null;
  return (type === 'socket' ? info.isSocket() : info.isDirectory()) ? info : null;
}

export async function macDesktopSockets(root = '/tmp') {
  const candidates = [];
  for (const name of await readdir(root)) {
    if (!name.startsWith('codex-app-tools-')) continue;
    const dir = join(root, name);
    if (!await privateEntry(dir, 'directory')) continue;
    for (const file of await readdir(dir).catch(() => [])) {
      // The companion .sock.mcp endpoint speaks a different protocol.
      if (!file.endsWith('.sock')) continue;
      const path = join(dir, file);
      const info = await privateEntry(path, 'socket');
      if (info) candidates.push({ path, time: info.mtimeMs });
    }
  }
  return candidates.sort((a, b) => b.time - a.time).map(row => row.path);
}

export function windowsDesktopPipes(names) {
  // The adjacent .mcp endpoint uses a different transport. Keep the base
  // name flexible for versions that do not use a UUID as the instance ID.
  return names.filter(name => /^codex-app-tools-[a-z0-9_-]+$/i.test(name))
    .map(name => '\\\\.\\pipe\\' + name);
}

// Desktop 26.1120 moved conversation control into the host process. Its app
// tools bridge can read and submit to that same host without another writer.
export class DesktopNativeClient extends EventEmitter {
  constructor({ pipePath, platform = process.platform, macSocketRoot, timeoutMs = 30000,
    pollMs = 1500, idlePollMs = Math.max(pollMs, 5000), controlThreadIds = [] } = {}) {
    super();
    this.platform = platform;
    this.macSocketRoot = macSocketRoot;
    this.connectionMode = 'native';
    this.pipePath = pipePath;
    this.timeoutMs = timeoutMs;
    this.pollMs = pollMs;
    this.idlePollMs = idlePollMs;
    this.controlThreadIds = new Set(controlThreadIds);
    this.pending = new Map();
    this.subscriptions = new Map();
    this.metadata = new Map();
    this.capabilities = { start: false, steer: false, queue: false, model: false, interrupt: false, approvals: false, answer: false };
  }

  async connect() {
    if (this.closed) throw Error('桌面连接已关闭');
    if (this.initialized) return;
    this.connectionNotice = '请在电脑上打开 Codex 窗口，插件会自动重连。';
    const pipes = this.pipePath ? [this.pipePath] : this.platform === 'darwin'
      ? await macDesktopSockets(this.macSocketRoot) : windowsDesktopPipes(await readdir('\\\\.\\pipe\\'));
    let error;
    for (const pipePath of pipes) {
      if (this.platform === 'darwin' && (!await privateEntry(dirname(pipePath), 'directory')
        || !await privateEntry(pipePath, 'socket'))) continue;
      if (this.closed) throw Error('桌面连接已关闭');
      try {
        await this.open(pipePath);
        this.connectionNotice = '正在连接 Codex 桌面服务，请稍候。';
        // Renderer discovery may take 10 s even on an open socket. Keep the
        // short socket-open deadline for stale endpoints on both platforms.
        const discoveryMs = Math.min(this.timeoutMs, 11000);
        let tools;
        try {
          ({ tools } = await this.request('tools/list', { threadStartKind: 'all' }, discoveryMs));
        } catch (failure) {
          // Discovery happens before any thread is selected. Opening another
          // chat cannot resolve a failed connection to the desktop host.
          this.connectionNotice = this.platform === 'darwin'
            ? 'Mac 未接通 Codex 桌面，正在重试。若持续失败，请从 Codex 前台恢复手机连接。'
            : '尚未接通桌面服务，正在重试。请保持 Codex 窗口打开。';
          throw failure;
        }
        const has = name => Array.isArray(tools) && tools.some(tool => tool.namespace === 'codex_app' && tool.name === name);
        if (!has('read_thread')) {
          this.connectionNotice = '电脑端未提供会话读取接口，请检查 Codex 版本和登录状态。';
          throw Error('桌面未提供会话读取接口');
        }
        if (this.closed || this.socket.destroyed) throw Error('桌面通信已断开');
        this.capabilities.start = this.capabilities.steer = has('send_message_to_thread');
        // This only selects a model for a new prompt. It does not grant the
        // legacy RPC that changes persistent thread settings.
        const fields = tools.find(tool => tool.namespace === 'codex_app' && tool.name === 'send_message_to_thread')?.inputSchema?.properties;
        this.capabilities.model = fields?.model?.type === 'string' && fields?.thinking?.type === 'string';
        this.modelConstraints = this.capabilities.model ? {
          models: Array.isArray(fields.model.enum) ? new Set(fields.model.enum) : null,
          efforts: Array.isArray(fields.thinking.enum) ? new Set(fields.thinking.enum) : null,
        } : undefined;
        this.connectionNotice = this.capabilities.start
          ? this.capabilities.model
            ? '可为下一条新任务选择模型和思考强度。停止、审批和管理队列请在电脑处理。'
            : '桌面兼容模式定时刷新。停止、审批、切换模型和管理队列请在电脑处理。'
          : '当前桌面仅支持读取会话，发送和其他操作请在电脑处理。';
        this.initialized = true;
        return;
      } catch (failure) {
        // An old socket file should not mask a live renderer's error.
        if (!error || !['ENOENT','ECONNREFUSED'].includes(failure.code)) error = failure;
        this.socket?.destroy();
      }
    }
    throw error ?? Error('未找到新版桌面的本机通信入口');
  }

  async open(pipePath) {
    const socket = net.createConnection(pipePath);
    this.socket = socket;
    const decoder = new FrameDecoder(message => {
      const pending = this.pending.get(message.id);
      if (!pending) return;
      this.pending.delete(message.id);
      clearTimeout(pending.timer);
      if (message.error) {
        // JSON-RPC validation failures occur before tool execution.
        const notDelivered = [-32600, -32601, -32602].includes(message.error.code);
        pending.reject(Object.assign(Error(message.error.message), {notDelivered}));
      } else pending.resolve(message.result);
    }, { maxFrameBytes: 8 * 1024 * 1024 });
    socket.on('data', chunk => { try { decoder.push(chunk); } catch { socket.destroy(); } });
    socket.on('error', () => {});
    socket.on('close', () => {
      if (this.socket !== socket) return;
      const wasInitialized = this.initialized;
      this.initialized = false;
      if (wasInitialized) this.connectionNotice = '桌面连接已断开，插件会自动重连。';
      for (const id of this.subscriptions.keys()) this.unfollowThread(id);
      for (const pending of this.pending.values()) { clearTimeout(pending.timer); pending.reject(Error('桌面通信已断开')); }
      this.pending.clear();
      if (wasInitialized && !this.closed) this.emit('disconnected');
    });
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => { socket.destroy(); reject(Error('桌面通信连接超时')); }, Math.min(this.timeoutMs, 3000));
      socket.once('connect', () => { clearTimeout(timer); resolve(); });
      socket.once('error', error => { clearTimeout(timer); reject(error); });
      socket.once('close', () => { clearTimeout(timer); reject(Error('桌面通信已断开')); });
    });
  }

  request(method, params, timeoutMs = this.timeoutMs) {
    return new Promise((resolve, reject) => {
      if (this.closed || !this.socket?.writable) return reject(Object.assign(Error('桌面通信已断开'), {notDelivered:true}));
      const id = randomUUID();
      const socket = this.socket;
      const timer = setTimeout(() => {
        this.pending.delete(id);
        // A stalled desktop may have left an obsolete socket behind. Let the
        // bridge discover a fresh endpoint, never replay a timed-out command.
        socket.destroy();
        reject(Error('桌面通信请求超时，请刷新核对，勿自动重发'));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      this.socket.write(encodeFrame({ jsonrpc: '2.0', id, method, params }));
    });
  }

  async call(tool, args, threadId) {
    const result = await this.request('tools/call', {
      namespace: 'codex_app', tool, arguments: args, hostId: 'local', callerSource: 'codex',
      threadId, turnId: this.metadata.get(threadId)?.turnId || 'codex-lan:' + randomUUID(), callId: randomUUID(),
    });
    const text = result.contentItems?.filter(item => item.type === 'inputText' || typeof item.text === 'string').map(item => item.text).join('\n');
    if (!result.success) throw Object.assign(Error(text || '桌面未接受操作'), {notDelivered:result.success === false});
    return JSON.parse(text);
  }

  async read(threadId, includeTurns = true) {
    const value = await this.call('read_thread', {
      threadId, hostId: 'local', includeTurns, turnLimit: 1, itemLimit: 100,
      // Leave room for the wrapper around the gateway's 16,000-character prompts.
      includeOutputs: true, maxOutputCharsPerItem: 20000,
    }, threadId);
    if (value.thread?.id !== threadId || value.thread.kind !== 'codex' || value.thread.hostId !== 'local') throw Error('桌面返回的聊天不匹配');
    this.metadata.set(threadId, { turnId: value.turns?.[0]?.id || this.metadata.get(threadId)?.turnId });
    return value;
  }

  async discoverOwner(threadId) { await this.read(threadId, false); return this.pipePath || 'desktop-native'; }
  async readModelSettings() { return {}; }
  enableThreadControl(threadId) { this.controlThreadIds.add(threadId); }

  // A native read returns the *last* 100 items, not a complete turn. Each
  // itemCursor page is already chronological and belongs before that tail.
  // While a turn streams, only ask for older pages until we reach an item
  // from the previous snapshot. IDs, never message text, identify overlap.
  async expandTurn(threadId, turn, subscription) {
    let cursor = turn.nextItemCursor;
    let items = turn.items || [];
    const seen = new Set();
    const previous = subscription.previous;
    while (cursor) {
      if (previous?.id === turn.id && items[0]?.id) {
        const start = previous.items.findIndex(item => item.id === items[0].id);
        if (start >= 0) {
          items = [...previous.items.slice(0, start), ...items];
          break;
        }
      }
      // Cap replies in case a stale host keeps issuing new, invalid cursors.
      // The persisted projection can still fill an older missing prefix.
      if (seen.size >= 20) break;
      if (seen.has(cursor)) throw Error('桌面会话分页游标重复');
      seen.add(cursor);
      const page = await this.call('read_thread', { threadId, hostId: 'local',
        itemCursor: cursor, itemLimit: 100, includeOutputs: true, maxOutputCharsPerItem: 20000 }, threadId);
      if (this.closed || this.subscriptions.get(threadId) !== subscription) return;
      if (page.threadId !== threadId || page.turnId !== turn.id || !Array.isArray(page.items)) {
        throw Error('桌面会话分页不匹配');
      }
      const newer = new Set(items.map(item => item.id).filter(Boolean));
      items = [...page.items.filter(item => !newer.has(item.id)), ...items];
      cursor = page.nextItemCursor;
    }
    // The cache and wire state never need cursor tokens.
    turn.items = compactItems(items);
    delete turn.nextItemCursor;
    subscription.previous = { id: turn.id, items: turn.items };
  }

  // A phone holds this interest only while it is waiting on the selected
  // conversation. Several viewers share the same timer and in-flight read.
  watchThread(threadId) {
    const sub = this.subscriptions.get(threadId);
    if (!sub || !this.initialized || this.closed) return;
    sub.viewers++;
    if (sub.viewers === 1) this.scheduleRead(threadId, sub);
    let released = false;
    return () => {
      if (released) return;
      released = true;
      if (--sub.viewers === 0) this.scheduleRead(threadId, sub);
    };
  }

  scheduleRead(threadId, sub) {
    if (!this.initialized || this.closed || sub.loading || this.subscriptions.get(threadId) !== sub) return;
    const now = Date.now();
    let delay = sub.active ? this.pollMs : this.idlePollMs;
    if (sub.retryAfterSend) delay = 0;
    else if (sub.sentUntil > now) delay = Math.min(delay, 220);
    else if (sub.viewers && sub.signature !== undefined) {
      delay = Math.min(delay, sub.active ? (now - sub.lastChange < 4000 ? 300 : 600) : 900);
    }
    if (sub.idleKey) {
      // Metadata checks must not postpone a full read, even on leaving the chat.
      delay = Math.min(delay, Math.max(0, sub.lastFull + this.idlePollMs - sub.finished));
    }
    // Reattaching a long poll must not push the next read into the future.
    const remaining = Math.max(0, delay - Math.max(0, now - sub.finished));
    clearTimeout(sub.timer);
    sub.timer = setTimeout(() => { void this.refresh(threadId, true).catch(() => {}); }, remaining);
    sub.timer.unref();
  }

  async refresh(threadId, scheduled = false) {
    const subscription = this.subscriptions.get(threadId);
    if (!subscription) return;
    if (subscription.loading) {
      // A manual refresh or command preflight cannot rely on metadata alone.
      if (!scheduled) subscription.needFull = true;
      return subscription.loading;
    }
    clearTimeout(subscription.timer);
    const afterSend = subscription.retryAfterSend;
    subscription.retryAfterSend = false;
    subscription.needFull = false;
    subscription.loading = (async () => {
      const now = Date.now();
      if (scheduled && !afterSend && subscription.viewers && subscription.idleKey &&
          !(subscription.sentUntil > now) && now - subscription.lastFull < this.idlePollMs) {
        const head = await this.read(threadId, false);
        if (this.closed || this.subscriptions.get(threadId) !== subscription) return;
        if (!subscription.needFull && JSON.stringify(head.thread) === subscription.idleKey) return;
      }
      const value = await this.read(threadId);
      if (this.closed || this.subscriptions.get(threadId) !== subscription) return;
      const previousTurn = subscription.previous?.id;
      if (value.turns?.length) await this.expandTurn(threadId, value.turns[0], subscription);
      else subscription.previous = undefined;
      if (this.closed || this.subscriptions.get(threadId) !== subscription) return;
      const state = {
        id: threadId, cwd: value.thread.cwd, threadRuntimeStatus: value.thread.status,
        desktopTitle: value.thread.title,
        latestModel: value.thread.model, latestReasoningEffort: value.thread.reasoningEffort,
        turns: (value.turns || []).slice().reverse().map(turn => ({
          ...turn, turnId: turn.id, turnStartedAtMs: turn.startedAt == null ? undefined : turn.startedAt * 1000,
          completedAtMs: turn.completedAt == null ? undefined : turn.completedAt * 1000,
        })),
        requests: [value.requests, value.thread.requests, value.turns?.[0]?.requests]
          .find(rows => Array.isArray(rows) && rows.length) || [],
      };
      subscription.active = state.threadRuntimeStatus?.type === 'active' || state.turns.at(-1)?.status === 'inProgress';
      // As soon as a new turn appears, return to the normal viewing cadence.
      // A read started before acknowledgement cannot confirm that write.
      if (!subscription.retryAfterSend && subscription.previous?.id && subscription.previous.id !== previousTurn) {
        subscription.sentUntil = 0;
      }
      subscription.lastFull = Date.now();
      subscription.idleKey = !subscription.active && value.thread.updatedAt != null
        ? JSON.stringify(value.thread) : undefined;
      const signature = JSON.stringify(state);
      if (signature === subscription.signature) return;
      subscription.lastChange = Date.now();
      subscription.signature = signature;
      this.emit('threadState', { conversationId: threadId, change: {
        type: 'snapshot', revision: ++subscription.revision, conversationState: state,
      } });
    })();
    try { await subscription.loading; }
    catch (error) {
      if (this.subscriptions.get(threadId) === subscription) {
        subscription.signature = undefined;
        subscription.idleKey = undefined;
        subscription.sentUntil = 0;
        subscription.active = false;
        this.emit('threadUnavailable', { conversationId: threadId });
      }
      throw error;
    } finally {
      subscription.loading = null;
      subscription.finished = Date.now();
      this.scheduleRead(threadId, subscription);
    }
  }

  async followThread(threadId) {
    if (!this.subscriptions.has(threadId)) this.subscriptions.set(threadId, { revision: 0, viewers: 0 });
    await this.refresh(threadId);
  }

  async loadHistory(threadId) { await this.refresh(threadId); }
  unfollowThread(threadId) {
    clearTimeout(this.subscriptions.get(threadId)?.timer);
    this.subscriptions.delete(threadId);
    this.metadata.delete(threadId);
  }

  async prepareSend(threadId, text, { model, effort, attachments, skill, expectedTurnId, expectIdle } = {}) {
    if (!this.controlThreadIds.has(threadId)) throw Error('Control is not enabled for this thread');
    if (!this.initialized || !this.capabilities.start) throw Error('当前桌面未开放发送，请在电脑处理');
    if (typeof text !== 'string' || (!text.trim() && !attachments?.length && !skill)) throw Error('消息不能为空');
    if (attachments?.length || skill) text = messageInput(text,{attachments,skill}).nativePrompt;
    if (text.length > 16000) throw Error('消息加附件和技能引用超过 16000 字符，请缩短消息后重试');
    const args = { threadId, hostId: 'local', prompt: text };
    if (model !== undefined || effort !== undefined) {
      const limits = this.modelConstraints;
      if (!this.capabilities.model || !limits || typeof model !== 'string' || !model.trim()
        || typeof effort !== 'string' || !effort.trim() || (limits.models && !limits.models.has(model))
        || (limits.efforts && !limits.efforts.has(effort))) throw Error('桌面未提供所选模型或思考强度');
      args.model = model;
      args.thinking = effort;
    }
    // The native tool accepts only a thread ID. Verify the exact destination
    // after uploads and queue waits, as close to dispatch as the host allows.
    if (expectedTurnId !== undefined) {
      const { turns } = await this.read(threadId);
      if (!expectedTurnId || turns?.[0]?.id !== expectedTurnId || turns[0].status !== 'inProgress')
        throw Error('任务已变化，消息未发送，请核对当前任务');
    } else if (expectIdle || model !== undefined) {
      const { thread } = await this.read(threadId, false);
      if (thread.status?.type === 'active') throw Error('聊天已开始处理新任务，消息未发送');
    }
    return args;
  }

  async send(threadId, text, options) {
    let args;
    try { args = await this.prepareSend(threadId, text, options); }
    catch (error) { throw Object.assign(error, { notDelivered:true }); }
    const result = await this.call('send_message_to_thread', args, threadId);
    if (result.threadId !== threadId) throw Error('桌面发送回执未确认，请刷新核对，勿自动重发');
    // A successful write may be acknowledged before the turn becomes visible.
    // Read again even if a pre-write poll is still in flight. Never replay it.
    const sub = this.subscriptions.get(threadId);
    if (sub) {
      sub.sentUntil = Date.now() + 4000;
      if (sub.loading) sub.retryAfterSend = true;
      else void this.refresh(threadId).catch(() => {});
    }
    return result;
  }

  startTurn(threadId, text, options) { return this.send(threadId, text, options); }
  async steerTurn(threadId, text, options = {}) {
    if ('model' in options || 'effort' in options) throw Error('追加指令不能切换模型');
    return this.send(threadId, text, options);
  }
  unsupported() { throw Error('新版桌面暂未开放此接口，请在电脑处理'); }
  interruptTurn() { return this.unsupported(); }
  updateModelSettings() { return this.unsupported(); }
  setQueuedFollowUps() { return this.unsupported(); }
  removeQueuedMessage() { return this.unsupported(); }
  replyCommandApproval() { return this.unsupported(); }
  replyFileApproval() { return this.unsupported(); }
  replyUserInput() { return this.unsupported(); }

  close() {
    this.closed = true;
    this.initialized = false;
    for (const id of this.subscriptions.keys()) this.unfollowThread(id);
    for (const pending of this.pending.values()) { clearTimeout(pending.timer); pending.reject(Error('桌面连接已关闭')); }
    this.pending.clear();
    this.socket?.destroy();
  }
}
