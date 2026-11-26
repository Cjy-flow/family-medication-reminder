import { formatTime } from './format'

// 按真实 planId 聚合：同药、同一时刻也不能合并为一个计划。
export function buildReminderPlans(tasks, profileId) {
  if (!profileId) return []
  const groups = new Map()
  for (const task of tasks) {
    if (!task.planId || task.profileId !== profileId || task.planDeletedAt || task.status === 'CANCELLED') continue
    if (!groups.has(task.planId)) groups.set(task.planId, [])
    groups.get(task.planId).push(task)
  }
  return [...groups].map(([id, items]) => {
    const sample = items[0]
    // 延后生成的任务不是计划每日时间点；选原始安排中最完整、最近的一天。
    const originals = items.filter(item => !item.sourceTaskId)
    const byDay = new Map()
    for (const item of originals.length ? originals : items) {
      const date = String(item.scheduledAt).slice(0, 10)
      if (!byDay.has(date)) byDay.set(date, new Set())
      byDay.get(date).add(formatTime(item.scheduledAt))
    }
    const fullest = [...byDay].sort((a, b) => b[1].size - a[1].size || b[0].localeCompare(a[0]))[0]
    const byId = new Map(items.map(item => [item.id, item]))
    const pendingDoses = new Set()
    for (const item of items.filter(item => ['PENDING', 'POSTPONED'].includes(item.status))) {
      let root = item
      const visited = new Set()
      while (root.sourceTaskId && byId.has(root.sourceTaskId) && !visited.has(root.id)) {
        visited.add(root.id)
        root = byId.get(root.sourceTaskId)
      }
      pendingDoses.add(root.sourceTaskId || root.id)
    }
    return {
      id, medicineId: sample.medicineId, medicineName: sample.medicineName,
      sourceType: sample.sourceType, sourceLabel: sample.sourceLabel,
      dosageText: sample.dosageText || '',
      startDate: sample.planStartDate || sample.startDate || '',
      durationDays: sample.planDurationDays ?? sample.durationDays ?? null,
      intervalDays: sample.planIntervalDays ?? sample.intervalDays ?? 1,
      times: fullest ? [...fullest[1]].sort() : [],
      pendingCount: pendingDoses.size,
      editable: ['SELF_OTC', 'GUARDIAN_OTC'].includes(sample.sourceType)
    }
  }).sort((a, b) => a.startDate.localeCompare(b.startDate) || a.id.localeCompare(b.id))
}

export function reminderPlanDraft(plan) {
  return {
    dosageText: plan?.dosageText || '', times: [...(plan?.times || [])],
    durationDays: plan?.durationDays > 0 ? String(plan.durationDays) : '',
    intervalDays: String(plan?.intervalDays || 1)
  }
}
