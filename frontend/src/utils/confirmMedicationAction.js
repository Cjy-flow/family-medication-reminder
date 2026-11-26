import { showConfirmDialog } from 'vant'
import { formatDateTime, formatDuration } from './format'
import { getToken } from './session'

const labels = { TAKEN: '已服用', PARTIAL: '部分服用', SKIPPED: '跳过', MISSED: '漏服', POSTPONED: '延后' }

// 所有手动记录入口共用：取消不提交，确认期间切换账号或任务也不提交。
export async function confirmAndRecordMedication(task, payload, submit, {
  confirm = showConfirmDialog,
  stillCurrent = () => true
} = {}) {
  const label = labels[payload.action]
  if (!task?.id || !label) return { confirmed: false }
  const token = getToken()
  const action = payload.action === 'POSTPONED'
    ? `延后 ${formatDuration(payload.postponeMinutes || 30)}` : label
  const details = [
    task.profileName ? `用药档案：${task.profileName}` : '',
    `药品：${task.medicineName || '当前药品'}`,
    task.scheduledAt ? `计划时间：${formatDateTime(task.scheduledAt)}` : '',
    `确认记录为「${action}」？`,
    payload.action === 'POSTPONED' ? '确认后将记录本次延后，并生成新的提醒任务。' : '记录后不可修改，请核对实际服药情况。'
  ].filter(Boolean)
  try {
    await confirm({
      title: payload.action === 'POSTPONED' ? '确认延后提醒' : '确认服药情况',
      message: details.join('\n'),
      confirmButtonText: '确认记录',
      cancelButtonText: '取消'
    })
  } catch (error) {
    return { confirmed: false }
  }
  if (getToken() !== token || !stillCurrent()) return { confirmed: false }
  return { confirmed: true, result: await submit() }
}
