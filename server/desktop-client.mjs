import { EventEmitter } from 'node:events';
import { DesktopIpcClient } from './desktop-ipc.mjs';
import { DesktopNativeClient } from './desktop-native.mjs';

export class DesktopClient extends EventEmitter {
  constructor(options = {}) { super(); this.options = { ...options }; }
  get initialized() { return this.client?.initialized === true; }
  get connectionMode() { return this.initialized ? this.client.connectionMode || 'legacy' : 'offline'; }
  get capabilities() { return this.client?.capabilities; }
  get modelConstraints() { return this.client?.modelConstraints; }
  get connectionNotice() { return this.client?.connectionNotice; }
  async connect() {
    if (this.closed) throw Error('桌面连接已关闭');
    if (this.initialized) return;
    let client;
    // A Windows pipe name would be a relative path on macOS. Never look for
    // desktop control sockets in a project's working directory.
    if ((this.options.platform ?? process.platform) === 'win32' || this.options.pipePath) {
      this.client = client = new DesktopIpcClient(this.options);
      try { await client.connect(); }
      catch (error) {
        client.close();
        // A version switch can leave the old pipe briefly visible while the
        // new desktop is coming up. Only fall back during a read-only handshake.
        if (this.closed || !['ENOENT', 'ECONNREFUSED', 'ECONNRESET', 'EPIPE',
          'IPC_DISCONNECTED', 'IPC_TIMEOUT', 'IPC_INITIALIZE_INVALID'].includes(error.code)) throw error;
        client = undefined;
      }
    }
    if (!client) {
      client = new DesktopNativeClient({ ...this.options, pipePath: this.options.nativePipePath });
      this.client = client;
      await client.connect();
    }
    this.client = client;
    if (this.closed) { client.close(); return; }
    for (const event of ['threadState', 'queuedMessages', 'disconnected', 'protocolMismatch', 'threadUnavailable']) {
      client.on(event, value => { if (client === this.client && !this.closed) this.emit(event, value); });
    }
  }
  close() { this.closed = true; this.client?.close(); }
  watchThread(threadId) { return this.client?.watchThread?.(threadId); }
  enableThreadControl(threadId) {
    this.options.controlThreadIds = [...new Set([...(this.options.controlThreadIds || []), threadId])];
    this.client?.enableThreadControl(threadId);
  }
}

// Both transports implement the existing bridge contract; keep routing in one place.
for (const method of ['discoverOwner', 'readModelSettings', 'loadHistory', 'updateModelSettings',
  'startTurn', 'steerTurn', 'compactThread', 'interruptTurn', 'setQueuedFollowUps', 'removeQueuedMessage',
  'replyCommandApproval', 'replyFileApproval', 'replyUserInput', 'followThread', 'unfollowThread']) {
  DesktopClient.prototype[method] = function (...args) { return this.client[method](...args); };
}
