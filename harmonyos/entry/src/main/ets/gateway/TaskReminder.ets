import { notificationManager } from '@kit.NotificationKit'
import { backgroundTaskManager } from '@kit.BackgroundTasksKit'
import { liveViewManager } from '@kit.LiveViewKit'
import { common } from '@kit.AbilityKit'
import { Thread } from './Protocol'

// Only observe an already-running task during the OS-granted grace period.
// Keep chat titles, model output, file paths and user input off the lock screen.
export class TaskReminder {
  private requestId: number = -1
  private turn: string = ''
  private publishing: Promise<boolean> | undefined = undefined

  async allow(context: common.UIAbilityContext): Promise<boolean> {
    if (!await notificationManager.isNotificationEnabled()) {
      await notificationManager.requestEnableNotification(context)
    }
    return await notificationManager.isNotificationEnabled()
  }

  private view(running: boolean, label: string): liveViewManager.LiveView {
    return { id: 7104, event: 'PROGRESS', isMute: true, liveViewData: {
      primary: { title: 'Codex LAN', content: [{ text: label }], keepTime: 0 },
      capsule: { type: liveViewManager.CapsuleType.CAPSULE_TYPE_TEXT, status: running ? 1 : -1, title: label }
    } }
  }

  private async startLive(): Promise<boolean> {
    try {
      if (!await liveViewManager.isLiveViewEnabled()) return false
      const result = await liveViewManager.startLiveView(this.view(true, '运行中'))
      return result.resultCode === 0
    } catch { return false }
  }

  begin(t: Thread | undefined, expire: () => void): boolean {
    if (!t?.ready || !t.activeTurnId || this.requestId >= 0 || t.questions?.length ||
      t.attentionRequests?.length || t.approvals?.length) return false
    try {
      const task = backgroundTaskManager.requestSuspendDelay('同步当前 Codex 任务的完成状态', expire)
      if (task.requestId < 0) return false
      this.requestId = task.requestId
      this.turn = t.activeTurnId
      this.publishing = this.startLive()
      return true
    } catch { return false }
  }

  finished(t: Thread): string {
    if (!this.turn || !t.ready) return ''
    if (t.questions?.length) return '需要你回答问题'
    if (t.approvals?.length || t.attentionRequests?.length) return '需要你确认操作'
    if (t.activeTurnId === this.turn) return ''
    const turn = t.turns.find(row => row.id === this.turn)
    if (!turn || turn.status === 'inProgress') return ''
    if (turn.status === 'completed') return '任务已完成'
    return turn.status === 'interrupted' ? '任务已停止' : '请检查任务状态'
  }

  async end(label: string = ''): Promise<void> {
    if (this.requestId < 0) return
    const id = this.requestId
    this.requestId = -1
    this.turn = ''
    const pending = this.publishing
    this.publishing = undefined
    try {
      if (label) {
        await notificationManager.publish({ id: 7105, content: {
          notificationContentType: notificationManager.ContentType.NOTIFICATION_CONTENT_BASIC_TEXT,
          normal: { title: 'Codex LAN', text: label }
        } })
      }
    } catch {}
    try {
      if (await pending) await liveViewManager.stopLiveView(this.view(false, label || '已暂停'))
    } catch {}
    try { backgroundTaskManager.cancelSuspendDelay(id) } catch {}
  }
}
