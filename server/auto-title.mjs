import { turnMessages } from './turn-timeline.mjs';

export const DEFAULT_CHAT_TITLE = '新聊天';

// Only the first visible user message is a source for the title. In particular,
// never use assistant replies, command output or a delegation from another chat.
export function firstTurnTitle(turn, threadId) {
  if (turn?.status !== 'completed') return '';
  const {timeline} = turnMessages(turn,threadId);
  const first = timeline.find(row=>row.type==='user');
  if (!first) return '';
  let text = first.text.trim();
  if (/^# Files (?:mentioned|pasted) by the user:/.test(text)) {
    const request = /^## My request:[ \t]*$/m.exec(text);
    text = request ? text.slice(request.index + request[0].length).trim() : '';
  }
  if (!text && first.files?.[0]?.name) text = '查看 ' + first.files[0].name;
  if (/^(?:<|\x60\x60\x60|~~~|\{\s*"|-----BEGIN )/.test(text)) return '';
  let title = text.slice(0,4096)
    .replace(/^\[\$([^\]\n]+)\]\(<[^>\n]+>\)/u, '$1')
    .replace(/^(?:\$[\p{L}\p{N}_.:-]+\s+)(?=\S)/u,'')
    .replace(/!?\[([^\]\n]+)\]\((?:<[^>\n]+>|[^)\n]+)\)/g,'$1')
    .replace(/^(?:#{1,6}|[-*])\s+/, '')
    .split(/[\r\n。！？；]|[.!?;](?=\s|$)/,1)[0]
    .replace(/(?:https?:\/\/|file:\/\/|[a-z]:[\\/]|\/(?:Users|home|private|tmp)\/)\S+/gi,'')
    .replace(/[\x00-\x1f\x7f\x60\u202a-\u202e\u2066-\u2069]/g,'')
    .replace(/^(?:请你?|麻烦你?|能不能|能否)?(?:帮我|帮忙|给我|为我)\s*/,'')
    .replace(/^(?:请你?|麻烦你?)\s*/, '')
    .replace(/^(检查|修复|查看|分析|优化|整理|总结|调整|解释|设计|写|改)一下/,'$1')
    .replace(/\s+/gu,' ').trim().replace(/[，,、:：\s]+$/,'');
  if (!title || /(?:密码|口令|密钥|验证码|password|api[_ -]?key|token)\s*[:=：]|\b(?:Bearer\s+|sk-|gh[pousr]_)[\w-]{8,}/i.test(title)) return '';
  const chars = [...title];
  if (chars.length > 36) {
    title = chars.slice(0,36).join('');
    const boundary = title.search(/[\s，,、:：][^\s，,、:：]*$/);
    if (boundary >= 18) title = title.slice(0,boundary);
  }
  return title.trim();
}

// The live connection may only show the latest turn after a reconnect.
// Select the earliest persisted turn independently. No resume, ownership
// change, or extra model request is needed for this metadata operation.
export async function applyFirstTurnTitle(request, threadId, current) {
  if (!current()) return;
  const page = await request('thread/turns/list',{threadId,limit:1,sortDirection:'asc',itemsView:'full'});
  if (!current()) return;
  const turn = page?.data?.[0];
  if (!turn || turn.status === 'inProgress' || (turn.status === 'completed' && !turn.items?.length))
    throw Error('首轮尚未保存');
  const name = firstTurnTitle(turn,threadId);
  if (!name || name === DEFAULT_CHAT_TITLE) return;
  const {thread} = await request('thread/read',{threadId,includeTurns:false});
  if (thread?.id !== threadId || !current()) return;
  // Desktop has no conditional rename. Check the original placeholder and
  // local eligibility immediately before writing, including on every retry.
  if (thread.name !== DEFAULT_CHAT_TITLE) return thread.name || undefined;
  await request('thread/name/set',{threadId,name});
  return name;
}
