import { activeTurn } from './thread-state.mjs';
import { acceptedUserItem, nativePrompt, userText } from './turn-timeline.mjs';

// Only the live turn may own pending controls. Some desktop snapshots
// retain resolved requests or include items from a previous turn.
export function liveRequests(state) {
  const turn = activeTurn(state);
  if (!turn || !Array.isArray(state.requests) || !state.requests.length) return [];
  const completed = new Set((turn.items || []).filter(item => item.type === 'userInputResponse' &&
    item.completed === true).map(item => String(item.requestId)));
  return state.requests.filter(request => {
    const params = request?.params || {}, id = request?.id ?? request?.requestId;
    return (Number.isInteger(id) || (typeof id === 'string' && id.length > 0))
      && !request.completed && !completed.has(String(id))
      && (!request.threadId || request.threadId === state.id)
      && (!request.turnId || request.turnId === turn.turnId)
      && (!params.threadId || params.threadId === state.id)
      && (!params.turnId || params.turnId === turn.turnId)
      && (!params.itemId || turn.items?.some(item => item.id === params.itemId)
        || (params.turnId === turn.turnId && promptKinds.has(request.method || request.type)));
  });
}

const promptKinds = new Set(['item/tool/requestUserInput', 'tool/requestUserInput', 'requestUserInput', 'item/tool/requestOptionPicker']);

function questionFields(q, id, allowOther) {
  if (!q || typeof q !== 'object') return [];
  const title = [q.title,q.question,q.prompt,q.header,q.placeholder]
    .find(value => typeof value === 'string' && value.trim());
  const options = (Array.isArray(q.options) ? q.options : []).flatMap((o,i) => {
    const label = typeof o === 'string' ? o : o?.label;
    const description = o?.description ?? q.optionDescriptions?.[i];
    return typeof label === 'string' && label.trim() ? [{
      label, description: typeof description === 'string' ? description : ''
    }] : [];
  });
  if (!title && (!options.length || allowOther)) return [];
  return [{ id, title:title || '请选择一项', options,
    isOther: typeof q.isOther === 'boolean' ? q.isOther : allowOther, isSecret: q.isSecret === true,
    ...(typeof q.header === 'string' ? { header: q.header } : {}),
    ...(typeof q.placeholder === 'string' ? { placeholder: q.placeholder } : {}) }];
}

const replyStart = '<send_user_message_question_reply>';
const replyEnd = '</send_user_message_question_reply>';

// Validate the whole reply before accepting any of its fields. Older user
// messages can omit the title, but a delegation must echo the submitted title.
export function questionReplies(text, {delegation = false} = {}) {
  if (typeof text !== 'string') return [];
  const value = text.trim();
  if (!value.startsWith(replyStart) || !value.endsWith(replyEnd)) return [];
  try {
    const parsed = JSON.parse(value.slice(replyStart.length, -replyEnd.length));
    if (delegation && !Array.isArray(parsed)) return [];
    const rows = Array.isArray(parsed) ? parsed : [parsed];
    const seen = new Set();
    for (const row of rows) {
      if (typeof row?.questionItemId !== 'string' || typeof row.answer !== 'string' || !row.answer.trim()
          || ((delegation || Object.hasOwn(row,'question')) && (typeof row.question !== 'string' || !row.question.trim()))
          || (delegation && Object.keys(row).length !== 3)) return [];
      const key = JSON.parse(row.questionItemId);
      if (!Array.isArray(key) || key.length !== 3 || key[0] !== 'request_user_input_async'
          || typeof key[1] !== 'string' || !key[1] || !Number.isSafeInteger(key[2]) || key[2] < 0) return [];
      row.questionItemId = JSON.stringify(key);
      if (seen.has(row.questionItemId)) return [];
      seen.add(row.questionItemId);
    }
    return rows;
  } catch { return []; }
}

export function acceptedQuestionReplies(item, threadId, turnId) {
  if ((item.threadId != null && item.threadId !== threadId) || (item.turnId != null && item.turnId !== turnId)) return [];
  if (item.type === 'functionCallOutput') return questionReplies(nativePrompt(item,threadId), {delegation:true});
  return acceptedUserItem(item) ? questionReplies(userText(item.content || item.input)) : [];
}

export function pendingQuestions(state, storedTurn, requests = liveRequests(state)) {
  const active = activeTurn(state);
  if (!active) return [];
  const rows = [];
  for (const request of requests) {
    const kind = request.method || request.type;
    if (!promptKinds.has(kind)) continue;
    const params = request.params || {}, id = request.id ?? request.requestId;
    const raw = Array.isArray(params.questions) ? params.questions : [params];
    // Option pickers have a different reply protocol. Missing question IDs
    // also preclude sending a valid tool/requestUserInput result.
    const validId = q => typeof q?.id === 'string' && !!q.id;
    const readOnly = kind === 'item/tool/requestOptionPicker' || !raw.every(validId);
    const questions = raw.flatMap((q,i) => questionFields(q, validId(q) ? q.id : String(i), false));
    if (questions.length) rows.push({ id, kind:'native', turnId:active.turnId, questions,
      ...(readOnly || questions.length !== raw.length ? { readOnly:true } : {}) });
  }
  const metadata = new Map();
  if (storedTurn?.id === active.turnId) for (const row of storedTurn?.timeline || []) {
    if (row.type === 'message' && row.delivery === 'async' && row.id) metadata.set(row.id, row.questions);
  }
  const unanswered = new Map();
  for (const item of active.items || []) {
    if (item.type !== 'agentMessage') {
      if (!unanswered.size) continue;
      for (const reply of acceptedQuestionReplies(item, state.id, active.turnId)) {
        const field = unanswered.get(reply.questionItemId);
        if (field && (reply.question === undefined || field.title === reply.question)) unanswered.delete(field.id);
      }
      continue;
    }
    if (!item.id || (item.threadId != null && item.threadId !== state.id)
        || (item.turnId != null && item.turnId !== active.turnId)) continue;
    const raw = item.questions?.length ? item.questions : metadata.get(item.id);
    if (!Array.isArray(raw)) continue;
    const questions = raw.flatMap((q, i) => {
      const id = JSON.stringify(['request_user_input_async', item.id, i]);
      return questionFields(q, id, true);
    });
    for (const q of questions) unanswered.set(q.id,q);
    if (questions.length) rows.push({ id:item.id, kind:'async', turnId:active.turnId, questions });
  }
  for (const row of rows) {
    if (row.kind === 'async') row.questions = row.questions.filter(q=>unanswered.has(q.id));
  }
  return rows.filter(row=>row.questions.length);
}

// Never relay raw permissions, URLs, tool arguments or credentials.
export function pendingAttention(state, questions = pendingQuestions(state), approvals = [], requests = liveRequests(state)) {
  const active = activeTurn(state);
  if (!active) return [];
  const titles = new Map([
    ['item/permissions/requestApproval','Codex 需要您在电脑上授权'],
    ['mcpServer/elicitation/request','Codex 工具需要您确认'],
    ['item/tool/requestOptionPicker','Codex 等待您完成选择'],
    ['item/commandExecution/requestApproval','Codex 等待命令审批'],
    ['item/fileChange/requestApproval','Codex 等待文件审批'],
  ]);
  const rows = [], add = (id,kind,title) => rows.push({id,kind,title,turnId:active.turnId,
    message:'请在电脑 Codex 中查看并处理此请求。'});
  let input = !!questions.length, approval = !!approvals.length;
  for (const request of requests) {
    const kind = request.method || request.type, id = request.id ?? request.requestId;
    if (promptKinds.has(kind)) {
      input = true;
      if (!questions.some(q => q.kind === 'native' && q.id === id)) add(id,kind,titles.get(kind) || 'Codex 等待您输入');
    } else if (titles.has(kind) && !approvals.some(r => r.id === id)) {
      approval = true;
      if (kind === 'mcpServer/elicitation/request') input = true;
      add(id,kind,titles.get(kind));
    }
  }
  const status = state.threadRuntimeStatus;
  const flags = status?.type === 'active' && Array.isArray(status.activeFlags) ? status.activeFlags : [];
  if (!input && flags.includes('waitingOnUserInput')) add('waitingOnUserInput','waitingOnUserInput','Codex 等待您输入或选择');
  if (!approval && flags.includes('waitingOnApproval')) add('waitingOnApproval','waitingOnApproval','Codex 等待您审批');
  return rows;
}

export function validateAnswers(request, answers) {
  if (!answers || typeof answers !== 'object' || Array.isArray(answers) || Object.keys(answers).length !== request.questions.length) throw Error('请回答全部问题');
  for (const q of request.questions) {
    const values = answers[q.id]?.answers;
    if (!Array.isArray(values) || values.length !== 1 || typeof values[0] !== 'string' || !values[0].trim() || values[0].length > 16000) throw Error('回答不能为空或过长');
    if (q.options.length && !q.isOther && !q.options.some(o => o.label === values[0])) throw Error('回答不在可选项中');
  }
  return Object.fromEntries(request.questions.map(q => [q.id, { answers: [...answers[q.id].answers] }]));
}
