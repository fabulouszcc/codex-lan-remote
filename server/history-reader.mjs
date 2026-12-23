// Separate read-only app-server for persisted metadata/history. Never resumes a thread.
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { turnMessages } from './turn-timeline.mjs';
import { accountUsage } from './account-usage.mjs';
import { desktopSidebar, groupThreads, PINNED_SECTION_ID } from './sidebar.mjs';
import { resolveDesktopBinary } from './desktop-binary.mjs';
import { taskFailure } from './task-failure.mjs';
// Server and sidebar can expose the same pending submission. Prompt text is
// not an identity: people can deliberately queue the same message twice.
export function mergeQueuedMessages(server, local) {
  const rows = [], seen = new Set();
  for (const row of [...server,...local]) {
    if (typeof row?.id !== 'string' || !row.id || seen.has(row.id) ||
        (row.clientUserMessageId && seen.has(row.clientUserMessageId))) continue;
    seen.add(row.id);
    if (row.clientUserMessageId) seen.add(row.clientUserMessageId);
    rows.push(row);
  }
  return rows;
}
export class HistoryReader {
  constructor(binary, {sidebarReader = desktopSidebar} = {}) { this.binary = binary; this.sidebarReader=sidebarReader;this.pending = new Map(); this.sequence = 0; }
  async connect() {
    if (this.initialized && this.child) return;
    if (this.connecting) return this.connecting;
    this.connecting = this.open();
    try { await this.connecting; } finally { this.connecting = null; }
  }
  async open() {
    const binary = await resolveDesktopBinary(this.binary);
    const child = spawn(binary, ['app-server', '--listen', 'stdio://'], { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
    this.child = child;
    this.serverQueueSupported = undefined;
    child.stderr.on('data', () => {}); child.stdin.on('error', () => {});
    const failed = () => {
      if (this.child !== child) return;
      this.child = null; this.initialized = false;
      for (const entry of this.pending.values()) { clearTimeout(entry.timer); entry.reject(Error('历史读取连接不可用')); }
      this.pending.clear();
    };
    child.on('error', failed); child.on('exit', failed);
    this.lines = createInterface({ input: child.stdout });
    this.lines.on('line', line => {
      let value; try { value = JSON.parse(line); } catch { return; }
      if (value.method === 'account/updated' || value.method === 'account/rateLimits/updated') this.usageAt = 0;
      if (value.method && value.id !== undefined) {
        child.stdin.write(JSON.stringify({ id: value.id, error: { code: -32601, message: 'Read-only history client' } }) + '\n'); return;
      }
      const entry = this.pending.get(value.id); if (!entry) return;
      this.pending.delete(value.id); clearTimeout(entry.timer);
      if (value.error) entry.reject(Object.assign(Error('历史接口读取失败'), {code:value.error.code})); else entry.resolve(value.result);
    });
    await this.request('initialize', { clientInfo: { name: 'codex_lan_history', version: '0.2.0' }, capabilities: { experimentalApi: true } });
    child.stdin.write('{"method":"initialized"}\n');
    this.initialized = true;
  }
  request(method, params) {
    if (!['initialize', 'project/list', 'thread/list', 'thread/turns/list', 'thread/queue/list', 'skills/list', 'model/list', 'account/rateLimits/read'].includes(method)) throw Error('历史客户端禁止该操作');
    return new Promise((resolve, reject) => {
      const id = ++this.sequence;
      const timer = setTimeout(() => { this.pending.delete(id); reject(Error('历史读取超时')); }, 15000);
      this.pending.set(id, { resolve, reject, timer });
      this.child.stdin.write(JSON.stringify({ id, method, params }) + '\n', error => {
        if (error) { this.pending.delete(id); clearTimeout(timer); reject(Error('历史读取连接不可用')); }
      });
    });
  }
  async list() {
    await this.connect();
    const pages = async (method, params) => {
      const rows = new Map(), seen = new Set();
      let cursor;
      do {
        const page = await this.request(method, {limit: 100, ...params, ...(cursor ? {cursor} : {})});
        for (const row of page.data || []) {
          // Different providers and adjacent pages can repeat a thread. Pages
          // arrive newest-first; do not overwrite a fresh entry with an old one.
          if (!row.ephemeral && row.id && !rows.has(row.id)) rows.set(row.id, row);
        }
        cursor = page.nextCursor;
        if (cursor && seen.has(cursor)) throw Error('会话目录分页游标重复');
        if (cursor) seen.add(cursor);
      } while (cursor);
      return [...rows.values()];
    };
    // Omitted modelProviders narrows the result to the current provider.
    // The desktop sidebar also includes conversations from earlier providers.
    const filter = {modelProviders: [], sourceKinds: []};
    const threads = await pages('thread/list', {...filter, sortKey: 'updated_at'});
    this.threadDirectories=new Map(threads.filter(row=>typeof row.cwd==='string'&&row.cwd).map(row=>[row.id,row.cwd]));
    const sidebar = {...await this.sidebarReader()};
    let projects;
    try { projects = await pages('project/list', {sortKey: 'position'}); }
    catch { /* Earlier app-server builds keep the project list in global state. */ }
    try {
      const pins = await pages('thread/list', {...filter, sectionId: PINNED_SECTION_ID, sortKey: 'section_position'});
      sidebar._desktopPinnedIds = pins.map(row => row.id);
    } catch { /* Older desktop versions retain legacy pin order. */ }
    return groupThreads(threads, sidebar, projects);
  }
  async localQueuedMessages(threadId) {
    // Share a single sidebar read across the open threads in each poll.
    if (!this.readingSidebar) this.readingSidebar = Promise.resolve().then(() => this.sidebarReader())
      .finally(() => { this.readingSidebar = undefined; });
    const rows = (await this.readingSidebar)?.['queued-follow-ups']?.[threadId];
    return Array.isArray(rows) ? mergeQueuedMessages([], rows.filter(row =>
      !row?.threadId || row.threadId === threadId)) : [];
  }
  async queuedMessages(threadId) {
    const local = await this.localQueuedMessages(threadId);
    if (this.serverQueueSupported === false) return local;
    const rows = [], seen = new Set();
    try {
      await this.connect();
      let cursor;
      do {
        const page = await this.request('thread/queue/list', {threadId, limit:100, ...(cursor ? {cursor} : {})});
        if (!Array.isArray(page?.data) || (page.threadId && page.threadId !== threadId)) throw Error('排队消息格式不匹配');
        for (const item of page.data) {
          if (typeof item?.id !== 'string' || (item.threadId && item.threadId !== threadId)) continue;
          const input = Array.isArray(item.input) ? item.input : [];
          const prompt = input.filter(v=>v?.type==='text' && typeof v.text==='string').map(v=>v.text).join('\n');
          rows.push({id:item.id, serverQueue:true, clientUserMessageId:item.clientUserMessageId,
            prompt: prompt || (input.length ? '含附件或其他内容' : '')});
        }
        cursor = page.nextCursor;
        if (cursor && (seen.has(cursor) || seen.size >= 100)) throw Error('排队消息分页游标无效');
        if (cursor) seen.add(cursor);
      } while (cursor && rows.length < 100);
      this.serverQueueSupported = true;
    } catch (error) {
      if (error.code === -32601) this.serverQueueSupported = false;
      else throw error; // Keep the previous live queue on a transient failure.
      return local;
    }
    return mergeQueuedMessages(rows,local);
  }
  async skills(cwd,{forceReload=false}={}) {
    if (!cwd) return [];
    await this.connect();
    const result = await this.request('skills/list', {cwds:[cwd], forceReload});
    return (result?.data || []).filter(row => row.cwd === cwd).flatMap(row => row.skills || []);
  }
  async models() {
    await this.connect();
    const result=[];let cursor;
    for(let page=0;page<5;page++){
      const value=await this.request('model/list',{limit:100,includeHidden:false,...cursor?{cursor}:{}});
      result.push(...(value.data||[]).filter(model=>!model.hidden).map(model=>({
        model:model.model,displayName:model.displayName||model.model,description:model.description||'',
        defaultEffort:model.defaultReasoningEffort,
        efforts:(model.supportedReasoningEfforts||[]).map(option=>option.reasoningEffort),
        effortOptions:(model.supportedReasoningEfforts||[]).map(option=>({effort:option.reasoningEffort,description:option.description||''})),
        serviceTiers:(model.serviceTiers||[]).map(tier=>({id:tier.id,name:tier.name,description:tier.description||''})),
      })));
      cursor=value.nextCursor;if(!cursor)break;
    }
    return result;
  }
  async usage() {
    if (this.usageCache && Date.now() - this.usageAt < 55000) return this.usageCache;
    if (this.usageLoading) return this.usageLoading;
    this.usageLoading = (async () => {
      try {
        await this.connect();
        this.usageCache = accountUsage(await this.request('account/rateLimits/read', {excludeResetCreditDetails:true}));
      } catch {
        this.usageCache = this.usageCache ? {...this.usageCache,stale:true} : {available:false,primary:null,secondary:null,updatedAt:null,stale:true};
      }
      this.usageAt = Date.now(); return this.usageCache;
    })();
    try { return await this.usageLoading; } finally { this.usageLoading = null; }
  }
  async turns(threadId, {limit=50} = {}) {
    await this.connect();
    const value = await this.request('thread/turns/list', { threadId, limit, sortDirection: 'desc', itemsView: 'full' });
    if ((value.threadId && value.threadId !== threadId) ||
        value.data?.some(turn => turn.threadId && turn.threadId !== threadId)) throw Error('聊天历史不匹配');
    return (value.data || []).reverse().map(turn => ({
      id: turn.id, status: turn.status, startedAtMs: turn.startedAt ? turn.startedAt * 1000 : undefined,
      completedAtMs: turn.completedAt == null ? undefined : turn.completedAt * 1000,
      durationMs: turn.durationMs ?? undefined, failureReason:taskFailure(turn),
      ...turnMessages(turn, threadId),
      itemTypes: (turn.items || []).map(item => item.type),
      toolResults: (turn.items || []).filter(item => ['commandExecution', 'fileChange'].includes(item.type)).map(item => ({ id: item.id, type: item.type, status: item.status, exitCode: item.exitCode })),
    }));
  }
  close() {
    const child = this.child; this.child = null; this.initialized = false;
    for (const entry of this.pending.values()) { clearTimeout(entry.timer); entry.reject(Error('历史读取已关闭')); } this.pending.clear();
    this.lines?.close(); child?.stdin.end(); const timer = setTimeout(() => child?.kill(), 500); timer.unref();
  }
}
