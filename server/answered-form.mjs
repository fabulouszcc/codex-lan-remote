import { execFile } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { isDeepStrictEqual, promisify } from 'node:util';
import { getTurns } from './thread-state.mjs';
import { acceptedQuestionReplies, questionReplies } from './user-questions.mjs';

const execute = promisify(execFile);
const script = fileURLToPath(new URL('../scripts/dismiss-answered-macos.swift',import.meta.url));

// Never open an app, navigate a chat, or ask the user to grant Accessibility.
// Answer text is passed over stdin only. It never appears in command arguments.
async function runMacForm({thread, item, questions, title, answer}, mode, signal) {
  if (process.platform !== 'darwin' || !/^[0-9a-f-]{36}$/i.test(thread)
      || !/^call_[A-Za-z0-9_-]{8,120}$/.test(item)) return 'unavailable';
  const input = JSON.stringify({thread,item,questions,title,answer});
  if (Buffer.byteLength(input) > 64000) return 'invalid';
  // Check for developer tools first so xcrun cannot open an installation prompt.
  try { await execute('/usr/bin/xcode-select',['-p'],{timeout:1500,signal}); }
  catch { return 'unavailable'; }
  try {
    const result = execute('/usr/bin/xcrun',['swift',script,mode],{timeout:10000,maxBuffer:4096,signal});
    result.child.stdin?.on('error',()=>{});
    result.child.stdin?.end(input);
    return (await result).stdout.trim();
  } catch { return 'unknown'; }
}

export function dismissMacForm({thread,item,questions,title},signal) {
  return runMacForm({thread,item,questions,title},'--dismiss',signal);
}

// Only these explicit preflight failures mean the helper made no edit.
// Never delegate after a timeout or an unconfirmed submission.
export async function submitMacForm(form,signal) {
  if (!form.title?.trim() || !form.answer?.trim() || form.questions.length !== 1
      || form.questions[0].isSecret) return 'unavailable';
  const result = await runMacForm(form,'--submit',signal);
  if (['unavailable','invalid','hidden','no-match','changed-window'].includes(result)) return 'unavailable';
  return result === 'submitted' ? 'submitted' : 'unknown';
}

function forget(entry,job) {
  clearTimeout(job.expiry);
  clearTimeout(job.retry);
  job.controller.abort();
  if (entry.answerEcho?.get?.(job.item) !== job) return;
  entry.answerEcho.delete(job.item);
  if (!entry.answerEcho.size) delete entry.answerEcho;
}

export function clearAnswerEcho(entry) {
  if (entry.answerEcho instanceof Map) for (const job of entry.answerEcho.values()) forget(entry,job);
  delete entry.answerEcho;
}

// Only a mobile submission can arm a dismissal. Keep separate receipts for
// consecutive question cards, and expire them even when no new snapshot arrives.
export function trackAnswerEcho(entry,expected) {
  const {item, turnId, until, questions, text} = expected;
  if (!entry.id || !turnId || !item || !Number.isFinite(until) || until <= Date.now()
      || (expected.thread != null && expected.thread !== entry.id)
      || !Array.isArray(questions) || !questions.length || questions.some(q=>!q || q.isSecret)) return;
  const replies = questionReplies(text, {delegation:true});
  if (replies.length !== questions.length || replies.some((reply,i) =>
      JSON.parse(reply.questionItemId)[1] !== item || reply.question !== questions[i].title)) return;
  if (entry.answerEcho?.has?.(item)) return;
  const job = {thread:entry.id, turnId, item, until, replies, title:expected.title, attempts:0, controller:new AbortController(),
    questions:questions.map(q=>({title:q.title,options:(q.options || []).map(o=>typeof o === 'string' ? o : o.label)}))};
  if (!(entry.answerEcho instanceof Map)) entry.answerEcho = new Map();
  entry.answerEcho.set(item,job);
  job.expiry = setTimeout(()=>forget(entry,job), until-Date.now());
  job.expiry.unref();
}

// Only explicit, pre-click failures may retry. In particular, no-match can
// mean the card is already gone, and a timeout can occur after a successful
// click. Neither is a reason to press again or send another answer.
// Keep checking at a low rate up to the receipt deadline. A user reading
// on the phone can easily spend more than 11 seconds away from the Mac.
const retryDelays = [500, 1500, 3000, 6000, 10000];
async function dismissVisible(entry,job,dismiss) {
  job.running = true;
  try {
    const result = await dismiss({thread:job.thread,item:job.item,questions:job.questions,
      ...(job.title ? {title:job.title} : {})},job.controller.signal);
    const delay = retryDelays[Math.min(job.attempts++,retryDelays.length-1)];
    if (delay && ['hidden','changed-window'].includes(result) && entry.answerEcho?.get?.(job.item) === job
        && Date.now()+delay < job.until) {
      job.retry = setTimeout(()=>{
        job.retry = null;
        checkAnswerEcho(entry,undefined,dismiss);
      },delay);
      job.retry.unref();
      return;
    }
  } catch { /* Unknown outcome. Never repeat the operation. */ }
  finally { job.running = false; }
  forget(entry,job);
}

export function checkAnswerEcho(entry,turn,dismiss) {
  if (!entry.answerEcho) return;
  if (!(entry.answerEcho instanceof Map)) {
    const expected = entry.answerEcho;
    delete entry.answerEcho;
    trackAnswerEcho(entry,expected);
  }
  // A short turn may already be completed on the first poll after submission.
  const state = entry.store?.state;
  turn ??= getTurns(state).at(-1);
  for (const job of entry.answerEcho?.values() || []) {
    if (!dismiss || entry.ready === false || Date.now() >= job.until || job.thread !== entry.id
        || (state?.id && state.id !== job.thread) || turn?.turnId !== job.turnId
        || (turn.threadId && turn.threadId !== job.thread)
        || (turn.status && !['completed','inProgress'].includes(turn.status))) {
      forget(entry,job);
      continue;
    }
    const index = turn.items?.findIndex(item=>item.type==='agentMessage' && item.id===job.item
      && (item.threadId == null || item.threadId===job.thread) && (item.turnId == null || item.turnId===job.turnId)) ?? -1;
    if (index < 0) {
      forget(entry,job);
      continue;
    }
    let matched = false, resolved = false;
    for (let i=index+1; i<turn.items.length; i++) {
      const item = turn.items[i];
      const replies = acceptedQuestionReplies(item,job.thread,job.turnId);
      if (!replies.length) continue;
      if (item.type === 'functionCallOutput') {
        if (isDeepStrictEqual(replies,job.replies)) matched = true;
      } else if (replies.some(row=>job.replies.some(expected=>expected.questionItemId === row.questionItemId))) {
        // A real desktop reply owns the card, even if the phone also sent a delegation.
        resolved = true;
        break;
      }
    }
    if (resolved || (!matched && (job.running || job.retry))) forget(entry,job);
    else if (matched && !job.running && !job.retry) void dismissVisible(entry,job,dismiss);
  }
}
