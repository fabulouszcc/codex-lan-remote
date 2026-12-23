import { messageFiles, fileReference, imageEventReference } from './chat-files.mjs';
export const TOOL_DETAIL_LIMIT = 6000;
export const TURN_DETAIL_LIMIT = 24000;
// Shared projection for live IPC and stored history. Never forward raw items,
// hidden reasoning, encrypted content, media payloads or tool-private metadata.
const toolTypes = new Set(['commandExecution', 'fileChange', 'mcpToolCall', 'dynamicToolCall', 'functionCallOutput', 'webSearch', 'imageView', 'imageGeneration', 'collabAgentToolCall', 'subAgentActivity']);

// Strip only desktop-supplied prefixes. Pasted examples further down a
// message, including fenced XML, must remain literal text.
function withoutContext(value, quotes) {
  let text = value;
  for (let i = 0; i < 24; i++) {
    const start = text.trimStart();
    let close;
    if (start.startsWith('<in-app-browser-context source="ambient-ui-state"')) close = '</in-app-browser-context>';
    else if (start.startsWith('<external_codex_apps_open_page>')) close = '</external_codex_apps_open_page>';
    else if (/^# Response annotations:\s/.test(start) && start.includes('<response-annotations>')) close = '</response-annotations>';
    else break;
    const end = start.indexOf(close);
    if (end < 0) break;
    if (quotes && close === '</response-annotations>') {
      const json = start.slice(start.indexOf('<response-annotations>') + '<response-annotations>'.length, end);
      try {
        const annotations = JSON.parse(json);
        if (Array.isArray(annotations)) for (const annotation of annotations) {
          if (quotes.length === 8) break;
          if (typeof annotation?.text === 'string' && annotation.text.trim()) quotes.push(annotation.text.slice(0, 1200));
        }
      } catch { /* A malformed annotation must never expose its source metadata. */ }
    }
    text = start.slice(end + close.length).trimStart().replace(/^#{1,6}\s*My request:\s*/, '');
  }
  return text;
}

export function userText(input, quotes) {
  return withoutContext((Array.isArray(input) ? input : []).filter(part => ['text','input_text','inputText'].includes(part?.type) && typeof part.text === 'string').map(part => part.text).join('\n'), quotes);
}
export function acceptedUserItem(item) {
  if (item.type === 'steeringUserMessage') return item.status === 'accepted';
  return item.type === 'userMessage' && (item.status == null || item.status === 'accepted' || item.status === 'completed');
}
function userRow(id, input, clientMessageId) {
  const quotes = [], text = userText(input, quotes);
  return { id, ...(clientMessageId ? { clientMessageId } : {}), type: 'user', text,
    ...(quotes.length ? { quotes } : {}), files: messageFiles(text, input) };
}
export function turnInput(turn, timeline = turnTimeline(turn.items)) {
  const messages = timeline.filter(item => item.type === 'user').map(item => item.text).filter(Boolean);
  return messages.length ? messages.join('\n\n') : userText(turn.params?.input);
}
export function turnMessages(turn, threadId) {
  const timeline = turnTimeline(turn.items, threadId, turn.turnId ?? turn.id);
  return { timeline, input: turnInput(turn, timeline),
    agentMessages: timeline.filter(row => row.type === 'message').map(row => row.text) };
}

// Native sends return as a self-addressed delegation, wrapped in {text,
// truncated} on the live connection and stored as a string on disk. Treat
// only a complete envelope for this exact thread as an incoming prompt.
export function nativePrompt(item, threadId) {
  if (!threadId || item.type !== 'functionCallOutput' || item.namespace !== 'codex_app'
      || item.name !== 'send_message_to_thread' || (item.kind != null && item.kind !== 'delegation')
      || (item.status != null && item.status !== 'completed') || item.success === false
      || item.output?.truncated || item.output?.success === false) return;
  const raw = typeof item.output === 'string' ? item.output : item.output?.text;
  // Each character of a 16k prompt can occupy six characters as an XML entity.
  if (typeof raw !== 'string' || raw.length > 6 * 16000 + 1024) return;
  const match = /^<codex_delegation>\s*<source_thread_id>([^<]+)<\/source_thread_id>\s*<input>([\s\S]*)<\/input>\s*<\/codex_delegation>\s*$/.exec(raw);
  if (match?.[1] !== threadId) return;
  // Decode only the verified input as plain text. A single pass preserves
  // literal entities in the user's answer (e.g. &amp;lt; stays &lt;).
  const entities = {amp:'&',lt:'<',gt:'>',quot:'"',apos:"'","#39":"'","#x27":"'"};
  const text = match[2].replace(/&(amp|lt|gt|quot|apos|#39|#x27);/g,(_,name)=>entities[name]);
  if (text.length <= 16000 && text.trim()) return text;
}

function actionLabel(action) {
  const raw = action.type === 'search' ? action.query : action.path || action.name;
  if (typeof raw !== 'string') return;
  const label = action.type === 'search' ? raw : raw.replace(/[\\/]+$/, '').split(/[\\/]/).at(-1);
  return label.trim().replace(/\s+/gu, ' ').slice(0, 80).replace(/[\uD800-\uDBFF]$/, '') || undefined;
}

// Agent paths and thread ids are desktop-only. Send the formatted leaf and
// a small, stable palette index, never the parent hierarchy or the id.
function agentBadge(item) {
  const path = item.agentPath;
  if (typeof path !== 'string' || !/^\/?root(?:\/[\p{L}\p{N}_ -]{1,80})+\/?$/u.test(path)) return {};
  const leaf = path.split('/').findLast(part => part && part !== 'root');
  const name = leaf?.replace(/[_ -]+/g, ' ').trim().toLowerCase();
  if (!name) return {};
  const badge = { agentName: name.charAt(0).toUpperCase() + name.slice(1) };
  if (typeof item.agentThreadId === 'string' && item.agentThreadId.length > 0 && item.agentThreadId.length <= 128) {
    let hash = 0;
    for (let i = 0; i < item.agentThreadId.length; i++)
      hash = (hash * 31 + item.agentThreadId.charCodeAt(i)) % 2147483647;
    badge.agentAvatar = hash % 28;
  }
  return badge;
}

function publicTitle(value, limit = 160) {
  if (typeof value !== 'string' || value.length > limit || /[\r\n\u2028\u2029]/u.test(value)) return;
  return value.trim().replace(/\s+/gu, ' ') || undefined;
}

function runningTitles(item) {
  let args = item.arguments ?? item.argumentsPreview;
  if (typeof args === 'string') {
    try { args = args.length <= 4096 ? JSON.parse(args) : null; }
    catch { return; }
  }
  const labels = args?.labels;
  if (labels != null) {
    if (!Array.isArray(labels) || ![2,3].includes(labels.length) || !labels.every(s=>publicTitle(s,50))) return;
    const suffix = labels.length === 3 ? ' ' + labels[2].trim() : '';
    const summary = publicTitle(labels[0].trim() + suffix, 50);
    const past = publicTitle(labels[1].trim() + suffix, 50);
    return summary && past ? { summary, past } : undefined;
  }
  const summary = publicTitle(args?.summary, 50);
  const past = publicTitle(args?.past, 50);
  return summary && (args.past == null || past) ? { summary, past } : undefined;
}

export function turnTimeline(items = [], threadId, turnId) {
  // Desktop keeps accepted steering text in a separate item, with input rather
  // than content. A later canonical user item may replace the optimistic one.
  const canonicalUsers = items.filter(item => item?.type === 'userMessage');
  let budget = TURN_DETAIL_LIMIT;
  // Group by public activity boundaries without retaining phase identifiers,
  // objective text or any private metadata on the wire.
  const agentIndexes = new Map();
  let group = 0, previousPhase, titles;
  function section(item) {
    if (!['commandExecution','fileChange','webSearch','mcpToolCall','dynamicToolCall'].includes(item.type)) return {};
    const phase = item.activityPhase?.id ?? item.pendingObjectiveId ?? null;
    if (previousPhase !== undefined && phase !== previousPhase) { group++; titles = undefined; }
    previousPhase = phase;
    // Desktop's public phase labels are sibling strings. The pending
    // objective itself and internal reasoning are never display labels.
    const { summary, past } = item.activityPhase ?? {};
    const completed = item.status === 'completed' || Number.isFinite(item.completedAtMs);
    const label = (completed && publicTitle(past)) || publicTitle(summary)
      || (completed && titles?.past) || titles?.summary;
    return { ...(group ? { activityGroup: group } : {}), ...(label ? { activityLabel: label } : {}) };
  }
  const clip = (value, limit, row) => {
    if (value == null) return '';
    if (budget <= 0) { row.truncated = true; return ''; }
    const string = typeof value === 'string' ? value : JSON.stringify(value);
    const count = Math.min(limit, Math.max(0, budget)); budget -= Math.min(string.length, count);
    if (string.length > count) row.truncated = true;
    return string.slice(0, count);
  };
  const textContent = value => typeof value === 'string' ? value : Array.isArray(value)
    ? value.filter(block => ['text','input_text','inputText'].includes(block?.type) && typeof block.text === 'string').map(block => block.text).join('\n') : '';
  return items.flatMap((item, index) => {
    if (!item || typeof item !== 'object') return [];
    if (['userMessage', 'steeringUserMessage'].includes(item.type) ||
        (item.type === 'agentMessage' && item.phase !== 'commentary')) titles = undefined;
    // The desktop consumes summary updates as labels for the following
    // activity. Do not render the internal call or other argument fields.
    if (['mcpToolCall', 'dynamicToolCall', 'functionCallOutput'].includes(item.type)
        && (item.tool || item.name) === 'update_running_summary') {
      group++;
      titles = !item.namespace || item.namespace === 'codex_app' ? runningTitles(item) : undefined;
      previousPhase = item.activityPhase?.id ?? item.pendingObjectiveId;
      return [];
    }
    if (item.type === 'functionCallOutput' && item.namespace === 'codex_app' && item.name === 'send_message_to_thread') {
      const text = nativePrompt(item, threadId);
      if (text) {
        titles = undefined;
        return [{ id: item.id || 'native:' + index, type: 'user', text, files: messageFiles(text) }];
      }
      // Do not forward another conversation's envelope or an incomplete input.
      return [{ id: item.id || 'tool:' + index, type: 'tool', toolType: item.type, ...section(item), title: item.name,
        status: item.status || 'completed', input: '', output: '' }];
    }
    // The phone renders structured replies as confirmed answers. Keep an
    // unaccepted response out of that projection without hiding ordinary drafts.
    if ((item.type === 'userMessage' || item.type === 'steeringUserMessage') && !acceptedUserItem(item)
        && userText(item.content || item.input).trimStart().startsWith('<send_user_message_question_reply>')) return [];
    if (item.type === 'userMessage') return [userRow(item.id || `user:${index}`, item.content, item.clientId)];
    if (item.type === 'steeringUserMessage') {
      const replaced = canonicalUsers.some(user =>
        (item.serverUserMessageId && user.id === item.serverUserMessageId) ||
        (item.clientUserMessageId && user.clientId === item.clientUserMessageId) ||
        (item.serverClientUserMessageId && user.clientId === item.serverClientUserMessageId));
      return replaced ? [] : [userRow(item.id || `steer:${index}`, item.input, item.serverClientUserMessageId || item.clientUserMessageId)];
    }
    if (item.type === 'agentMessage') {
      const questions = (Array.isArray(item.questions) ? item.questions : [])
        .filter(q => typeof q?.title === 'string').map(q => {
          const options = [], descriptions = [];
          for (const option of Array.isArray(q.options) ? q.options : []) {
            const label = typeof option === 'string' ? option : option?.label;
            if (typeof label !== 'string' || !label.trim()) continue;
            options.push(label);
            descriptions.push(typeof option?.description === 'string' ? option.description : '');
          }
          // History consumers expect a string array. Keep optional descriptions
          // aligned with its filtered labels for the live response form.
          return {title:q.title, options,
            ...(descriptions.some(Boolean) ? {optionDescriptions:descriptions} : {}),
            ...(typeof q.placeholder === 'string' ? {placeholder:q.placeholder} : {}),
            ...(typeof q.header === 'string' ? {header:q.header} : {}),
            ...(typeof q.isOther === 'boolean' ? {isOther:q.isOther} : {}),
            ...(typeof q.isSecret === 'boolean' ? {isSecret:q.isSecret} : {})};
        });
      const text = typeof item.text === 'string' && item.text || questions.map(q => q.title).join('\n\n');
      return [{ id: item.id || `message:${index}`, type: 'message', text, phase: item.phase,
        ...(item.delivery === 'async' || questions.length ? { delivery: 'async' } : {}),
        ...(Number.isFinite(item.completedAtMs) ? { completedAtMs: item.completedAtMs } : {}),
        ...(questions.length ? { questions } : {}), files: messageFiles(text) }];
    }
    if (item.type === 'subAgentActivity') {
      const action = ['started', 'interacted', 'completed', 'interrupted', 'failed', 'stopped', 'unavailable'].includes(item.kind) ? item.kind : undefined;
      const label = ({ started: '启动子代理', interacted: '与子代理交互', completed: '子代理已完成',
        interrupted: '子代理已中断', failed: '子代理未成功', stopped: '子代理已停止', unavailable: '子代理不可用' })[action];
      const key = [item.agentThreadId, item.agentPath].find(value => typeof value === 'string' && value.trim());
      if (key && !agentIndexes.has(key)) agentIndexes.set(key, agentIndexes.size + 1);
      return [{ id: item.id || `tool:${index}`, type: 'tool', toolType: item.type, ...agentBadge(item), title: label || '子代理活动',
        ...(action ? { action } : {}), ...(key ? { agentIndex: agentIndexes.get(key) } : {}),
        status: 'completed', input: '', output: '' }];
    }
    if (!toolTypes.has(item.type)) return [];
    const row = { id: item.id || `tool:${index}`, type: 'tool', toolType: item.type, ...section(item),
      status: item.status || (item.type === 'functionCallOutput' ? 'completed' : ''),
      title: String(item.tool || item.name || ({ commandExecution: '执行命令', fileChange: '修改文件', webSearch: '搜索网页', imageView: '查看图片', imageGeneration: '生成图片' }[item.type]) || '工具调用').slice(0,120) };
    if (item.type === 'imageView' || item.type === 'imageGeneration') {
      const ref = imageEventReference({...item, id:row.id}, threadId, turnId);
      // Byte access stays behind the existing authorized /v1/file lookup.
      // Do not put result data, raw output, or tool arguments in the JSON.
      if (item.type === 'imageGeneration' && item.savedPath == null && !item.failure) row.imagePathOmitted = true;
      return [{...row, status:row.status || 'completed', input:'', output:'', files:ref ? [ref] : []}];
    }
    if (item.type === 'commandExecution' && Array.isArray(item.commandActions)) {
      // Prefer the desktop's classification to guessing from shell text.
      const action = item.commandActions[0]?.type;
      if (['read', 'search', 'listFiles'].includes(action) && item.commandActions.every(a => a?.type === action)) {
        row.action = action;
        // Multiple command actions have a count instead of a single target.
        const label = item.commandActions.length === 1 && actionLabel(item.commandActions[0]);
        if (label) row.actionLabel = label;
        row.actionCount = action === 'read'
          ? new Set(item.commandActions.map((a,i) => a.path || a.name || i)).size
          : item.commandActions.length;
        row.title = { read: '读取文件', search: '搜索内容', listFiles: '列出目录' }[action];
      }
    }
    if (item.type === 'fileChange' && Array.isArray(item.changes))
      row.actionCount = new Set(item.changes.map((change,i) => change?.path || i)).size;
    let input = item.command || item.arguments || item.query || item.path || '';
    if (item.type === 'fileChange') input = (item.changes || []).slice(0,12).map(change => `${change.path || ''}\n${String(change.diff || '').slice(0,4000)}`).join('\n\n');
    row.input = clip(input, TOOL_DETAIL_LIMIT, row);
    if(item.type==='fileChange')row.files=(item.changes||[]).slice(0,24).flatMap(change=>{const ref=fileReference(change.path);return ref?[{...ref,diff:clip(change.diff,TOOL_DETAIL_LIMIT,row)}]:[];});
    // read_thread wraps command output in { text, truncated }. Only read
    // this known shape, never serialize arbitrary tool response metadata.
    const nativeOutput = item.type === 'commandExecution' && typeof item.output?.text === 'string';
    if (item.commandTruncated || (nativeOutput && item.output.truncated)) row.truncated = true;
    const output = item.aggregatedOutput ?? (nativeOutput ? item.output.text : textContent(item.contentItems));
    row.output = clip(output || textContent(item.output) || textContent(item.result?.content) || item.error?.message || '', TOOL_DETAIL_LIMIT, row);
    if (Number.isInteger(item.exitCode)) row.exitCode = item.exitCode;
    return [row];
  });
}
