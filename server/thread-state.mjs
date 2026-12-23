// Applies the desktop's observed Immer-style JSON patches with array paths.
// A gap requires a fresh snapshot; callers must not silently apply later patches.
export class ThreadState {
  state = null;
  revision = null;
  apply(change) {
    if (!Number.isSafeInteger(change.revision) || change.revision < 0) throw new Error('Invalid state revision');
    if (change.type === 'snapshot') {
      if (!change.conversationState || typeof change.conversationState !== 'object') throw new Error('Invalid snapshot');
      this.state = structuredClone(change.conversationState);
      this.revision = change.revision;
      return this.state;
    }
    if (change.type !== 'patches' || this.state === null || change.baseRevision !== this.revision || change.revision <= this.revision) {
      throw new Error('State revision gap: fetch a fresh snapshot');
    }
    if (!Array.isArray(change.patches)) throw new Error('Invalid state patches');
    let next = this.state;
    for (const patch of change.patches) next = applyPatch(next, patch);
    this.state = next;
    this.revision = change.revision;
    return this.state;
  }
}

function applyPatch(root, patch) {
  if (!['add', 'remove', 'replace'].includes(patch.op) || !Array.isArray(patch.path)) throw new Error('Unsupported state patch');
  if (patch.path.some(key => !['string', 'number'].includes(typeof key) || ['__proto__', 'prototype', 'constructor'].includes(String(key)))) throw new Error('Unsafe patch path');
  if (patch.path.length === 0) {
    if (patch.op === 'remove') throw new Error('Cannot remove root state');
    return structuredClone(patch.value);
  }
  // Clone only ancestors of the changed path. Old snapshots stay immutable,
  // and unchanged large tool payloads are not copied for every streaming delta.
  const copy = value => Array.isArray(value) ? value.slice() : { ...value };
  if (!root || typeof root !== 'object') throw new Error('Invalid patch parent');
  root = copy(root);
  let parent = root;
  for (const key of patch.path.slice(0, -1)) {
    if (!parent || typeof parent !== 'object' || !Object.hasOwn(parent, key)) throw new Error('Missing patch parent');
    const child = parent[key];
    if (!child || typeof child !== 'object') throw new Error('Invalid patch parent');
    parent[key] = copy(child); parent = parent[key];
  }
  if (!parent || typeof parent !== 'object') throw new Error('Invalid patch parent');
  const key = patch.path.at(-1);
  if (Array.isArray(parent)) {
    const index = Number(key);
    const maximum = patch.op === 'add' ? parent.length : parent.length - 1;
    if (!Number.isInteger(index) || index < 0 || index > maximum) throw new Error('Invalid patch array index');
    if (patch.op === 'add') parent.splice(index, 0, structuredClone(patch.value));
    else if (patch.op === 'remove') parent.splice(index, 1);
    else parent[index] = structuredClone(patch.value);
  } else {
    if (patch.op !== 'add' && !Object.hasOwn(parent, key)) throw new Error('Missing patch target');
    if (patch.op === 'remove') delete parent[key];
    else parent[key] = structuredClone(patch.value);
  }
  return root;
}

export function getTurns(state) {
  if (state?.turnHistory?.kind !== 'canonical') return state?.turns || [];
  const history = state.turnHistory.history;
  const result = [];
  const seen = new Set();
  for (const island of history?.islands || []) {
    for (const entry of island.entries || []) {
      const key = entry.value;
      if (seen.has(key)) continue;
      const turn = history.entitiesByKey?.[key];
      if (turn) { seen.add(key); result.push(turn); }
    }
  }
  return result;
}

import { turnMessages } from './turn-timeline.mjs';
import { taskFailure } from './task-failure.mjs';
export function activeTurn(state) {
  // Older turns can retain stale inProgress flags after desktop recovery.
  // Only the latest canonical turn can still be running.
  const latest=getTurns(state).at(-1);
  return latest?.status==='inProgress'?latest:null;
}

// Only reasoning.summary is public. Prefer the most recent standalone
// heading in a summary part. Never return the paragraph under a heading.
function summaryTitle(text) {
  let title = '', plain = '', fence;
  for (const raw of text.replace(/<!--[\s\S]*?(?:-->|$)/g, '').split(/[\n\r\u2028\u2029]/)) {
    const line = raw.trim();
    const marker = line.match(/^(`{3,}|~{3,})/u)?.[1];
    if (marker && !fence) { fence = marker; continue; }
    if (fence) {
      if (marker?.startsWith(fence)) fence = undefined;
      continue;
    }
    if (!line || line.startsWith('<') || line === '**') continue;
    const heading = line.match(/^#{1,6}\s+(.+?)(?:\s+#+)?$/u)?.[1]
      ?? line.match(/^\*\*([^*]+)\*\*/u)?.[1];
    if (heading) title = heading;
    else if (!line.startsWith('**')) plain = line;
  }
  return (title || plain).trim().replace(/\s+/gu,' ').slice(0,160).replace(/[\uD800-\uDBFF]$/u,'');
}

function latestSummary(items) {
  for (let i = items.length - 1; i >= 0 && items[i]?.type === 'reasoning'; i--) {
    const { summary } = items[i];
    const parts = Array.isArray(summary) ? summary : [summary];
    for (let j = parts.length - 1; j >= 0; j--) {
      const part = parts[j];
      const text = typeof part === 'string' ? part :
        (!part?.type || ['text','summaryText','summary_text'].includes(part.type)) && part?.text;
      if (typeof text !== 'string') continue;
      const title = summaryTitle(text);
      if (title) return title;
    }
  }
  return '';
}

function turnStart(turn) {
  return [turn.turnStartedAtMs, turn.firstTurnWorkItemStartedAtMs, turn.startedAtMs]
    .find(value => Number.isFinite(value) && value >= 0);
}

function liveActivity(state, turn, waiting) {
  const items = turn.items || [], last = items.at(-1);
  const effort = turn.requestedReasoningEffort ?? turn.params?.collaborationMode?.settings?.reasoning_effort
    ?? turn.params?.effort ?? turn.effort ?? state.latestReasoningEffort
    ?? state.latestThreadSettings?.effort ?? state.latestCollaborationMode?.settings?.reasoning_effort;
  const persistent = effort === 'persistent';
  const timing = last?.type === 'sleep' ? turn.itemTimingsById?.[last.id] : undefined;
  const sleeping = persistent && last?.type === 'sleep' && (last.completedAtMs ?? timing?.completedAtMs) == null;
  const startedAtMs = sleeping ? last.startedAtMs ?? timing?.startedAtMs : turnStart(turn);
  const label = waiting ? '等待处理审批或输入…'
    : last?.type === 'commandExecution' && last.status === 'inProgress' ? '正在执行工具…' : '正在思考…';
  return { label, summary: waiting ? '' : latestSummary(items), persistent,
    ...(Number.isFinite(startedAtMs) && startedAtMs >= 0 ? { startedAtMs } : {}) };
}

export function summarizeThread(state, {waiting = !!state?.requests?.length} = {}) {
  const turns = getTurns(state);
  const active=activeTurn(state);
  return {
    activity: active ? liveActivity(state, active, waiting) : undefined,
    id: state?.id, cwd: state?.cwd, runtimeStatus: state?.threadRuntimeStatus?.type,
    turnCount: turns.length,
    turns: turns.map(turn => ({
      id: turn.turnId, status: turn.status, startedAtMs: turnStart(turn),
      completedAtMs: turn.completedAtMs ?? undefined, durationMs: turn.durationMs ?? undefined, failureReason:taskFailure(turn),
      ...turnMessages(turn, state.id),
      itemTypes: (turn.items || []).map(item => item.type),
      toolResults: (turn.items || []).filter(item => ['commandExecution', 'fileChange'].includes(item.type)).map(item => ({
        id: item.id, type: item.type, status: item.status, exitCode: item.exitCode,
        ...(item.type === 'fileChange' ? { changeCount: item.changes?.length ?? 0 } : {}),
      })),
    })),
    pendingRequests: (state?.requests || []).map(request => ({ type: request.type, id: request.id, keys: Object.keys(request) })),
  };
}
