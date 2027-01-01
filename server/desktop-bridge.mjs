import { EventEmitter } from 'node:events';
import { DesktopClient } from './desktop-client.mjs';
import { DesktopActivities, applyActivitySections } from './desktop-activities.mjs';
import { DesktopPredictions, predictionGuard } from './desktop-predictions.mjs';
import { ThreadState, getTurns, summarizeThread, activeTurn } from './thread-state.mjs';
import { turnInput, TURN_DETAIL_LIMIT } from './turn-timeline.mjs';
import { mergeQueuedMessages } from './history-reader.mjs';
import { pendingQuestions, pendingAttention, liveRequests, validateAnswers } from './user-questions.mjs';
import { randomUUID } from 'node:crypto';
import { DEFAULT_CHAT_TITLE } from './auto-title.mjs';
import { checkAnswerEcho, clearAnswerEcho, dismissMacForm, submitMacForm, trackAnswerEcho } from './answered-form.mjs';
import { commandList, installedSkills, messageInput } from './mobile-skills.mjs';

const noControls = Object.freeze({ start: false, steer: false, interrupt: false, queue: false, model: false, approvals: false, answer: false, compact: false, attachments: false, skills: false, queueAttachments: false, queueSkills: false });

// A failed read may be shared with another operation. Mark this request only.
function beforeDelivery(error) {
  return Object.assign(new Error(error.message, { cause:error }), { notDelivered:true, status:error.status });
}

// Native read_thread omits question/delivery metadata, attachment paths and
// message timestamps that thread/turns/list supplies. Keep those fields only
// for the same immutable item, while the live snapshot owns text and status.
function mergeTurn(previous, turn, native) {
  const result = { ...turn, input: turn.input || previous?.input,
    agentMessages: turn.agentMessages?.length ? turn.agentMessages : previous?.agentMessages || [],
    timeline: turn.timeline?.length ? turn.timeline : previous?.timeline || [],
    toolResults: turn.toolResults?.length ? turn.toolResults : previous?.toolResults || [] };
  if (!native || !previous?.timeline?.length || !turn.timeline?.length) return result;
  const byId = new Map(previous.timeline.map(row => [row.id, row]));
  // A native window may start halfway through a turn and renumber its
  // agents from one. Match shared events before assigning any new numbers.
  const nativeAgents = new Map();
  let lastAgent = 0;
  for (const row of previous.timeline) if (row.agentIndex) lastAgent = Math.max(lastAgent, row.agentIndex);
  for (const row of turn.timeline) {
    const stored = byId.get(row.id);
    if (row.agentIndex && stored?.agentIndex && row.toolType === 'subAgentActivity' && row.toolType === stored.toolType)
      nativeAgents.set(row.agentIndex, stored.agentIndex);
  }
  const rows = turn.timeline.map(row => {
    if (row.toolType === 'subAgentActivity' && row.agentIndex) {
      if (!nativeAgents.has(row.agentIndex)) nativeAgents.set(row.agentIndex, ++lastAgent);
      row = { ...row, agentIndex: nativeAgents.get(row.agentIndex) };
    }
    const stored = byId.get(row.id);
    if (!stored || stored.type !== row.type) return row;
    if (row.type === 'message' && stored.questions?.length && !row.questions?.length)
      row = { ...row, questions:stored.questions, delivery:stored.delivery };
    if (stored.text !== row.text) return row;
    if (row.type === 'tool') {
      if (stored.toolType !== row.toolType) return row;
      if (row.toolType === 'imageView' || row.toolType === 'imageGeneration') {
        // read_thread omits the event time, and may omit a generated
        // image's savedPath. The persisted item is authoritative only for
        // the same tool event. Never carry its file over a changed path.
        const previous = stored.files?.[0], current = row.files?.[0];
        if (previous && ((previous.observedAtMs && previous.path === current?.path)
          || (row.imagePathOmitted && row.status === 'completed'))) {
          row = {...row, files:stored.files};
        }
      }
      const useAction = row.toolType === 'commandExecution' && !row.action && stored.action;
      return { ...row, ...(useAction ? { action: stored.action, title: stored.title } : {}),
        ...(stored.actionLabel && !row.actionLabel && (useAction || row.action === stored.action)
          ? { actionLabel: stored.actionLabel } : {}),
        ...(row.toolType === 'subAgentActivity' && !row.agentIndex && stored.agentIndex
          ? { agentIndex: stored.agentIndex } : {}),
        actionCount: useAction ? stored.actionCount : row.actionCount ?? stored.actionCount,
        activityGroup: row.activityGroup ?? stored.activityGroup,
        activityLabel: row.activityLabel ?? stored.activityLabel };
    }
    return { ...stored, ...row, files: row.files?.length ? row.files : stored.files || [] };
  });
  // Older hosts can omit the continuation cursor. If the current window
  // starts at a known item, keep the exact prefix, never a stale suffix.
  const start = previous.timeline.findIndex(row => row.id && row.id === rows[0].id);
  if (start > 0) {
    const current = new Set(rows.map(row => row.id));
    const prefix = previous.timeline.slice(0, start).filter(row => !current.has(row.id));
    // Each original projection has its own 24k tool detail budget. Do not
    // double it when joining two windows.
    let remaining = TURN_DETAIL_LIMIT;
    result.timeline = [...prefix, ...rows].map(row => {
      if (row.type !== 'tool') return row;
      const size = (row.input?.length || 0) + (row.output?.length || 0)
        + (row.files || []).reduce((n, file) => n + (file.diff?.length || 0), 0);
      remaining -= size;
      if (remaining >= 0) return row;
      return { ...row, input: '', output: '', truncated: true,
        ...(row.files ? { files: row.files.map(({diff, ...file}) => file) } : {}) };
    });
    result.input = turnInput(turn, result.timeline) || result.input;
    result.agentMessages = result.timeline.filter(row => row.type === 'message').map(row => row.text);
  } else result.timeline = rows;
  return result;
}

// A live read identifies the turn and item. Persisted history can add
// structured question fields, never a new control or an active turn.
function questionTurn(entry) {
  const turnId = activeTurn(entry.store.state)?.turnId;
  if (!entry.native || !turnId) return;
  return entry.questionMetadata?.id === turnId ? entry.questionMetadata
    : entry.history.find(turn => turn.id === turnId);
}

function queuedText(message) {
  const text = message.prompt || message.text || message.context?.prompt;
  if (typeof text === 'string' && text) return text.slice(0,16000);
  return ['fileAttachments','imageAttachments'].flatMap(field => {
    const rows = message.context?.[field];
    return Array.isArray(rows) ? rows.map(row => row?.label || row?.filename || '附件') : [];
  }).join('、').slice(0,16000);
}

function restoreQuestions(entry, turn) {
  if (!entry.native || entry.questionMetadata?.id !== turn.id) return turn;
  const stored = new Map(entry.questionMetadata.timeline.map(row => [row.id,row]));
  return { ...turn, timeline:turn.timeline.map(row => {
    const match = row.type === 'message' && stored.get(row.id);
    return match && !row.questions?.length ? {...row, questions:match.questions, delivery:match.delivery} : row;
  }) };
}

function rememberQuestions(entry, turn) {
  const active = activeTurn(entry.store.state);
  if (!entry.native || !active || !turn || turn.id !== active.turnId) return;
  const ids = new Set(active.items?.filter(row => row.type === 'agentMessage').map(row => row.id));
  const rows = turn.timeline?.filter(row => row.type === 'message' && row.delivery === 'async'
    && row.questions?.length && row.id && ids.has(row.id));
  if (!rows?.length) return;
  const existing = entry.questionMetadata?.id === turn.id ? entry.questionMetadata.timeline : [];
  const byId = new Map([...existing,...rows].map(row => [row.id,row]));
  const timeline = [...byId.values()].map(({id,type,delivery,questions})=>({id,type,delivery,questions}));
  if (JSON.stringify(existing) !== JSON.stringify(timeline)) entry.questionMetadata = {id:turn.id, timeline};
}

function catalogUnavailable() {
  return Object.assign(Error('暂时无法读取电脑会话列表，请稍后重试'), { status: 503 });
}

export class DesktopBridge extends EventEmitter {
  constructor(threads, options = {}) {
    super();
    const { clientFactory = opts => new DesktopClient(opts), historyReader, backgroundHistoryReader = historyReader, chatCreator } = options;
    // In "all chats" mode older installations may retain a previous
    // selection. It can seed a subscription, but does not pin the chat.
    const configured = options.allowSelectedChats !== true || !historyReader?.list;
    this.entries = new Map(threads.map(thread => [thread.id, { ...thread, configured, writable: true, history: [], store: new ThreadState(), ready: false, consumed: new Set() }]));
    this.historyReader = historyReader;
    this.backgroundHistoryReader=backgroundHistoryReader;
    this.allowSelectedChats = options.allowSelectedChats === true;
    // Both gateway entry points explicitly pass this setting. Older library
    // callers that omit it retain their read-only catalog for unselected chats.
    this.restrictedCatalog = Object.hasOwn(options, 'allowSelectedChats') && !this.allowSelectedChats;
    this.chatCreator=chatCreator;
    this.catalogRows = [...threads];
    this.catalogRevision = 0;
    this.clientFactory = clientFactory;
    this.activities = process.platform === 'darwin' ? new DesktopActivities() : null;
    this.predictions = new DesktopPredictions(options.predictions);
    this.on('changed', () => this.predictions.invalidate());
    this.dismissForm = options.dismissForm ?? (process.platform === 'darwin' ? dismissMacForm : null);
    this.submitForm = options.submitForm ?? (process.platform === 'darwin' ? submitMacForm : null);
    this.generation = 0;
    this.closed = false;
    this.refreshTimer = setInterval(() => {
      if (this.closed) return;
      for (const entry of this.entries.values()) {
        if (this.client?.initialized && !entry.ready) void this.hydrate(entry, this.generation);
        else if (entry.historyError) void this.loadPersisted(entry, true);
      }
    }, 10000);
    this.refreshTimer.unref();
    this.queueTimer = setInterval(() => {
      for (const entry of this.entries.values()) void this.refreshQueue(entry);
    }, 5000);
    this.queueTimer.unref();
  }
  async connect() {
    if (this.closed) return;
    clearTimeout(this.reconnectTimer);
    this.reconnectTimer = null;
    const generation = ++this.generation;
    this.predictions.clear();
    this.client?.close();
    for (const entry of this.entries.values()) {
      entry.ready = false;
      entry.nativeQueue = undefined;
      clearTimeout(entry.questionTimer);
      entry.questionLookup = null;
      entry.questionMetadata = null;
      clearAnswerEcho(entry);
      entry.modelSettings = undefined;
    }
    const client = this.clientFactory({ controlThreadIds: [...this.entries.values()].filter(entry => entry.writable).map(entry => entry.id), timeoutMs: 30000 });
    this.client = client;
    client.on('threadUnavailable', ({ conversationId }) => {
      if (generation !== this.generation || this.closed) return;
      const entry = this.entries.get(conversationId);
      if (entry) {
        entry.ready = false;
        entry.questionLookup = null;
        clearTimeout(entry.questionTimer);
        this.emit('changed');
      }
    });
    client.on('queuedMessages', ({conversationId, messages}) => {
      if (generation !== this.generation || !Array.isArray(messages)) return;
      const entry = this.entries.get(conversationId);
      if (!entry) return;
      this.updateLocalQueue(entry, messages);
      this.emit('changed');
    });
    client.on('threadState', ({ conversationId, change }) => {
      if (generation !== this.generation) return;
      const entry = this.entries.get(conversationId);
      if (!entry) return;
      try {
        const previous = entry.store.state;
        entry.store.apply(change);
        entry.ready = true;
        entry.native = client.connectionMode === 'native';
        if (entry.native) {
          // read_thread only returns the newest turn. Preserve projected
          // messages while the history reader catches up, never old controls.
          const last = getTurns(previous).at(-1);
          const current = getTurns(entry.store.state).at(-1);
          if (last && last.turnId !== current?.turnId) {
            entry.recent ??= new Map();
            const projected = summarizeThread(previous).turns.at(-1);
            entry.recent.set(last.turnId, restoreQuestions(entry, projected));
            if (entry.recent.size > 50) entry.recent.delete(entry.recent.keys().next().value);
            void this.loadPersisted(entry, true);
          } else if (last && current) {
            // Refresh persisted message metadata on a question/final answer
            // and at completion, never for every streamed text fragment.
            const lastAnswer = turn => turn.items?.findLast(item => item.type === 'agentMessage' && item.phase === 'final_answer')?.id;
            if (current.status !== last.status || lastAnswer(current) !== lastAnswer(last)) void this.loadPersisted(entry, true);
          }
          if (current?.turnId !== entry.questionMetadata?.id) entry.questionMetadata = null;
          if (!entry.questionMetadata && current) rememberQuestions(entry, entry.history.find(turn => turn.id === current.turnId));
          this.scheduleQuestionLookup(entry, generation);
          checkAnswerEcho(entry,getTurns(entry.store.state).at(-1),this.dismissForm);
        } else entry.recent?.clear();
        if (entry.autoTitle && getTurns(entry.store.state).some(turn=>turn.status==='completed'))
          this.scheduleTitle(entry);
        this.emit('changed');
      }
      catch { this.repairEntry(entry, generation); }
    });
    client.on('disconnected', () => {
      if (generation !== this.generation || this.closed) return;
      for (const entry of this.entries.values()) entry.ready = false;
      this.emit('changed'); this.scheduleReconnect();
    });
    client.on('protocolMismatch', ({ conversationId } = {}) => {
      if(generation!==this.generation||this.closed)return;
      const entry=this.entries.get(conversationId);
      if(entry)this.repairEntry(entry,generation);
    });
    // Disk history can be available even if no live desktop is running.
    const history = Promise.allSettled([...this.entries.values()].map(entry => this.loadPersisted(entry)));
    try {
      await client.connect();
      if (this.closed || generation !== this.generation) return;
      await Promise.allSettled([...this.entries.values()].map(entry => this.hydrate(entry, generation)));
    } catch {
      if (!this.closed && generation === this.generation) {
        this.emit('changed');
        this.scheduleReconnect();
      }
    }
    await history;
  }
  scheduleTitle(entry) {
    const job = entry.autoTitle;
    if (!job || job.running || job.timer) return;
    const current = () => !this.closed && this.entries.get(entry.id) === entry && entry.autoTitle === job &&
      entry.writable && entry.name === DEFAULT_CHAT_TITLE;
    if (!current()) return;
    job.running = true;
    job.attempts++;
    Promise.resolve().then(()=>this.chatCreator.nameFirstTurn(entry.id,current)).then(name=>{
      if (!current()) return;
      delete entry.autoTitle;
      if (!name) return;
      entry.name = name;
      this.catalogRevision++;
      this.catalogRows = this.catalogRows.map(row=>row.id===entry.id ? {...row,name} : row);
      this.catalogAt = 0;
      this.emit('changed');
    }).catch(()=>{
      // History can trail a completion event. Every attempt re-reads the
      // original name, so a lost write receipt cannot cause a blind retry.
      if (!current()) return;
      if (job.attempts >= 3) { delete entry.autoTitle; return; }
      job.running = false;
      job.timer = setTimeout(()=>{
        job.timer = null;
        if (current()) this.scheduleTitle(entry);
      },job.attempts === 1 ? 1000 : 5000);
      job.timer.unref();
    });
  }
  // Subscriptions can outlive a desktop listing. Keep the live subscription
  // intact, but do not let an old idle snapshot resurrect a removed chat.
  listed(entry) {
    return !this.catalogIds || this.catalogIds.has(entry.id) || entry.configured || entry.awaitingListing ||
      (entry.ready && (activeTurn(entry.store.state) || entry.store.state?.threadRuntimeStatus?.type === 'active'));
  }
  async refreshCatalog() {
    const revision = this.catalogRevision;
    try {
      const rows = await this.historyReader.list();
      if (revision !== this.catalogRevision) return;
      if (!Array.isArray(rows) || rows.some(row => !row?.id)) throw catalogUnavailable();
      this.catalogRows = rows;
      this.catalogIds = new Set(rows.map(row => row.id));
      this.catalogAt = Date.now();
      this.catalogFailed = false;
      for (const entry of this.entries.values()) {
        if (this.catalogIds.has(entry.id)) delete entry.awaitingListing;
      }
    } catch {
      // An initial failure must never look like a successful empty list.
      this.catalogFailed = true;
      if (!this.catalogIds) throw catalogUnavailable();
    }
  }
  async catalog() {
    if (this.restrictedCatalog) {
      // Keep the explicit list local to this bridge. Do not fetch unrelated
      // titles, previews, project labels or sidebar state for a paired phone.
      return [...this.entries.values()].map(({ id, name }) => ({ id, name: name || '桌面聊天' }));
    }
    if (this.historyReader?.list && (!this.catalogAt || Date.now() - this.catalogAt > 15000)) {
      this.catalogLoading ??= this.refreshCatalog().finally(() => { this.catalogLoading = null; });
      await this.catalogLoading;
    }
    const rows = new Map(this.catalogRows.map(row => [row.id, row]));
    for (const entry of this.entries.values()) {
      if (!this.listed(entry)) continue;
      const name = rows.get(entry.id)?.name;
      if (name && (!entry.configured || !entry.name)) {
        entry.name = name;
        if (entry.autoTitle && name !== DEFAULT_CHAT_TITLE) {
          clearTimeout(entry.autoTitle.timer);
          delete entry.autoTitle;
        }
      }
      rows.set(entry.id, { ...rows.get(entry.id), id: entry.id, name: entry.name });
    }
    return [...rows.values()];
  }
  async usage() {
    return this.historyReader?.usage ? this.historyReader.usage() : {available:false,primary:null,secondary:null,updatedAt:null,stale:true};
  }
  async createThread({baseThreadId,name}){
    if(!this.allowSelectedChats||!this.chatCreator)throw Error('请先在电脑允许手机选择和新建会话');
    const base=(await this.catalog()).find(row=>row.id===baseThreadId);if(!base)throw Error('请先选择一个已有会话作为新会话的项目');
    const cwd=this.entries.get(baseThreadId)?.store.state?.cwd||this.historyReader?.threadDirectories?.get(baseThreadId);if(!cwd)throw Error('当前会话工作目录未就绪，请选择其他项目');
    const title=typeof name==='string'?name.trim().slice(0,80):'';
    const created=await this.chatCreator.create({cwd,name:title,model:this.entries.get(baseThreadId)?.store.state?.latestModel});
    const row={id:created.id,name:created.name,groupId:base.groupId==='pinned'?'chats':base.groupId,groupName:base.groupId==='pinned'?'其他会话':base.groupName,groupOrder:base.groupOrder,updatedAt:Date.now()/1000};
    // Only the creation event grants permission to replace this placeholder.
    // An existing desktop chat with the same name is never eligible.
    const autoTitle = !title && row.name === DEFAULT_CHAT_TITLE && this.chatCreator.nameFirstTurn
      ? {attempts:0} : undefined;
    this.catalogRevision++;
    this.catalogRows.push(row);
    this.entries.set(created.id,{...row,awaitingListing:true,autoTitle,writable:true,history:[],store:new ThreadState(),ready:false,consumed:new Set()});
    this.client?.enableThreadControl(created.id);this.catalogAt=0;this.emit('changed');
    try{await this.chatCreator.show(created.id);}catch{/* Keep the created chat; never create a duplicate because opening the window failed. */}
    await this.openThread(created.id);return {id:created.id,name:created.name};
  }
  async history(threadId) {
    const row=(await this.catalog()).find(row=>row.id===threadId);
    if(!row || !this.historyReader)throw Error('聊天不在可同步列表中');
    // Background history reads never acquire desktop writer ownership or load media.
    return {...row,ready:false,writable:false,historyReady:true,historyUpdatedAt:row.updatedAt??0,
      capabilities:noControls,connectionMode:'offline',connectionNotice:'仅显示历史记录',queueSupported:false,
      turns:await this.backgroundHistoryReader.turns(threadId,{limit:10}),questions:[],approvals:[],attentionRequests:[],
      queueReadable:false,queuedMessages:[],activeTurnId:''};
  }
  watchThread(id) {
    const entry = this.entries.get(id);
    if (!this.closed && entry && this.listed(entry)) return this.client?.watchThread?.(id);
  }
  async openThread(id) {
    const existing = this.entries.get(id);
    // Explicitly configured chats and newly created chats work even before
    // the history reader is available. Recheck ordinary subscriptions.
    const row = existing?.configured || existing?.awaitingListing ? existing
      : (await this.catalog()).find(row => row.id === id);
    if (!row) {
      if (this.catalogFailed) throw catalogUnavailable();
      throw Object.assign(Error('聊天不在可同步列表中'), { code: 'THREAD_NOT_FOUND' });
    }
    if (this.entries.has(id)) {
      const entry = this.entries.get(id); entry.historyReady = false;
      this.entries.delete(id);this.entries.set(id,entry);
      void this.hydrate(entry, this.generation); return;
    }
    if (this.entries.size >= 24) {
      const idle=[...this.entries.values()].find(entry=>!activeTurn(entry.store.state)&&!entry.loadingGeneration);
      if(!idle)throw Error('多个聊天正在加载，请稍后再切换');
      clearAnswerEcho(idle);
      this.client?.unfollowThread?.(idle.id);this.entries.delete(idle.id);clearTimeout(idle.repairTimer);clearTimeout(idle.questionTimer);clearTimeout(idle.autoTitle?.timer);
    }
    const entry = { ...row, writable: this.allowSelectedChats, history: [], store: new ThreadState(), ready: false, consumed: new Set() };
    this.entries.set(id, entry);
    if (entry.writable) this.client?.enableThreadControl(id);
    this.emit('changed');
    void this.hydrate(entry, this.generation);
  }
  async loadPersisted(entry, refresh = false) {
    if (this.closed || !this.historyReader || this.entries.get(entry.id) !== entry) return;
    if (entry.historyLoad) {
      if (refresh) entry.refreshAfterLoad = true;
      return entry.historyLoad;
    }
    if (!refresh && entry.historyReady && !entry.historyError) return;
    // History is tied to the entry, independent of desktop reconnections.
    entry.historyLoad = (async () => {
      try {
        const history = await this.historyReader.turns(entry.id);
        if (this.closed || this.entries.get(entry.id) !== entry) return;
        entry.history = history;
        if (entry.autoTitle && history.some(turn=>turn.status==='completed')) this.scheduleTitle(entry);
        if (entry.native) rememberQuestions(entry, history.find(turn => turn.id === activeTurn(entry.store.state)?.turnId));
        entry.historyReady = true;
        entry.historyError = false;
        for (const turn of history) {
          if (turn.status !== 'inProgress') entry.recent?.delete(turn.id);
        }
        this.emit('changed');
      } catch { entry.historyError = true; }
    })();
    try { await entry.historyLoad; }
    finally {
      entry.historyLoad = null;
      if (entry.refreshAfterLoad) {
        entry.refreshAfterLoad = false;
        void this.loadPersisted(entry, true);
      }
    }
  }
  scheduleQuestionLookup(entry, generation) {
    const turn = activeTurn(entry.store.state);
    const agent = turn?.items?.findLast(item => item.type === 'agentMessage' && item.id);
    const previous = entry.questionLookup;
    if (!this.historyReader?.turns || !agent || agent.questions?.length) {
      clearTimeout(entry.questionTimer);
      entry.questionLookup = null;
      return;
    }
    const waiting = !!entry.store.state.threadRuntimeStatus?.activeFlags?.includes('waitingOnUserInput');
    if (previous?.turnId === turn.turnId && previous.id === agent.id && previous.waiting === waiting
        && previous.phase === agent.phase && previous.text === agent.text) return;
    clearTimeout(entry.questionTimer);
    const lookup = entry.questionLookup = {turnId:turn.turnId, id:agent.id, waiting, phase:agent.phase, text:agent.text};
    // Do not reload the whole conversation as the text streams. Allow for a
    // lag between the live notification and the app-server commit.
    const current = () => !this.closed && generation === this.generation && entry.ready
      && this.entries.get(entry.id) === entry && entry.questionLookup === lookup
      && activeTurn(entry.store.state)?.turnId === lookup.turnId;
    const schedule = attempt => {
      entry.questionTimer = setTimeout(async () => {
        if (!current()) return;
        const known = questionTurn(entry)?.timeline?.find(row => row.id === lookup.id && row.questions?.length);
        if (known) return;
        try {
          const [stored] = await this.historyReader.turns(entry.id, {limit:1});
          if (!current()) return;
          if (stored?.id === lookup.turnId) {
            const previous = entry.questionMetadata;
            rememberQuestions(entry, stored);
            if (previous !== entry.questionMetadata) this.emit('changed');
            const match = stored.timeline?.find(row => row.type === 'message' && row.id === lookup.id);
            if (match?.questions?.length || (match && !waiting && attempt > 0)) return;
          }
        } catch { /* A failed metadata read does not disconnect a healthy desktop. */ }
        if (current() && attempt < 3) schedule(attempt + 1);
      }, [180, 900, 2200, 5000][attempt]);
      entry.questionTimer.unref();
    };
    schedule(0);
  }
  updateLocalQueue(entry, messages) {
    entry.nativeQueue = mergeQueuedMessages((entry.nativeQueue || []).filter(row => row.serverQueue), messages);
    entry.queueEpoch = (entry.queueEpoch || 0) + 1;
  }
  async refreshQueue(entry, generation = this.generation) {
    if (this.closed || generation !== this.generation || !entry.ready || !this.client?.initialized ||
        !this.historyReader?.queuedMessages || entry.queueOperation || entry.queueLoading === generation) return;
    const epoch = entry.queueEpoch;
    entry.queueLoading = generation;
    try {
      const rows = await this.historyReader.queuedMessages(entry.id);
      if (generation !== this.generation || !entry.ready || this.entries.get(entry.id) !== entry ||
          entry.queueOperation || entry.queueEpoch !== epoch || !Array.isArray(rows)) return;
      if (JSON.stringify(entry.nativeQueue) === JSON.stringify(rows)) return;
      entry.nativeQueue = rows;
      this.emit('changed');
    } catch { /* Preserve the last confirmed queue until the next successful read. */ }
    finally { if (entry.queueLoading === generation) delete entry.queueLoading; }
  }
  async hydrate(entry, generation) {
    if (this.closed || generation !== this.generation || entry.loadingGeneration === generation) return;
    if (!this.client?.initialized) return this.loadPersisted(entry);
    entry.loadingGeneration = generation;
    entry.repairPending = false;
    const nativeRepair = entry.resubscribe && this.client.connectionMode === 'native';
    const live = async () => {
      try {
        const client = this.client;
        if (client.connectionMode === 'native') {
          // A rejected snapshot still has a cached signature in the native
          // subscription. Recreate only this subscription to get a fresh copy.
          if (nativeRepair) {
            client.unfollowThread?.(entry.id);
            entry.resubscribe = false;
          }
          // The first poll validates the returned host and thread.
          await client.followThread(entry.id);
          await this.refreshQueue(entry,generation);
          return;
        }
        const owner = await client.discoverOwner(entry.id);
        if (generation !== this.generation) return;
        entry.owner = owner;
        if(entry.resubscribe){client.unfollowThread?.(entry.id);entry.resubscribe=false;}
        await client.followThread(entry.id, owner);
        const [history]=await Promise.allSettled([
          client.loadHistory(entry.id, owner),
          this.refreshQueue(entry,generation),
          client.readModelSettings ? client.readModelSettings(entry.id,owner).then(value=>{if(generation===this.generation)entry.modelSettings=value;}) : Promise.resolve(),
        ]);
        if (generation === this.generation) { if(history.status==='fulfilled')entry.historyReady = true; this.emit('changed'); }
      } catch { /* Stored history remains viewable without a live desktop owner. */ }
    };
    try { await Promise.allSettled([this.loadPersisted(entry), live()]); }
    finally {
      if(entry.loadingGeneration===generation)entry.loadingGeneration=null;
      // If the replacement native snapshot also fails, let the regular refresh
      // retry instead of resubscribing to the same invalid data every 250 ms.
      if (entry.repairPending && !nativeRepair && !this.closed && generation === this.generation) {
        entry.repairTimer = setTimeout(() => void this.hydrate(entry, generation), 250);
        entry.repairTimer.unref();
      }
    }
  }
  repairEntry(entry,generation){
    entry.ready=false;entry.resubscribe=true;entry.repairPending=true;this.emit('changed');
    if(entry.loadingGeneration!==generation)void this.hydrate(entry,generation);
  }
  scheduleReconnect() {
    if (this.closed || this.reconnectTimer) return;
    this.reconnectTimer = setTimeout(() => { this.reconnectTimer = null; void this.connect(); }, 3000);
    this.reconnectTimer.unref();
  }
  fileRoot(threadId) { return this.entries.get(threadId)?.store.state?.cwd; }
  controlsFor(entry, questions) {
    if (!entry.ready || !entry.writable || !this.client?.initialized || !this.listed(entry)) return noControls;
    const supported = this.client.capabilities;
    const has = key => supported ? supported[key] === true : true;
    const messaging = has('start') || has('steer');
    const legacy = this.client.connectionMode !== 'native';
    return {
      start: has('start'), steer: has('steer'), interrupt: has('interrupt'),
      queue: has('queue') && !!this.historyReader?.queuedMessages,
      model: has('model') && !!this.historyReader?.models && (this.client.connectionMode !== 'native' || has('start')),
      approvals: has('approvals'), answer: has('answer') || (!legacy && has('steer')
        && (questions ?? pendingQuestions(entry.store.state, questionTurn(entry))).some(row => row.kind === 'async')),
      attachments: messaging, skills: messaging && !!this.historyReader?.skills &&
        !!(entry.store.state?.cwd || this.historyReader.threadDirectories?.get(entry.id)),
      queueAttachments: legacy && has('queue') && !!this.historyReader?.queuedMessages,
      queueSkills: false, compact: legacy && has('compact') && typeof this.client.compactThread === 'function',
    };
  }
  selectPrediction(id) {
    // /v1/select is also Android's explicit resync. A previously unsuccessful
    // read should run again when the user brings this same chat to the front.
    this.predictions.select(id,true);
  }
  predictionTarget(id) {
    const entry = this.entries.get(id), state = entry?.store.state;
    if (this.closed || !entry?.native || !state || state.id !== id ||
        this.client?.connectionMode !== 'native' || !this.controlsFor(entry).start ||
        entry.queueOperation || entry.nativeQueue?.length ||
        (this.historyReader?.queuedMessages && !Array.isArray(entry.nativeQueue)) ||
        state.threadRuntimeStatus?.type !== 'idle' || state.latestCollaborationMode?.mode === 'plan') return;
    const turn = getTurns(state).at(-1);
    if (turn?.status !== 'completed' || typeof turn.turnId !== 'string' || !turn.turnId ||
        turn.turnId === entry.submittedTurnId || turn.automationKind || /^automation_/u.test(turn.params?.turnTrigger)) return;
    // Some native snapshots retain resolved or earlier-turn requests.
    // An unresolved request with no known turn must still block a hint.
    if (state.requests?.some(request => !request?.completed &&
        (!request?.turnId || request.turnId === turn.turnId) &&
        (!request?.params?.turnId || request.params.turnId === turn.turnId))) return;
    const title = state.desktopTitle;
    if (typeof title !== 'string' || !title.trim() || title.length > 512 || /[\x00-\x1f\x7f]/u.test(title)) return;
    const same = name => typeof name === 'string' && name.trim() === title.trim();
    if (this.catalogRows.some(row => row.id !== id && same(row.name))) return;
    for (const other of this.entries.values()) {
      if (other !== entry && (same(other.name) || same(other.store.state?.desktopTitle))) return;
    }
    return turn;
  }
  predictionFor(id) {
    // Undefined denotes a management or permission check. Null is a phone
    // without an explicit chat selection. Neither grants a desktop read.
    if (id === undefined) return;
    this.predictions.select(id);
    if (!id) return;
    const turn = this.predictionTarget(id);
    if (!turn) { this.predictions.invalidate(); return; }
    const entry = this.entries.get(id), title = entry.store.state.desktopTitle;
    return this.predictions.observe({id,turn,title,
      current: predictionGuard(turn, () => this.entries.get(id) === entry &&
        entry.store.state?.desktopTitle === title && this.predictionTarget(id)),
      changed: () => this.emit('changed')});
  }
  snapshot(phoneSelection) {
    const prediction = this.predictionFor(phoneSelection);
    return [...this.entries.values()].filter(entry => this.listed(entry)).map((entry,index) => {
      const state = entry.store.state;
      const liveTurn = entry.ready ? activeTurn(state) : null;
      const requests = liveTurn ? liveRequests(state) : [];
      const liveQuestions = liveTurn ? pendingQuestions(state, questionTurn(entry), requests) : [];
      const capabilities = this.controlsFor(entry,liveQuestions);
      const connectionMode = !entry.ready || !this.client?.initialized ? 'offline' : this.client.connectionMode || 'legacy';
      const connectionNotice = connectionMode === 'offline'
        ? (!this.client?.initialized && this.client?.connectionNotice
          || (entry.historyReady ? '当前仅可查看历史，请在电脑打开此聊天。' : '正在等待桌面连接。'))
        : !entry.writable ? '此聊天仅允许读取，请在电脑授权后操作。' : this.client.connectionNotice || '';
      const queueReadable = connectionMode !== 'offline' && Array.isArray(entry.nativeQueue);
      const questions = liveQuestions.map(q => ({
        ...q, readOnly: !!q.readOnly || (q.kind === 'async' ? !capabilities.steer
          : !capabilities.answer || connectionMode === 'native'),
        submitting: entry.consumed.has(JSON.stringify(['question', q.turnId, q.id]))
      }));
      const approvals = (capabilities.approvals ? requests : []).flatMap(request => {
        const type = String(request.type || request.method || '');
        const kind = /command/i.test(type) ? 'command' : /file/i.test(type) ? 'file' : null;
        if (!kind) return [];
        const id = request.id ?? request.requestId;
        const params = request.params || {}, turnId = liveTurn.turnId;
        const item = liveTurn.items?.find(item => item.id === params.itemId);
        return [{ id, kind, turnId,
          decisions: (params.availableDecisions || ['accept','cancel']).filter(value => ['accept','decline','cancel'].includes(value)),
          command: params.command ?? item?.command ?? null, cwd: params.cwd ?? null,
          reason: params.reason ?? null, changes: kind === 'file' ? (item?.changes || []) : [],
          submitting: entry.consumed.has(JSON.stringify([turnId, id])) }];
      });
      const attentionRequests = liveTurn ? pendingAttention(state, questions, approvals, requests) : [];
      const waiting = !!(questions.length || approvals.length || attentionRequests.length);
      const summary = summarizeThread(state,{waiting});
      const turns = new Map((entry.history || []).map(turn => [turn.id, turn]));
      for (const turn of [...(entry.recent?.values() || []), ...summary.turns]) {
        const previous = turns.get(turn.id);
        const projected = restoreQuestions(entry,turn);
        // A disconnected stream can end halfway through a reply. It may also
        // enter recent while the first snapshot after reconnect rolls forward.
        // Keep the saved terminal state in its original history position.
        if ((connectionMode === 'offline' || entry.recent?.get(turn.id) === turn)
            && turn.status === 'inProgress' && ['completed','failed','interrupted'].includes(previous?.status)) {
          turns.set(turn.id, mergeTurn(projected, previous, entry.native));
          continue;
        }
        // Replacing a Map value preserves its old insertion position. Reinsert
        // live turns in canonical order so late history hydration cannot leave
        // an ancient turn at the tail and trim a recent one from the window.
        if (connectionMode !== 'offline') turns.delete(turn.id);
        turns.set(turn.id, mergeTurn(previous, projected, entry.native));
      }
      if (this.activities && (phoneSelection === entry.id || (phoneSelection === null && index === 0))) {
        if (liveTurn) this.activities.observe(entry,turns.get(liveTurn.turnId),()=>{
          if (!this.closed && this.entries.get(entry.id) === entry) this.emit('changed');
        });
        for (const [id,sections] of entry.desktopSections || []) {
          if (turns.has(id)) turns.set(id,applyActivitySections(turns.get(id),sections));
        }
      }
      return { id: entry.id, name: entry.name || '桌面聊天', ready: entry.ready,
        ...(prediction && phoneSelection === entry.id ? {promptSuggestion:prediction} : {}),
        capabilities, connectionMode, connectionNotice, queueReadable, queueSupported: capabilities.queue,
        ...(connectionMode === 'native' && capabilities.model ? {modelSelectionMode: 'nextTurn'} : {}),
        queuedMessages: !queueReadable ? [] : entry.nativeQueue.slice(0,100).map(message => ({
          id:message.id, text:queuedText(message),
          status:message.submission?.status || 'queued', removable:capabilities.queue && !message.serverQueue,
        })),
        model: state?.latestThreadSettings?.model || state?.latestModel || entry.modelSettings?.model || '', reasoningEffort:state?.latestReasoningEffort || state?.latestThreadSettings?.effort || entry.modelSettings?.reasoningEffort || '',
        serviceTier:state?.latestThreadSettings?.serviceTier??'default',
        activity: entry.ready ? summary.activity : undefined,
        writable: capabilities.start || capabilities.steer, historyReady: !!entry.historyReady,
        // Only the live owner can identify the current turn; cached history may
        // still contain an inProgress status captured before a disconnection.
        // Use an empty string on the wire: Android JSONObject.optString coerces
        // JSON null into the nonempty string "null" (unlike JSON-java on the JVM).
        activeTurnId: liveTurn?.turnId ?? '',
        revision: entry.store.revision, runtimeStatus: entry.ready && summary.runtimeStatus || 'unavailable',
        turns: [...turns.values()].slice(-50),
        questions, approvals, attentionRequests };
    });
  }
  canSend(threadId) {
    const entry = this.entries.get(threadId);
    return !!entry && this.controlsFor(entry).attachments;
  }
  async skillChoices(threadId,{forceReload=false}={}) {
    const entry = this.entries.get(threadId);
    if (!entry || !this.controlsFor(entry).skills) throw Error('聊天未就绪或桌面未提供技能列表');
    const cwd = entry.store.state?.cwd || this.historyReader.threadDirectories?.get(threadId);
    if (!cwd) throw Error('此聊天的工作目录尚未就绪');
    const client = this.client;
    const rows = await this.historyReader.skills(cwd,{forceReload});
    if (this.closed || this.client !== client || this.entries.get(threadId) !== entry || !this.controlsFor(entry).skills ||
        cwd !== (entry.store.state?.cwd || this.historyReader.threadDirectories?.get(threadId)))
      throw Error('桌面聊天已变化，请刷新后重试');
    return installedSkills(rows,threadId);
  }
  async commands(threadId) {
    const entry = this.entries.get(threadId);
    if (!entry) throw Error('聊天不在授权范围内');
    const controls = this.controlsFor(entry);
    const skills = controls.skills ? await this.skillChoices(threadId) : [];
    return {commands:commandList(controls), skills:skills.map(({id,name,description})=>({id,name,description}))};
  }
  async command(threadId, command, serialized = false) {
    if(!serialized&&['queue','queue-remove'].includes(command.op)){
      const entry=this.entries.get(threadId);if(!entry)throw beforeDelivery(Error('聊天尚未就绪，请等待重新连接'));
      const operation=(entry.queueOperation||Promise.resolve()).catch(()=>{}).then(()=>this.command(threadId,command,true));entry.queueOperation=operation;
      try{return await operation;}finally{if(entry.queueOperation===operation)delete entry.queueOperation;}
    }
    // Only a validation or read failure before the first possible mutation
    // is safe to retry. Once dispatched, the transport owns that distinction.
    let dispatched = false;
    const dispatch = write => { dispatched = true; return write(); };
    try { return await this.#executeCommand(threadId, command, dispatch); }
    catch (error) { throw dispatched ? error : beforeDelivery(error); }
  }
  async #executeCommand(threadId, command, dispatch) {
    const entry = this.entries.get(threadId);
    if (this.closed || !entry?.ready || !this.client?.initialized) throw new Error('聊天尚未就绪，请等待重新连接');
    if (!entry.writable) throw new Error('此聊天仅允许读取，请在电脑授权后操作');
    const capability = command.op === 'approve' ? 'approvals' : command.op === 'queue-remove' ? 'queue' : command.op;
    if (!Object.hasOwn(noControls, capability) || !this.controlsFor(entry)[capability]) {
      throw Error('当前桌面不支持此操作，请在电脑处理');
    }
    if (command.op === 'steer') {
      if (typeof command.turnId !== 'string' || !command.turnId.trim())
        throw Error('插话缺少目标任务，消息未发送，请更新手机端');
      if (activeTurn(entry.store.state)?.turnId !== command.turnId)
        throw Error('任务已变化，消息未发送，请核对当前任务');
    }
    const extra = {};
    if (command.skillId !== undefined) {
      if (!['start','steer'].includes(command.op)) throw Error('技能消息仅支持立即发送或插话');
      extra.skill = (await this.skillChoices(threadId,{forceReload:true})).find(row=>row.id === command.skillId);
      if (!extra.skill) throw Error('技能不可用，请重新从电脑技能列表选择');
      extra.cwd = entry.store.state?.cwd;
    }
    if (command.attachments?.length) {
      if (command.op === 'queue' && !this.controlsFor(entry).queueAttachments) throw Error('当前桌面不支持附件排队');
      extra.attachments = command.attachments;
      extra.cwd = entry.store.state?.cwd;
    }
    const native = this.client.connectionMode === 'native';
    // The native send path does its own final turn read. On legacy IPC,
    // let any pending owner updates arrive before comparing the live turn.
    if (command.op === 'answer' || (!native && command.op === 'steer')) {
      const client = this.client, owner = entry.owner;
      await client.loadHistory(threadId, owner);
      if (this.closed || client !== this.client || this.entries.get(threadId) !== entry ||
          entry.owner !== owner || !this.controlsFor(entry)[capability])
        throw Error('问题已处理或任务已变化，请刷新');
    }
    const state = entry.store.state;
    const active = activeTurn(state);
    const override = 'model' in command || 'effort' in command;
    if ('thinking' in command || (command.op !== 'model' && 'serviceTier' in command)
      || (override && command.op !== 'model' && !(native && command.op === 'start'))) {
      throw Error('此操作不接受模型或思考强度设置');
    }
    if (command.op === 'compact') {
      if (active || state?.threadRuntimeStatus?.type === 'active') throw Error('请在当前任务结束后压缩上下文');
      await dispatch(() => this.client.compactThread(threadId,entry.owner));
    } else if (command.op === 'model') {
      if (native) throw Error('当前桌面仅支持在发送下一条新任务时选择模型');
      const {models}=await this.modelOptions(threadId);
      const model=models.find(row=>row.model===command.model);
      if(!model || !model.efforts.includes(command.effort))throw Error('模型或思考强度不在电脑可用列表中，请刷新后选择');
      if(command.serviceTier!==undefined && command.serviceTier!=='default' && !(model.serviceTiers||[]).some(tier=>tier.id===command.serviceTier&&tier.id==='priority'))throw Error('此模型未提供所选速度');
      const result=await dispatch(() => this.client.updateModelSettings(threadId,command.model,command.effort,{ownerId:entry.owner,serviceTier:command.serviceTier}));
      if(!result?.applied)throw Error('电脑未应用模型设置，请刷新重试');
      entry.modelSettings=await this.client.readModelSettings(threadId,entry.owner);
      if(entry.modelSettings?.model!==command.model || entry.modelSettings?.reasoningEffort!==command.effort)throw Error('模型设置回执尚未确认，请刷新后核对');
      if(command.serviceTier!==undefined){
        for(let i=0;i<20&&(entry.store.state?.latestThreadSettings?.serviceTier??'default')!==command.serviceTier;i++)await new Promise(resolve=>setTimeout(resolve,50));
        if((entry.store.state?.latestThreadSettings?.serviceTier??'default')!==command.serviceTier)throw Error('电脑速度设置尚未确认，请刷新后核对');
      }
      this.emit('changed');
    } else if(command.op==='queue'){
      if(!this.historyReader?.queuedMessages)throw Error('桌面排队状态暂不可读，请更新电脑插件');
      const epoch = entry.queueEpoch, client = this.client;
      const stored = await (this.historyReader.localQueuedMessages?.(threadId) ?? this.historyReader.queuedMessages(threadId));
      if (client !== this.client || this.entries.get(threadId) !== entry || !this.controlsFor(entry).queue)
        throw Error('聊天连接已变化，请刷新');
      const local = (epoch === entry.queueEpoch ? stored : entry.nativeQueue).filter(row => !row.serverQueue)
        .map(row => row.text == null ? {...row,text:row.prompt ?? row.context?.prompt ?? ''} : row);
      if (local.length >= 100) throw Error('此会话已有 100 条排队消息');
      const id=randomUUID(),message={id,text:command.text,prompt:command.text,createdAt:Date.now(),cwd:state.cwd,submissionIntent:'queue',
        context:messageInput(command.text,{...extra,cwd:state.cwd,id}).context,
        submission:{hostId:'local',status:'queued',queueModeOverride:'queue'}};
      const beforeWrite = entry.queueEpoch;
      await dispatch(() => client.setQueuedFollowUps(threadId,[...local,message],{ownerId:entry.owner}));
      if (client === this.client && beforeWrite === entry.queueEpoch) this.updateLocalQueue(entry,[...local,message]);
      this.emit('changed');
      return {accepted:true,queued:true,messageId:id};
    } else if(command.op==='queue-remove'){
      if (!(entry.nativeQueue || []).some(row => !row.serverQueue && row.id === command.messageId))
        throw Error('排队消息已变化或仅可在电脑管理，请刷新');
      const epoch = entry.queueEpoch, client = this.client;
      await dispatch(() => client.removeQueuedMessage(threadId,command.messageId,entry.owner));
      if (client === this.client && epoch === entry.queueEpoch) {
        entry.nativeQueue = entry.nativeQueue.filter(row => row.id !== command.messageId);
        entry.queueEpoch = (epoch || 0) + 1;
      }
      this.emit('changed');
    } else if (command.op === 'start') {
      if (active || state?.threadRuntimeStatus?.type === 'active') throw new Error('聊天正在执行，请等待完成或使用追加指令');
      const options = { ownerId: entry.owner, expectIdle:true, ...extra };
      if (override) {
        if (typeof command.model !== 'string' || !command.model.trim() || typeof command.effort !== 'string'
          || !command.effort.trim()) throw Error('请同时选择模型和思考强度');
        const {models} = await this.modelOptions(threadId, {refresh: true});
        if (!models.some(row => row.model === command.model && row.efforts.includes(command.effort))) {
          throw Error('模型或思考强度不在电脑可用列表中，请刷新后选择');
        }
        // A different turn may have started while the desktop listed models.
        if (activeTurn(entry.store.state) || entry.store.state?.threadRuntimeStatus?.type === 'active') {
          throw Error('聊天正在执行，请等待任务完成后再切换模型');
        }
        options.model = command.model;
        options.effort = command.effort;
      }
      const previous = getTurns(state).at(-1)?.turnId;
      await dispatch(() => this.client.startTurn(threadId, command.text, options));
      // An accepted send can precede the next desktop poll by several seconds.
      if (previous && previous === getTurns(entry.store.state).at(-1)?.turnId) {
        entry.submittedTurnId = previous;
        this.emit('changed');
      }
    } else if (command.op === 'steer') {
      if (!active || active.turnId !== command.turnId) throw Error('任务已变化，消息未发送，请核对当前任务');
      await dispatch(() => this.client.steerTurn(threadId, command.text, {
        ownerId: entry.owner, cwd: state.cwd, expectedTurnId:command.turnId, ...extra
      }));
    } else if (command.op === 'interrupt') {
      if (!active || command.turnId !== active.turnId) throw new Error('任务已变化，请刷新后重试');
      await dispatch(() => this.client.interruptTurn(threadId, active.turnId, entry.owner));
    } else if (command.op === 'answer') {
      const request = pendingQuestions(state,questionTurn(entry)).find(q => q.id === command.requestId && q.turnId === command.turnId);
      if (!request) throw Error('问题已处理或任务已变化，请刷新');
      if (request.readOnly || (request.kind === 'native' ? native : !this.controlsFor(entry).steer))
        throw Error('此问题仅可在电脑处理');
      const answers = validateAnswers(request, command.answers);
      const key = JSON.stringify(['question', request.turnId, request.id]);
      if (entry.consumed.has(key)) throw Error('回答已提交，请等待电脑确认');
      let text;
      if (request.kind === 'async') {
        const replies = request.questions.map(q => ({ questionItemId: q.id, question: q.title, answer: answers[q.id].answers[0] }));
        text = '<send_user_message_question_reply>\n' + JSON.stringify(replies) + '\n</send_user_message_question_reply>';
        if (native && text.length > 16000) throw Error('回答内容过长，请缩短后再提交');
      }
      entry.consumed.add(key);
      if (entry.consumed.size > 1000) entry.consumed.delete(entry.consumed.values().next().value);
      try {
        if (request.kind === 'native') await dispatch(() => this.client.replyUserInput(threadId, request.id, answers, entry.owner));
        else if (native) {
          const delivery = await dispatch(() => this.submitAsyncAnswer(entry, request, answers, text));
          return {accepted:true,delivery};
        }
        else await dispatch(() => this.client.steerTurn(threadId, text, {
          ownerId:entry.owner, cwd:state.cwd, expectedTurnId:request.turnId
        }));
      } catch (error) {
        // An explicit refusal lets the user correct and retry. Keep the
        // deduplication key after uncertain outcomes, including timeouts.
        if (error.notDelivered === true) entry.consumed.delete(key);
        throw error;
      } finally { this.emit('changed'); }
    } else if (command.op === 'approve') {
      if (command.turnId && command.turnId !== active?.turnId) throw new Error('审批轮次已变化，请刷新后操作');
      const request = liveRequests(state).find(value => (value.id ?? value.requestId) === command.requestId);
      if (!request) throw new Error('审批已失效');
      const key = JSON.stringify([getTurns(state).at(-1)?.turnId, command.requestId]);
      if (entry.consumed.has(key)) throw new Error('审批已提交，请等待桌面确认');
      const available = request.params?.availableDecisions || ['accept', 'cancel'];
      if (!['accept', 'decline', 'cancel'].includes(command.decision) || !available.includes(command.decision)) throw new Error('不支持该审批选项');
      const type = String(request.type || request.method || '');
      const method = /command/i.test(type) ? 'replyCommandApproval' : /file/i.test(type) ? 'replyFileApproval' : null;
      if (!method) throw new Error('此请求需在桌面处理');
      // A timeout is uncertain: never automatically replay an approval with a new ID.
      entry.consumed.add(key);
      if (entry.consumed.size > 1000) entry.consumed.delete(entry.consumed.values().next().value);
      await dispatch(() => this.client[method](threadId, command.requestId, command.decision, entry.owner));
    } else throw new Error('不支持的操作');
    return { accepted: true };
  }
  async submitAsyncAnswer(entry, request, answers, text) {
    const client = this.client, thread = entry.id, item = request.id;
    const title = entry.store.state.desktopTitle;
    const fields = request.questions.map(q=>({title:q.title,options:q.options.map(o=>o.label)}));
    const safe = !request.questions.some(q=>q.isSecret);
    // Only the desktop can create a real user reply. A tool delegation is a
    // separate fallback, never a retry of a possibly delivered button press.
    if (this.submitForm && safe && fields.length === 1 && title?.trim()
        && ![...this.entries.values()].some(other=>other !== entry && other.store.state?.desktopTitle === title)) {
      const answer = answers[request.questions[0].id].answers[0];
      const result = await this.submitForm({thread,item,title,questions:fields,answer});
      if (result === 'submitted') {
        void client.loadHistory(thread).catch(()=>{});
        return 'desktop-form';
      }
      if (result !== 'unavailable') throw Error('电脑端提交结果未确认，请先核对原聊天，勿重复提交');
      // A different client may have answered while the form was being located.
      // "unavailable" guarantees the helper made no edit. A failed second
      // read here cannot have delivered a reply and must unlock the card.
      try { await client.loadHistory(thread); }
      catch (error) { throw beforeDelivery(error); }
      const current = pendingQuestions(entry.store.state,questionTurn(entry)).find(q=>
        q.id===item && q.turnId===request.turnId && q.kind==='async');
      if (this.closed || this.client!==client || this.entries.get(thread)!==entry
          || !this.controlsFor(entry).steer || !current || current.readOnly
          || JSON.stringify(current.questions)!==JSON.stringify(request.questions))
        throw Object.assign(Error('问题已处理或任务已变化，请刷新'),{notDelivered:true});
    }
    // read_thread limits each tool output to 20,000 characters including XML.
    const escaped = text.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');
    if (escaped.length + thread.length + 128 > 20000)
      throw Object.assign(Error('回答转义后过长，请缩短后再提交'),{notDelivered:true});
    await client.steerTurn(thread, text, {ownerId:entry.owner,cwd:entry.store.state.cwd,expectedTurnId:request.turnId});
    if (this.dismissForm && safe && !this.closed && client===this.client && this.entries.get(thread)===entry) {
      trackAnswerEcho(entry,{turnId:request.turnId,item,title,text,until:Date.now()+90000,questions:fields});
      checkAnswerEcho(entry,getTurns(entry.store.state).at(-1),this.dismissForm);
    }
    return 'delegation';
  }

  async modelOptions(threadId, {refresh = false} = {}){
    const entry=this.entries.get(threadId);
    if(!entry?.ready)throw Error('桌面聊天尚未就绪');
    if(!this.controlsFor(entry).model)throw Error('当前桌面不支持切换模型，请在电脑处理');
    const client = this.client;
    if(refresh || !this.modelCatalog || Date.now()-this.modelCatalogAt>60000){
      if(!this.historyReader?.models)throw Error('当前桌面版本不支持模型列表');
      this.modelCatalog=await this.historyReader.models();this.modelCatalogAt=Date.now();
    }
    if(this.closed || this.entries.get(threadId) !== entry || this.client !== client || !this.controlsFor(entry).model) {
      throw Error('桌面连接已变化，请刷新后重试');
    }
    if (client.connectionMode === 'native') {
      const limits = client.modelConstraints;
      const models = this.modelCatalog.flatMap(row => {
        if (!row.model || (limits?.models && !limits.models.has(row.model))) return [];
        const efforts = (row.efforts || []).filter(level => typeof level === 'string' && level && (!limits?.efforts || limits.efforts.has(level)));
        if (!efforts.length) return [];
        return [{...row, efforts, serviceTiers: [],
          effortOptions: (row.effortOptions || []).filter(option => efforts.includes(option.effort)),
          defaultEffort: efforts.includes(row.defaultEffort) ? row.defaultEffort : efforts[0]}];
      });
      const state = entry.store.state;
      return {models, modelSelectionMode:'nextTurn', current:{
        model:state?.latestModel || '', effort:state?.latestReasoningEffort || '', serviceTier:'default'}};
    }
    entry.modelSettings=await this.client.readModelSettings(threadId,entry.owner);
    return {models:this.modelCatalog,current:{model:entry.modelSettings?.model||'',effort:entry.modelSettings?.reasoningEffort||'',serviceTier:entry.store.state?.latestThreadSettings?.serviceTier??'default'}};
  }
  close() { this.closed = true; this.predictions.clear(); this.activities?.close(); ++this.generation; clearTimeout(this.reconnectTimer); clearInterval(this.refreshTimer);clearInterval(this.queueTimer);for(const entry of this.entries.values()){clearAnswerEcho(entry);clearTimeout(entry.repairTimer);clearTimeout(entry.questionTimer);clearTimeout(entry.autoTitle?.timer);}this.client?.close(); this.historyReader?.close();if(this.backgroundHistoryReader!==this.historyReader)this.backgroundHistoryReader?.close(); }
}
