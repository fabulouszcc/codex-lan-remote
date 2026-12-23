import { spawn, execFile } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { createInterface } from 'node:readline';

const swift = fileURLToPath(new URL('../scripts/read-activity-macos.swift',import.meta.url));
const title = value => typeof value === 'string' && value.length <= 160 &&
  !/[\x00-\x1f\u2028\u2029]/u.test(value) && value.trim();
const agent = row => row.toolType === 'subAgentActivity';
const image = row => row.toolType === 'imageView';
const regular = row => !agent(row) && !image(row);
const galleryLabel = /^(?:已查看\s*\d+\s*张图像|Viewed\s+\d+\s+images?)$/iu;

// The renderer can assign its own title after the native snapshot is sent.
// Only pair a header with a contiguous run bounded by verified visible text.
// All positions below are in the original timeline, never the reordered one.
export function activityAnchors(rows) {
  const positions = new Map();
  for (const [i,row] of rows.entries()) {
    if (!['message','user'].includes(row.type) || row.delivery === 'async' || row.questions?.length) continue;
    let text = row.text?.trim() || '';
    if (row.type === 'user' && /^# Files (?:mentioned|pasted) by the user:/.test(text))
      text = text.split(/^## My request:\s*/m)[1]?.replace(/<image\s[^>]*>\s*(?:<\/image>)?/gu,'').trim() || '';
    if (text.length < 8 || text.length > 800 || /[<>\r\n]/.test(text)) continue;
    positions.set(text, positions.has(text) ? -1 : i);
  }
  const unique = [...positions.entries()].filter(([,i]) => i >= 0).slice(-48);
  while (unique.reduce((n,[text]) => n + text.length,0) > 32768) unique.shift();
  return { anchors:unique.map(([text])=>text), indices:unique.map(([,i])=>i) };
}

function sectionKey(rows) {
  return JSON.stringify(rows.map(row=>[row.id,row.toolType,row.status,row.action]));
}
function classify(block, labels) {
  const types = [], agents = block.filter(agent);
  let desktopLabel, agentLabel;
  for (const text of labels) {
    if (galleryLabel.test(text)) types.push('image');
    else if (agents.some(a=>a.agentName && text.includes(a.agentName))) {
      types.push('agent'); agentLabel = text;
    }
    else { types.push('tool'); desktopLabel = text; }
  }
  // A split group has no reliable id in accessibility. Keep its native
  // grouping rather than assigning a single caption to different actions.
  if (types.length !== new Set(types).size || !types.includes('tool') || !block.some(regular) ||
      types.includes('image') !== block.some(image) || types.includes('agent') !== !!agents.length ||
      block.some(row=>row.toolType==='imageGeneration' || row.toolType==='collabAgentToolCall')) return;
  return { types, desktopLabel, agentLabel };
}
export function readActivitySections(rows, indices, events) {
  const sections = new Map();
  if (!Array.isArray(events) || events.length > 512) return sections;
  let from = -1, labels = [], matches = 0;
  function add(end) {
    if (from < 0 || !labels.length || end <= from+1) return;
    const block = rows.slice(from+1,end);
    if (block.some(row=>row.type!=='tool' || !row.id)) return;
    const group = classify(block,labels);
    if (group) sections.set(sectionKey(block),group);
  }
  for (const event of events) {
    if (Number.isInteger(event?.anchor)) {
      const to = indices[event.anchor];
      if (!Number.isInteger(to) || to<=from) return new Map();
      add(to);
      from=to; labels=[]; matches++;
    } else if (title(event?.label)) labels.push(title(event.label));
    else return new Map();
  }
  // Do not trust a page title or a single short prompt as proof of identity.
  if (matches < 2) return new Map();
  add(rows.length);
  return sections;
}

function iconFor(text) {
  if (/^(?:正在|已)?(?:搜索|查询)|^(?:search|look up)/i.test(text)) return 'search';
  if (/^(?:正在|已)?(?:编辑|修改|写入)|^(?:edit|updat|writ)/i.test(text)) return 'edit';
  if (/^(?:正在|已)?(?:执行|运行).*命令|^(?:ran|running)\b/i.test(text)) return 'terminal';
  return 'book';
}

export function applyActivitySections(turn, sections) {
  if (!sections?.size) return turn;
  const rows = turn.timeline, timeline = [];
  for (let i=0;i<rows.length;) {
    if (rows[i].type!=='tool') {timeline.push(rows[i++]);continue;}
    const start=i;
    while(i<rows.length && rows[i].type==='tool') i++;
    const block = rows.slice(start,i);
    const matched = sections.get(sectionKey(block));
    if (!matched) {timeline.push(...block);continue;}
    const {desktopLabel,types,agentLabel}=matched;
    for (const type of types) {
      if(type==='image') timeline.push(...block.filter(image));
      if(type==='agent') {
        const agents=block.filter(agent);
        const named=agents.filter(a=>a.agentName && agentLabel.includes(a.agentName));
        if(named.length===agents.length) timeline.push({...agents[0],desktopLabel:agentLabel},...agents.slice(1));
        else timeline.push(...agents);
      }
      if(type==='tool') {
        const commands=block.filter(regular);
        timeline.push(...commands.map((row,n)=>({...row,activityGroup:0,
          ...(n===0 ? {desktopLabel,desktopIcon:iconFor(desktopLabel)} : {})})));
      }
    }
  }
  return {...turn,timeline};
}

// One read-only helper per Mac gateway. It is started on demand for a
// selected, running conversation, and exits when no phone is following.
export class DesktopActivities {
  async read(input) {
    if (!this.child) {
      await promisify(execFile)('/usr/bin/xcode-select',['-p'],{timeout:1500});
      if (this.closed) return [];
      const child = this.child = spawn('/usr/bin/xcrun',['swift',swift],{stdio:['pipe','pipe','ignore']});
      const fail = () => {
        if (this.child !== child) return;
        this.child = null;
        this.done?.([]);
      };
      child.once('error',fail);child.once('close',fail);
      child.stdin.on('error',fail);
      createInterface({input:child.stdout}).on('line',line=>{
        if (child !== this.child) return;
        try { this.done?.(JSON.parse(line)); } catch { this.done?.([]); }
      });
    }
    const child = this.child;
    clearTimeout(this.idle);
    this.idle=setTimeout(()=>{ if (child===this.child) this.stop(); },60000);
    this.idle.unref();
    return new Promise(resolve=>{
      const deadline=setTimeout(()=>this.stop(),7000);
      this.done = value=>{clearTimeout(deadline);this.done=null;resolve(value);};
      child.stdin.write(JSON.stringify(input)+'\n');
    });
  }
  observe(entry, turn, changed) {
    if (this.closed || this.busy || !turn?.timeline?.length || !entry.ready || !entry.native ||
        !entry.store.state?.desktopTitle || !/^[a-f\d-]{36}$/i.test(entry.id) ||
        Date.now() < (entry.nextActivityRead || 0)) return;
    const {anchors,indices}=activityAnchors(turn.timeline);
    if(anchors.length<2 || !turn.timeline.some(row=>row.type==='tool'))return;
    const title=entry.store.state.desktopTitle;
    this.busy=true;
    entry.nextActivityRead=Date.now()+6000;
    this.read({title,anchors}).then(events=>{
      if(this.closed || !entry.ready || entry.store.state?.desktopTitle!==title) return;
      const sections=readActivitySections(turn.timeline,indices,events);
      if(!sections.size)return;
      const cache=entry.desktopSections??=new Map();
      if(cache.size>=8 && !cache.has(turn.id))cache.delete(cache.keys().next().value);
      if(JSON.stringify([...(cache.get(turn.id)||[])])===JSON.stringify([...sections]))return;
      cache.set(turn.id,sections);
      changed();
    }).catch(()=>{entry.nextActivityRead=Date.now()+60000;}).finally(()=>{this.busy=false;});
  }
  stop(){
    clearTimeout(this.idle);
    const child=this.child;
    this.child=null;
    this.done?.([]);
    child?.stdin.end();
    child?.kill();
  }
  close(){this.closed=true;this.stop();}
}
