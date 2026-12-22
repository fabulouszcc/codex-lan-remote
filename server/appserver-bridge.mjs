// Desktop bridge backed by the official Codex CLI app-server JSON-RPC.
// Replaces the removed private desktop coordination pipe while keeping the
// same snapshot/command interface consumed by gateway.mjs and the phone app.
import { EventEmitter } from 'node:events';
import { randomUUID } from 'node:crypto';
import { AppServerClient } from './appserver-client.mjs';
import { getTurns, summarizeThread, activeTurn } from './thread-state.mjs';
import { pendingQuestions, validateAnswers } from './user-questions.mjs';

function mapTurn(turn) {
  const started = Number(turn?.startedAt);
  return {
    turnId: turn?.id,
    status: turn?.status || 'inProgress',
    turnStartedAtMs: Number.isFinite(started) && started > 0 ? started * 1000 : undefined,
    durationMs: turn?.durationMs,
    error: turn?.error ?? undefined,
    items: Array.isArray(turn?.items) ? turn.items.map(item => structuredClone(item)) : [],
    params: { input: [] },
  };
}

function runtimeStatus(status) {
  return status && typeof status === 'object' ? status : { type: 'idle' };
}

function stateFromResume(thread, result, entry) {
  const settings = {
    model: result?.model || thread?.model || '',
    effort: result?.reasoningEffort || thread?.reasoningEffort || '',
    serviceTier: result?.serviceTier ?? 'default',
  };
  return {
    id: thread?.id || entry.id,
    cwd: thread?.cwd || entry.cwd || '',
    threadRuntimeStatus: runtimeStatus(thread?.status),
    latestThreadSettings: { ...settings },
    latestModel: settings.model,
    latestReasoningEffort: settings.effort,
    turns: Array.isArray(thread?.turns) ? thread.turns.map(mapTurn) : [],
    requests: [],
  };
}

export class AppServerBridge extends EventEmitter {
  constructor(threads, { clientFactory = options => new AppServerClient(options), codexBinary, historyReader, backgroundHistoryReader = historyReader, allowSelectedChats = false, chatCreator } = {}) {
    super();
    this.entries = new Map((threads || []).map(thread => [thread.id, this.#newEntry(thread, true)]));
    this.historyReader = historyReader;
    this.backgroundHistoryReader = backgroundHistoryReader;
    this.allowSelectedChats = allowSelectedChats;
    this.chatCreator = chatCreator;
    this.codexBinary = codexBinary;
    this.catalogRows = threads || [];
    this.clientFactory = clientFactory;
    this.generation = 0;
    this.closed = false;
  }

  #newEntry(thread, writable) {
    return { ...thread, writable, history: [], state: null, ready: false, historyReady: false, consumed: new Set(), revision: 0 };
  }

  #touch(entry) {
    entry.revision++;
    this.emit('changed');
  }

  async connect() {
    if (this.closed) return;
    const generation = ++this.generation;
    this.client?.close();
    for (const entry of this.entries.values()) entry.ready = false;
    const client = this.clientFactory({ binary: this.codexBinary, clientName: 'codex_lan_bridge', clientVersion: '0.5.0' });
    this.client = client;
    client.on('notification', message => { if (generation === this.generation) this.#onNotification(message); });
    client.on('request', message => { if (generation === this.generation) this.#onServerRequest(message); });
    client.on('disconnected', () => {
      if (generation !== this.generation || this.closed) return;
      for (const entry of this.entries.values()) entry.ready = false;
      this.emit('changed');
      this.scheduleReconnect();
    });
    try {
      await client.connect();
      await Promise.allSettled([...this.entries.values()].filter(entry => entry.writable).map(entry => this.#hydrate(entry, generation)));
    } catch {
      for (const entry of this.entries.values()) entry.ready = false;
      this.emit('changed');
      this.scheduleReconnect();
    }
  }

  scheduleReconnect() {
    if (this.closed || this.reconnectTimer) return;
    this.reconnectTimer = setTimeout(() => { this.reconnectTimer = null; void this.connect(); }, 3000);
    this.reconnectTimer.unref?.();
  }

  async catalog() {
    if (this.historyReader && (!this.catalogAt || Date.now() - this.catalogAt > 15000)) {
      try { this.catalogRows = await this.historyReader.list(); this.catalogAt = Date.now(); } catch { /* Keep known chats available. */ }
    }
    const rows = new Map(this.catalogRows.map(row => [row.id, row]));
    for (const entry of this.entries.values()) {
      if (entry.autoName && rows.get(entry.id)?.name) entry.name = rows.get(entry.id).name;
      rows.set(entry.id, { ...rows.get(entry.id), id: entry.id, name: entry.name });
    }
    return [...rows.values()];
  }

  async usage() {
    return this.historyReader?.usage ? this.historyReader.usage() : { available: false, primary: null, secondary: null, updatedAt: null, stale: true };
  }

  async createThread({ baseThreadId, name }) {
    if (!this.allowSelectedChats || !this.chatCreator) throw Error('请先在电脑允许手机选择和新建会话');
    const base = (await this.catalog()).find(row => row.id === baseThreadId);
    if (!base) throw Error('请先选择一个已有会话作为新会话的项目');
    const cwd = this.entries.get(baseThreadId)?.state?.cwd || this.historyReader?.threadDirectories?.get(baseThreadId);
    if (!cwd) throw Error('当前会话工作目录未就绪，请选择其他项目');
    const title = typeof name === 'string' ? name.trim().slice(0, 80) : '';
    const created = await this.chatCreator.create({ cwd, name: title, model: this.#settingsFor(this.entries.get(baseThreadId)).model || undefined });
    const row = { id: created.id, name: created.name, groupId: base.groupId === 'pinned' ? 'chats' : base.groupId, groupName: base.groupId === 'pinned' ? '其他会话' : base.groupName, groupOrder: base.groupOrder, updatedAt: Date.now() / 1000, cwd };
    this.catalogRows.push(row);
    this.entries.set(created.id, { ...this.#newEntry(row, true), autoName: !title });
    this.catalogAt = 0;
    this.emit('changed');
    try { await this.chatCreator.show(created.id); } catch { /* Keep the created chat; never create a duplicate because opening the window failed. */ }
    await this.openThread(created.id);
    return { id: created.id, name: created.name };
  }

  async history(threadId) {
    const row = (await this.catalog()).find(row => row.id === threadId);
    if (!row || !this.historyReader) throw Error('聊天不在可同步列表中');
    return { ...row, ready: false, writable: false, historyReady: true, historyUpdatedAt: row.updatedAt ?? 0,
      turns: await this.backgroundHistoryReader.turns(threadId, { limit: 10 }), questions: [], approvals: [], activeTurnId: '' };
  }

  async openThread(id) {
    if (this.entries.has(id)) {
      const entry = this.entries.get(id);
      entry.historyReady = false;
      this.entries.delete(id); this.entries.set(id, entry);
      void this.#hydrate(entry, this.generation);
      return;
    }
    const row = (await this.catalog()).find(row => row.id === id);
    if (!row) { const error = Error('聊天已不存在于本机列表中'); error.code = 'THREAD_NOT_FOUND'; throw error; }
    if (this.entries.size >= 24) {
      const idle = [...this.entries.values()].find(entry => !activeTurn(entry.state));
      if (!idle) throw Error('多个聊天正在执行，请稍后再切换');
      this.entries.delete(idle.id);
    }
    const entry = this.#newEntry(row, this.allowSelectedChats);
    this.entries.set(id, entry);
    this.emit('changed');
    if (entry.writable) void this.#hydrate(entry, this.generation);
  }

  async #hydrate(entry, generation) {
    if (this.closed || !this.client?.initialized) return;
    if (entry.loadingGeneration === generation) return;
    entry.loadingGeneration = generation;
    const persisted = async () => {
      if (!this.historyReader || entry.historyReady) return;
      try {
        const history = await this.historyReader.turns(entry.id);
        if (generation !== this.generation) return;
        entry.history = history; entry.historyReady = true;
        this.#touch(entry);
      } catch { entry.historyError = true; }
    };
    const live = async () => {
      try {
        const result = await this.client.request('thread/resume', { threadId: entry.id }, 60000);
        if (generation !== this.generation) return;
        const thread = result?.thread || {};
        entry.cwd = thread.cwd || entry.cwd;
        const previousRequests = entry.state?.requests?.filter(request => false) || [];
        entry.state = stateFromResume(thread, result, entry);
        if (previousRequests.length) entry.state.requests.push(...previousRequests);
        entry.ready = true;
        entry.lastError = '';
        this.#touch(entry);
      } catch (error) {
        entry.ready = false;
        entry.lastError = error?.message || String(error);
        this.#touch(entry);
      }
    };
    try { await Promise.allSettled([persisted(), live()]); }
    finally { if (entry.loadingGeneration === generation) entry.loadingGeneration = null; }
  }

  #entryForThread(threadId) {
    return this.entries.get(threadId);
  }

  #ensureTurn(entry, turnId) {
    const state = entry?.state;
    if (!state || !turnId) return null;
    let turn = state.turns.find(row => row.turnId === turnId);
    if (!turn) {
      turn = { turnId, status: 'inProgress', turnStartedAtMs: Date.now(), items: [], params: { input: [] } };
      state.turns.push(turn);
    }
    return turn;
  }

  #upsertTurn(entry, incoming) {
    if (!entry?.state || !incoming?.id) return;
    const mapped = mapTurn(incoming);
    const existing = entry.state.turns.find(row => row.turnId === mapped.turnId);
    if (existing) {
      if (!mapped.items.length) mapped.items = existing.items;
      if (!mapped.turnStartedAtMs) mapped.turnStartedAtMs = existing.turnStartedAtMs;
      if (mapped.durationMs === undefined) mapped.durationMs = existing.durationMs;
      Object.assign(existing, mapped);
    } else entry.state.turns.push(mapped);
  }

  #upsertItem(entry, turnId, incoming, timestamp) {
    if (!incoming?.id) return;
    const turn = this.#ensureTurn(entry, turnId);
    if (!turn) return;
    const item = structuredClone(incoming);
    if (timestamp && item.type === 'commandExecution' && item.status === 'inProgress') { /* keep as reported */ }
    const index = turn.items.findIndex(row => row.id === item.id);
    if (index >= 0) {
      const previous = turn.items[index];
      // Completed/updated items may omit fields already reported earlier.
      turn.items[index] = { ...previous, ...item };
    } else turn.items.push(item);
  }

  #appendDelta(entry, { turnId, itemId, delta, type, field, placeholder }) {
    const turn = this.#ensureTurn(entry, turnId);
    if (!turn || !itemId) return;
    let item = turn.items.find(row => row.id === itemId);
    if (!item) { item = { ...placeholder, id: itemId }; turn.items.push(item); }
    if (typeof item[field] !== 'string') item[field] = '';
    item[field] += typeof delta === 'string' ? delta : '';
  }

  #onNotification(message) {
    const method = message?.method;
    const params = message?.params || {};
    const entry = this.#entryForThread(params.threadId);
    if (!entry || !entry.state) return;
    switch (method) {
      case 'turn/started': {
        this.#upsertTurn(entry, params.turn);
        if (!entry.state.threadRuntimeStatus || entry.state.threadRuntimeStatus.type === 'idle') entry.state.threadRuntimeStatus = { type: 'active', activeFlags: [] };
        this.#touch(entry);
        break;
      }
      case 'turn/completed': {
        this.#upsertTurn(entry, params.turn);
        const turnId = params.turn?.id;
        if (turnId) entry.state.requests = entry.state.requests.filter(request => request.params?.turnId !== turnId);
        entry.state.threadRuntimeStatus = { type: 'idle' };
        this.#touch(entry);
        break;
      }
      case 'item/started': {
        this.#upsertItem(entry, params.turnId, params.item, params.startedAtMs);
        this.#touch(entry);
        break;
      }
      case 'item/completed': {
        this.#upsertItem(entry, params.turnId, params.item, params.completedAtMs);
        this.#touch(entry);
        break;
      }
      case 'item/agentMessage/delta': {
        this.#appendDelta(entry, { turnId: params.turnId, itemId: params.itemId, delta: params.delta, type: 'agentMessage', field: 'text', placeholder: { type: 'agentMessage', text: '' } });
        this.#touch(entry);
        break;
      }
      case 'item/commandExecution/outputDelta': {
        this.#appendDelta(entry, { turnId: params.turnId, itemId: params.itemId, delta: params.delta, type: 'commandExecution', field: 'aggregatedOutput', placeholder: { type: 'commandExecution', status: 'inProgress', aggregatedOutput: '' } });
        this.#touch(entry);
        break;
      }
      case 'item/reasoning/summaryTextDelta': {
        const turn = this.#ensureTurn(entry, params.turnId);
        if (!turn || !params.itemId) break;
        let item = turn.items.find(row => row.id === params.itemId);
        if (!item) { item = { type: 'reasoning', id: params.itemId, summary: [] }; turn.items.push(item); }
        if (!Array.isArray(item.summary)) item.summary = [];
        if (typeof params.delta === 'string') {
          const last = item.summary.length - 1;
          if (last >= 0 && typeof item.summary[last] === 'string') item.summary[last] += params.delta;
          else item.summary.push(params.delta);
        }
        this.#touch(entry);
        break;
      }
      case 'thread/status/changed': {
        entry.state.threadRuntimeStatus = runtimeStatus(params.status);
        this.#touch(entry);
        break;
      }
      case 'thread/settings/updated': {
        const settings = params.threadSettings || {};
        entry.state.latestThreadSettings = { ...(entry.state.latestThreadSettings || {}), model: settings.model ?? entry.state.latestThreadSettings?.model ?? '', effort: settings.effort ?? entry.state.latestThreadSettings?.effort ?? '', serviceTier: settings.serviceTier ?? entry.state.latestThreadSettings?.serviceTier ?? 'default' };
        entry.state.latestModel = entry.state.latestThreadSettings.model;
        entry.state.latestReasoningEffort = entry.state.latestThreadSettings.effort;
        this.#touch(entry);
        break;
      }
      case 'thread/name/updated': {
        const name = params.name || params.threadName;
        if (name) { entry.name = name; this.#touch(entry); }
        break;
      }
      case 'serverRequest/resolved': {
        const before = entry.state.requests.length;
        entry.state.requests = entry.state.requests.filter(request => request.id !== params.requestId);
        if (entry.state.requests.length !== before) this.#touch(entry);
        break;
      }
      default:
        break;
    }
  }

  #onServerRequest(message) {
    const method = message?.method;
    const params = message?.params || {};
    const entry = this.#entryForThread(params.threadId);
    if (!entry || !entry.state) {
      this.client?.respondError?.(message.id, -32601, 'Thread not controlled');
      return;
    }
    const request = { id: message.id, type: method, method, params: { ...params } };
    if (method === 'item/commandExecution/requestApproval' || method === 'item/fileChange/requestApproval') {
      request.params.availableDecisions = ['accept', 'acceptForSession', 'decline', 'cancel'];
    } else if (method !== 'item/tool/requestUserInput') {
      // Unknown request: keep it visible for diagnostics instead of auto-approving.
      entry.state.requests.push(request);
      this.#touch(entry);
      return;
    }
    entry.state.requests.push(request);
    this.#touch(entry);
  }

  #settingsFor(entry) {
    if (!entry) return { model: '', effort: '', serviceTier: 'default' };
    if (entry.override) return { ...entry.override };
    const state = entry.state;
    return {
      model: state?.latestThreadSettings?.model || state?.latestModel || '',
      effort: state?.latestThreadSettings?.effort || state?.latestReasoningEffort || '',
      serviceTier: state?.latestThreadSettings?.serviceTier ?? 'default',
    };
  }

  #textInput(text) {
    return [{ type: 'text', text, text_elements: [] }];
  }

  async command(threadId, command, serialized = false) {
    if (!serialized && (command.op === 'queue' || command.op === 'queue-remove')) throw Error('当前连接方式暂不支持排队消息');
    const entry = this.entries.get(threadId);
    if (!entry || !entry.ready || !entry.state || !this.client?.initialized) throw new Error('聊天尚未就绪，请等待重新连接');
    if (!entry.writable) throw new Error('此聊天仅允许读取，请在电脑授权后操作');
    const state = entry.state;
    const active = activeTurn(state);
    if (command.op === 'model') {
      const { models } = await this.modelOptions(threadId);
      const model = models.find(row => row.model === command.model);
      if (!model || !model.efforts.includes(command.effort)) throw Error('模型或思考强度不在电脑可用列表中，请刷新后选择');
      if (command.serviceTier !== undefined && command.serviceTier !== 'default' && !(model.serviceTiers || []).some(tier => tier.id === command.serviceTier && tier.id === 'priority')) throw Error('此模型未提供所选速度');
      entry.override = { model: command.model, effort: command.effort, serviceTier: command.serviceTier ?? 'default' };
      entry.state.latestThreadSettings = { model: command.model, effort: command.effort, serviceTier: entry.override.serviceTier };
      entry.state.latestModel = command.model;
      entry.state.latestReasoningEffort = command.effort;
      this.#touch(entry);
    } else if (command.op === 'start') {
      if (active) throw new Error('聊天正在执行，请等待完成或使用追加指令');
      const settings = this.#settingsFor(entry);
      const params = { threadId, input: this.#textInput(command.text), cwd: state.cwd || entry.cwd || undefined };
      if (settings.model) params.model = settings.model;
      if (settings.effort) params.effort = settings.effort;
      if (settings.serviceTier && settings.serviceTier !== 'default') params.serviceTier = settings.serviceTier;
      const result = await this.client.request('turn/start', params, 60000);
      if (result?.turn) { this.#upsertTurn(entry, result.turn); this.#touch(entry); }
    } else if (command.op === 'steer') {
      if (!active) throw new Error('没有正在执行的任务');
      await this.client.request('turn/steer', { threadId, expectedTurnId: active.turnId, input: this.#textInput(command.text) }, 30000);
    } else if (command.op === 'interrupt') {
      if (!active || command.turnId !== active.turnId) throw new Error('任务已变化，请刷新后重试');
      await this.client.request('turn/interrupt', { threadId, turnId: active.turnId }, 30000);
    } else if (command.op === 'answer') {
      const request = pendingQuestions(state).find(q => q.id === command.requestId && q.turnId === command.turnId);
      if (!request) throw Error('问题已处理或任务已变化，请刷新');
      const answers = validateAnswers(request, command.answers);
      const key = JSON.stringify(['question', request.turnId, request.id]);
      if (entry.consumed.has(key)) throw Error('回答已提交，请等待电脑确认');
      entry.consumed.add(key);
      if (entry.consumed.size > 1000) entry.consumed.delete(entry.consumed.values().next().value);
      this.client.respond(request.id, { answers });
      state.requests = state.requests.filter(row => row.id !== request.id);
      this.#touch(entry);
    } else if (command.op === 'approve') {
      if (command.turnId && command.turnId !== active?.turnId) throw new Error('审批轮次已变化，请刷新后操作');
      const request = state.requests?.find(value => (value.id ?? value.requestId) === command.requestId);
      if (!request) throw new Error('审批已失效');
      const key = JSON.stringify([request.params?.turnId, command.requestId]);
      if (entry.consumed.has(key)) throw new Error('审批已提交，请等待桌面确认');
      const available = request.params?.availableDecisions || ['accept', 'cancel'];
      if (!['accept', 'decline', 'cancel'].includes(command.decision) || !available.includes(command.decision)) throw new Error('不支持该审批选项');
      const type = String(request.type || request.method || '');
      if (!/command/i.test(type) && !/file/i.test(type)) throw new Error('此请求需在电脑处理');
      entry.consumed.add(key);
      if (entry.consumed.size > 1000) entry.consumed.delete(entry.consumed.values().next().value);
      this.client.respond(request.id, { decision: command.decision });
      state.requests = state.requests.filter(row => row.id !== request.id);
      this.#touch(entry);
    } else throw new Error('不支持的操作');
    return { accepted: true };
  }

  async modelOptions(threadId) {
    const entry = this.entries.get(threadId);
    if (!entry?.ready) throw Error('桌面聊天尚未就绪');
    if (!this.modelCatalog || Date.now() - this.modelCatalogAt > 60000) {
      if (!this.historyReader?.models) throw Error('当前桌面版本不支持模型列表');
      this.modelCatalog = await this.historyReader.models();
      this.modelCatalogAt = Date.now();
    }
    const settings = this.#settingsFor(entry);
    return { models: this.modelCatalog, current: { model: settings.model || '', effort: settings.effort || '', serviceTier: settings.serviceTier ?? 'default' } };
  }

  fileRoot(threadId) { return this.entries.get(threadId)?.state?.cwd || this.entries.get(threadId)?.cwd; }

  snapshot() {
    return [...this.entries.values()].map(entry => {
      const state = entry.state;
      const liveTurn = entry.ready ? activeTurn(state) : null;
      const summary = summarizeThread(state);
      const settings = this.#settingsFor(entry);
      const turns = new Map((entry.history || []).map(turn => [turn.id, turn]));
      for (const turn of summary.turns) {
        const previous = turns.get(turn.id);
        turns.delete(turn.id);
        turns.set(turn.id, { ...turn, input: turn.input || previous?.input,
          agentMessages: turn.agentMessages?.length ? turn.agentMessages : previous?.agentMessages || [],
          timeline: turn.timeline?.length ? turn.timeline : previous?.timeline || [],
          toolResults: turn.toolResults?.length ? turn.toolResults : previous?.toolResults || [] });
      }
      return {
        id: entry.id, name: entry.name || '桌面聊天', ready: entry.ready,
        queueSupported: false,
        queuedMessages: [],
        model: settings.model, reasoningEffort: settings.effort, serviceTier: settings.serviceTier ?? 'default',
        activity: entry.ready ? summary.activity : undefined,
        writable: !!entry.writable, historyReady: !!entry.historyReady,
        activeTurnId: liveTurn?.turnId ?? '',
        revision: entry.revision,
        runtimeStatus: summary.runtimeStatus || 'unavailable',
        turns: [...turns.values()].slice(-50),
        questions: entry.ready ? pendingQuestions(state).map(q => ({ ...q, submitting: entry.consumed.has(JSON.stringify(['question', q.turnId, q.id])) })) : [],
        approvals: (liveTurn ? state?.requests || [] : []).flatMap(request => {
          const type = String(request.type || request.method || '');
          const kind = /command/i.test(type) ? 'command' : /file/i.test(type) ? 'file' : null;
          if (!kind) return [];
          const id = request.id ?? request.requestId;
          const params = request.params || {};
          if (params.turnId && params.turnId !== liveTurn.turnId) return [];
          if (params.itemId && !(liveTurn.items || []).some(item => item.id === params.itemId)) return [];
          const items = getTurns(state).flatMap(turn => turn.items || []);
          const item = items.find(item => item.id === params.itemId);
          return [{ id, kind, turnId: getTurns(state).at(-1)?.turnId,
            decisions: (params.availableDecisions || ['accept', 'cancel']).filter(value => ['accept', 'decline', 'cancel'].includes(value)),
            command: params.command ?? item?.command ?? null, cwd: params.cwd ?? null,
            reason: params.reason ?? null, changes: kind === 'file' ? (item?.changes || []) : [],
            submitting: entry.consumed.has(JSON.stringify([getTurns(state).at(-1)?.turnId, id])) }];
        }),
      };
    });
  }

  close() {
    this.closed = true; ++this.generation;
    clearTimeout(this.reconnectTimer);
    this.client?.close();
    this.historyReader?.close();
    if (this.backgroundHistoryReader !== this.historyReader) this.backgroundHistoryReader?.close();
  }
}