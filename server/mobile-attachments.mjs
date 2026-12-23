import { randomUUID } from 'node:crypto';
import { mkdir, open, lstat, unlink, rmdir } from 'node:fs/promises';
import { homedir } from 'node:os';
import path from 'node:path';
import { fileReference } from './chat-files.mjs';

const MiB = 1024 * 1024;
const limit = 32 * MiB;
const fail = (status, message) => Object.assign(Error(message), {status});

function safeName(input) {
  const name = typeof input === 'string' && input.normalize('NFC');
  if (!name || name !== name.trim() || Buffer.byteLength(name) > 200 ||
      /[\\/:*?"<>|\x00-\x1f\x7f\u2028\u2029\u202a-\u202e\u2066-\u2069]|%[0-9a-f]{2}/i.test(name) ||
      /^(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\.|$)/i.test(name))
    throw fail(400,'文件名无效，请重命名后重试');
  const ref = fileReference('/attachments/' + name.replaceAll('%','%25'));
  if (!ref) throw fail(400,'文件类型或名称不支持，请选择常用文档、图片或文本文件');
  return {name, kind:ref.kind === 'image' ? 'image' : 'file'};
}

export function validateAttachmentIds(ids) {
  if (!Array.isArray(ids) || ids.length > 8 || new Set(ids).size !== ids.length ||
      ids.some(id=>typeof id !== 'string' || !/^[a-f0-9-]{36}$/.test(id)))
    throw fail(400,'每条消息最多 8 个不同的有效附件');
}

// Only an authenticated upload creates a desktop file handle. The random
// handle is valid for one device and one chat, never an arbitrary path.
export class MobileAttachments {
  constructor(root = path.join(process.env.CODEX_HOME || path.join(homedir(), '.codex'), 'attachments', 'codex-lan')) {
    this.root = root;
    this.entries = new Map();
    this.active = 0;
    this.closed = false;
  }
  async receive(stream, {name:input, session, threadId, authorized}) {
    const {name, kind} = safeName(input);
    if (Number(stream.headers?.['content-length']) > limit) throw fail(413,'单个附件不能超过 32 MiB');
    if (this.active >= 2) throw fail(429,'请等待正在上传的附件完成');
    if (this.entries.size >= 256) throw fail(429,'待发送附件过多，请先清理草稿');
    const id = randomUUID(), directory = path.join(this.root, id), file = path.join(directory, name);
    this.active++;
    let handle, created = false, complete = false;
    try {
      await mkdir(this.root, {recursive:true, mode:0o700});
      await mkdir(directory, {mode:0o700});
      created = true;
      handle = await open(file, 'wx', 0o600);
      let size = 0;
      // Keep the HTTP socket writable long enough to return an explicit
      // size error even when the sender used chunked transfer encoding.
      for await (const chunk of stream.iterator?.({destroyOnReturn:false}) ?? stream) {
        size += chunk.length;
        if (size > limit) throw fail(413,'单个附件不能超过 32 MiB');
        await handle.writeFile(chunk);
      }
      const {dev,ino,mtimeMs} = await handle.stat();
      await handle.close();
      handle = undefined;
      if (!size) throw fail(400,'不能发送空文件');
      if (this.closed || !authorized()) throw fail(403,'设备或聊天授权已变化');
      const pendingBytes = [...this.entries.values()].reduce((total, row)=>total+row.size,0);
      if (pendingBytes + size > 256*MiB) throw fail(429,'待发送附件超过 256 MiB，请先移除部分附件');
      const descriptor = {id,name,size,kind};
      const row = {...descriptor, path:file, session, threadId, dev, ino, mtimeMs};
      this.entries.set(id,row);
      row.expiry = setTimeout(()=>this.drop(row), 60*60*1000);
      row.expiry.unref();
      complete = true;
      return descriptor;
    } finally {
      this.active--;
      await handle?.close().catch(()=>{});
      if (!complete) {
        stream.resume?.();
        if (created) await this.cleanup(file);
      }
    }
  }
  lookup(id,session,threadId) {
    const row = this.entries.get(id);
    if (!row || row.session !== session || row.threadId !== threadId)
      throw fail(403,'附件已过期或不属于此设备和聊天，请重新上传');
    return row;
  }
  async cleanup(file) {
    await unlink(file).catch(()=>{});
    await rmdir(path.dirname(file)).catch(()=>{});
  }
  drop(row) {
    if (row.inFlight) { row.discard = true; return; }
    if (!this.entries.delete(row.id)) return;
    clearTimeout(row.expiry);
    return this.cleanup(row.path);
  }
  cancel(id,session,threadId) {
    const row = this.lookup(id,session,threadId);
    if (row.inFlight) throw fail(409,'附件正在发送');
    return this.drop(row);
  }
  clear(session) {
    if (session === undefined) this.closed = true;
    const pending = [];
    for (const row of this.entries.values()) if (!session || row.session === session) pending.push(this.drop(row));
    return Promise.all(pending);
  }
  async submit(ids,session,threadId,send) {
    validateAttachmentIds(ids);
    const rows = ids.map(id=>this.lookup(id,session,threadId));
    if (rows.reduce((total,row)=>total+row.size,0) > 64*MiB) throw fail(413,'每条消息附件合计不能超过 64 MiB');
    if (rows.some(row=>row.inFlight)) throw fail(409,'附件正在发送');
    for (const row of rows) row.inFlight = true;
    try {
      const refs = [];
      for (const {id,name,size,kind,path:file,dev,ino,mtimeMs} of rows) {
        const stat = await lstat(file).catch(()=>null);
        if (!stat?.isFile() || stat.size !== size || stat.dev !== dev || stat.ino !== ino || stat.mtimeMs !== mtimeMs) throw fail(409,'附件在电脑上已变化，请重新上传');
        refs.push({id,name,size,kind,path:file});
      }
      if (rows.some(row=>row.discard)) throw fail(403,'设备授权或附件已过期');
      const result = await send(refs);
      // Desktop and queued messages retain file references after acceptance.
      for (const row of rows) { this.entries.delete(row.id); clearTimeout(row.expiry); }
      return result;
    } finally {
      for (const row of rows) {
        row.inFlight = false;
        if (row.discard) await this.drop(row);
      }
    }
  }
}
