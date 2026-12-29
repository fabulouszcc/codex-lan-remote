import { execFile } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const mac = fileURLToPath(new URL('../scripts/read-prediction-macos.swift',import.meta.url));
const windows = fileURLToPath(new URL('../scripts/read-prediction-windows.ps1',import.meta.url));
const controls = /[\p{Cc}\u200b\u200e\u200f\u2028-\u202e\u2066-\u2069\ufeff]/u;

// Only use public text from the last reply, never user input, tool output,
// reasoning or a previous reply when the latest item is a question.
function finalReply(turn) {
  if (Array.isArray(turn?.items) || Array.isArray(turn?.timeline)) {
    const item = (turn.items ?? turn.timeline).findLast(row =>
      ['agentMessage','message','contextCompaction','userMessage','user'].includes(row?.type));
    if (!['agentMessage','message'].includes(item?.type) || item.delivery === 'async' ||
        item.questions?.length || item.phase === 'commentary') return;
    return item.text;
  }
  return turn?.agentMessages?.at(-1);
}

// Native snapshots are rebuilt when unrelated metadata changes. A new JS
// object is not a new turn. Only keep the result for the exact same reply
// on the same live subscription. No transcript or credentials go to disk.
export function predictionGuard(turn, eligibleTurn) {
  const id = turn.turnId, reply = finalReply(turn);
  return () => {
    const next = eligibleTurn();
    return !!next && next.turnId === id && finalReply(next) === reply;
  };
}

export function predictionAnchors(turn) {
  const text = finalReply(turn);
  if (typeof text !== 'string' || !text || text.length > 128000) return [];
  const unique = new Map();
  const add = str => {
    const value = str.trim();
    if (value.length < 8 || value.length > 160 || controls.test(value) ||
        !/[\p{L}\p{N}]/u.test(value) || /[<>]/u.test(value)) return;
    unique.set(value,!unique.has(value));
  };
  let fence;
  for (let line of text.replace(/<!--[\s\S]*?(?:-->|$)/gu,'').split(/[\n\r\u2028\u2029]/u)) {
    const mark = line.trim().match(/^(`{3,}|~{3,})/u)?.[1];
    if (fence) { if (mark?.startsWith(fence)) fence = undefined; continue; }
    if (mark) { fence = mark; continue; }
    if (line.length > 4096 || /^\s*(?:\||::|<)/u.test(line)) continue;
    line = line.trim().replace(/^(?:#{1,6}|[-*+>]|\d+[.)])\s+/u,'')
      .replace(/!\[[^\]]*\]\([^)]*\)/gu,'')
      .replace(/\[([^\]]+)\]\((?:<[^>]*>|[^)]*)\)/gu,'$1')
      .replace(/https?:\/\/[^\s]+/gu,'').trim();
    // Depending on the renderer, emphasis and inline code may split one
    // paragraph across multiple accessible text nodes.
    const pieces = line.split(/\*\*|__|~~|`+/u);
    const plain = pieces.join('').trim();
    const sentences = plain.split(/(?<=[。！？!?；]|\.\s)/u);
    // Match short runs before the whole line so a single paragraph with
    // two sentences can be verified without counting overlapping matches.
    const fragments = sentences.length > 1 ? sentences : pieces;
    for (const piece of fragments) if (piece.trim() !== plain) add(piece);
    add(plain);
  }
  const anchors = [...unique].filter(([,once]) => once).slice(-48).map(([text]) => text);
  // A single unformatted sentence can still supply two non-overlapping
  // fragments. Don't split surrogate pairs or accept repeated boilerplate.
  if (anchors.length === 1) {
    const chars = Array.from(anchors[0]), half = Math.floor(chars.length/2);
    if (half >= 12) {
      const parts = [chars.slice(0,half),chars.slice(half)].map(s=>s.join('').trim());
      const [left,right] = parts.map(s=>s.replace(/\s/gu,''));
      if (left !== right && [left,right].every(s=>s.length>=8 && /[\p{L}\p{N}]/u.test(s))) return parts;
    }
  }
  return anchors;
}

const placeholder = /^(?:和\s*Codex\s*一起工作|使用\s*ChatGPT\s*工作|向\s*Codex\s*下达任意指令|提出后续变更要求|要求提供后续变更或\s*@\s*提及智能体|可向\s*(?:Codex|ChatGPT)\s*询问任何问题.*|处理中|发送消息以唤醒\s*(?:Codex|ChatGPT)|描述你的任务以生成(?:套餐|计划)|描述你的目标，并设定可衡量的预期成果，以取得最佳效果|Work with (?:Codex|ChatGPT)|Do anything|Working|Ask ChatGPT|Ask for follow-up changes|Send a message to wake (?:Codex|ChatGPT) up|Describe your task to generate a plan|Describe your goal, define measurable outcomes for best results)[.。…]*$/iu;

const hint = /(?:按\s*(?:Tab|空\s*格)\s*[键鍵]?\s*接\s*受|(?:Press\s+)?(?:Tab|Space)\s+to\s+accept)/iu;
const trailingHint = new RegExp(hint.source+'$','iu');
export function predictionText(raw) {
  if (typeof raw !== 'string' || raw.length > 512) return;
  const rows = raw.split(/\r?\n/u);
  if (rows.length > 6 || rows.some(row => controls.test(row))) return;
  // OCR line breaks come from wrapping in the desktop window. Do not
  // introduce spaces inside Chinese words when reflowing on a phone.
  const value = rows.map(s=>s.trim()).filter(Boolean).reduce((left,right)=>{
    const join = /[\p{Script=Han}，。！？、；：]$/u.test(left) && /^[\p{Script=Han}，。！？、；：]/u.test(right);
    return left + (left && !join ? ' ' : '') + right;
  },'').replace(trailingHint,'').trim();
  if (value.length < 2 || !/[\p{L}\p{N}]/u.test(value) || placeholder.test(value) || hint.test(value) ||
      /^(?:[/$!<`]|::|\[\$)/u.test(value) || /(?:\.\.\.|…)$/u.test(value)) return;
  return value;
}

function execute(file, args, signal, input, timeout = 10000) {
  return new Promise((resolve,reject) => {
    const child = execFile(file,args,{encoding:'utf8',windowsHide:true,timeout,signal,maxBuffer:16384},
      (error,stdout) => error ? reject(error) : resolve(stdout));
    child.stdin?.on('error',reject);
    child.stdin?.end(input);
  });
}

// No shell, conversation text in argv, disk images, or unsanitized errors.
// A helper can only return the text of one strictly identified prediction.
export async function readPrediction(input,signal) {
  const body = JSON.stringify(input)+'\n';
  let line;
  if (process.platform === 'darwin') {
    await execute('/usr/bin/xcode-select',['-p'],signal,undefined,1500);
    line = await execute('/usr/bin/xcrun',['swift',mac],signal,body);
  } else if (process.platform === 'win32') {
    line = await execute('powershell.exe',['-NoProfile','-NonInteractive','-File',windows],signal,body);
  } else return {};
  const value = JSON.parse(line.trim());
  return value && Object.keys(value).length === 1 && typeof value.text === 'string' ? value : {};
}

// One foreground desktop editor. Only a selected phone GET leases a read.
// After the initial burst, a *new* phone poll must authorize each retry.
export class DesktopPredictions {
  constructor({read = readPrediction, delays = [900,2500,6500], retryMs = 8000,
               now = Date.now} = {}) {
    this.read = read;
    this.delays = delays;
    this.retryMs = retryMs;
    this.now = now;
    this.recent = new Map();
  }
  stop() {
    const job = this.job;
    if (!job) return;
    this.job = undefined;
    clearTimeout(job.timer);
    clearTimeout(job.expiry);
    job.controller.abort();
  }
  clear() {
    this.stop();
    this.recent.clear();
  }
  select(id,refresh = false) {
    // A reselect after reconnecting the phone must not discard an offer
    // when the desktop is now displaying a different conversation.
    if (this.job && (this.job.id !== id || (refresh && !this.job.offer))) this.stop();
  }
  invalidate() {
    if (this.job && !this.job.current()) this.stop();
    for (const [id,entry] of this.recent) if (!entry.current()) this.recent.delete(id);
  }
  remember(job) {
    // One verified suggestion per live subscription. A dropped desktop
    // connection, revoked access or new turn invalidates the entry.
    if (this.recent.size >= 24) this.recent.delete(this.recent.keys().next().value);
    this.recent.set(job.id,{offer:job.offer,current:job.current});
  }
  observe({id,turn,title,current,changed}) {
    this.invalidate();
    if (!this.job) {
      const job = this.job = {id,current,controller:new AbortController(),
        offer:this.recent.get(id)?.offer};
      const anchors = job.offer ? [] : predictionAnchors(turn);
      // Don't retry an ambiguous answer on every snapshot.
      if (!job.offer && anchors.length >= 2 && this.delays.length) {
        let backoff = this.retryMs;
        const schedule = (n = 0) => {
          job.next = undefined;
          job.timer = setTimeout(async () => {
            if (this.job !== job || !current()) return;
            let result, failed = false;
            try { result = await this.read({title,anchors},job.controller.signal); }
            catch { failed = true; } // Skip the burst if the helper itself is unavailable.
            if (this.job !== job || !current()) return;
            const text = predictionText(result?.text);
            if (!text) {
              if (!failed && n+1 < this.delays.length) schedule(n+1);
              else {
                job.next = this.now()+backoff;
                backoff = Math.min(backoff*2,40000);
              }
              return;
            }
            job.offer = {turnId:turn.turnId,text};
            this.remember(job);
            changed();
          },this.delays[n] ?? 0);
          job.timer.unref();
        };
        job.retry = () => schedule(this.delays.length);
        schedule(0);
      }
    }
    const job = this.job;
    if (job.next !== undefined && this.now() >= job.next) job.retry();
    clearTimeout(job.expiry);
    job.expiry = setTimeout(() => { if (job === this.job) this.stop(); },45000);
    job.expiry.unref();
    return job.offer;
  }
}
