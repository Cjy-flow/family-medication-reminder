/**
 * 一剂药可能被延后多次，谱系里会留下 POSTPONED 根 + 新的载体任务。
 * 概览里的「今日待服 / 今日共」必须按一个剂次算一次，且终态优先：
 * 延后后已服用的药不能算成待服，否则和日历、统计三处口径对不上。
 */
const OUTCOME_RANK = { COMPLETED: 5, SKIPPED: 4, MISSED: 3, PENDING: 2, POSTPONED: 1 }

function rootIdOf(row, byId) {
  let current = row
  let root = row.id
  let guard = 0
  while (current && current.sourceTaskId && guard++ < 20) {
    const parent = byId[current.sourceTaskId]
    if (parent && (parent.planId !== row.planId || parent.profileId !== row.profileId)) break
    if (!parent) {
      root = current.sourceTaskId
      break
    }
    root = parent.id
    current = parent
  }
  return root
}

function collapseDoses(rows) {
  const byId = {}
  rows.forEach((row) => { byId[row.id] = row })
  const groups = {}
  rows.forEach((row) => {
    const root = JSON.stringify([row.profileId, row.planId, rootIdOf(row, byId)])
    if (!groups[root]) groups[root] = []
    groups[root].push(row)
  })
  return Object.keys(groups).map((root) => groups[root].reduce((best, item) =>
    (OUTCOME_RANK[item.status] || 0) > (OUTCOME_RANK[best.status] || 0) ? item : best))
}

module.exports = { collapseDoses }
