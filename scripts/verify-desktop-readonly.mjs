// Check the desktop connection without listing chats, sending a turn, or persisting content.
import { parseArgs } from 'node:util';
import { setTimeout as sleep } from 'node:timers/promises';
import { DesktopClient } from '../server/desktop-client.mjs';
import { DesktopBridge } from '../server/desktop-bridge.mjs';
import { resolveDesktopBinary } from '../server/desktop-binary.mjs';

const { values } = parseArgs({ options: { thread: { type:'string' }, codex: { type:'string' } } });
const id = values.thread || process.env.CODEX_THREAD_ID;
if (!/^[a-zA-Z0-9_-]{1,128}$/.test(id || '')) throw Error('请用 --thread 指定本次只读测试的会话 ID');
const report = { platform: process.platform, desktopDetected: false, transport: 'offline',
  connectionAttempts: 0, snapshots: 0, ready: false, activeTurn: false, sendAdvertised: false, submitted: false };
const bridge = new DesktopBridge([{id}], {
  allowSelectedChats: false,
  clientFactory() {
    report.connectionAttempts++;
    const client = new DesktopClient({controlThreadIds:[], timeoutMs:12000});
    client.on('threadState', event => { if (event.conversationId === id) report.snapshots++; });
    return client;
  }
});
try {
  report.desktopDetected = !!(await resolveDesktopBinary(values.codex));
  await bridge.connect();
  await sleep(3400);
  // Give the bridge time to recover from a missed first read, including
  // the idle poll at 5 s. Only observe its normal reconnects, never submit.
  const deadline = Date.now() + 8000;
  while (!bridge.entries.get(id)?.ready && Date.now() < deadline) await sleep(250);
  const [row] = bridge.snapshot();
  report.transport = bridge.client.connectionMode;
  report.ready = row.id === id && row.ready && report.snapshots > 0;
  report.activeTurn = !!row.activeTurnId;
  report.sendAdvertised = row.capabilities.start;
  report.hasTurns = row.turns.length > 0;
  report.runtimeStatus = ['active','idle','notLoaded','systemError'].includes(row.runtimeStatus) ? row.runtimeStatus : 'other';
  report.incrementalStream = report.transport === 'legacy' && report.snapshots > 1;
} catch (err) {
  report.error = err.code || 'desktop_check_failed';
} finally {
  bridge.close();
}
console.log(JSON.stringify(report, null, 2));
if (!report.ready) process.exitCode = 1;
