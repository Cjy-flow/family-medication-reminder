/**
 * 区分同一账号下两类“家人档案”：
 * - 无账号代管：DEPENDENT 且 owner_user_id 为空，主要联系人是当前账号；
 *   档案、计划、提醒都建在当前账号下，提醒也只由当前账号执行。
 * - 家人账号授权：对方档案有 owner_user_id，当前账号通过照护授权协助管理；
 *   计划、提醒仍属于对方账号，提醒发到对方账号。
 */
const PROFILE_TYPE_LABELS = { SELF: '本人型', DEPENDENT: '被照护型' }

function describe(profile, me) {
  const p = profile || {}
  const myId = me && me.id
  const typeLabel = PROFILE_TYPE_LABELS[p.profileType] || p.profileType || '未知类型'
  if (p.isOwner) {
    return {
      key: 'SELF',
      badge: '本人账号',
      typeLabel,
      detail: '这是本人档案，计划和提醒只属于当前登录账号。'
    }
  }
  if (p.profileType === 'DEPENDENT' && !p.ownerUserId && myId && p.primaryContactUserId === myId) {
    return {
      key: 'MANAGED',
      badge: '无账号 · 本人代管',
      typeLabel: '照护型（无账号代管）',
      detail: '这位家人没有自己的账号，档案、计划和提醒都建在当前账号下，提醒也只由当前账号接收。'
    }
  }
  return {
    key: 'AUTHORIZED',
    badge: '家人账号 · 已授权',
    typeLabel: '照护型（已授权照护）',
    detail: p.ownerUserId
      ? '这位家人有自己的账号，档案、计划和提醒属于对方账号；当前账号按授权协助管理，提醒仍发给对方。'
      : '这是对方账号授权的家人档案，当前账号按授权协助管理。'
  }
}

// 关系码描述申请人与档案主人的关系，在照护人视角取反向称谓。
const inverse = { PARENT: '子女', CHILD: '父母', SPOUSE: '配偶', RELATIVE: '亲属', CAREGIVER: '照护对象' }

function members(rows, relations = []) {
  const labels = require('./format').DEPENDENT_RELATION_LABELS
  const links = new Map(relations.filter(r => r.status === 'ACTIVE' && r.myRole === 'CAREGIVER')
    .map(r => [r.profileId, inverse[r.relationType]]))
  const unique = new Map()
  for (const p of rows || []) {
    if (!p.id || unique.has(p.id)) continue
    const relation = p.isOwner ? '本人' : labels[p.dependentRelation] || links.get(p.id) || '家属'
    const name = p.personName || p.displayName
    unique.set(p.id, { ...p, memberName: name + '（' + relation + '）', relation })
  }
  const items = Array.from(unique.values())
  for (const p of items) {
    const matches = items.filter(o => o.memberName === p.memberName && o.id !== p.id)
    let width = 6
    while (width < p.id.length && matches.some(o => o.id.slice(-width) === p.id.slice(-width))) width++
    p.memberLabel = p.memberName + (matches.length ? ' · ' + p.id.slice(-width) : '')
  }
  return items
}

function relations(api) {
  return api.listFamilyRelations ? api.listFamilyRelations().catch(() => []) : Promise.resolve([])
}

// 新后端已合并本人受照护限制、无账号代管与授权判断。兼容旧版档案响应。
function canView(p, me) {
  return typeof p.canViewReminders === 'boolean' ? p.canViewReminders
    : describe(p, me).key !== 'AUTHORIZED' || (p.authorizations || []).includes('VIEW_REMINDERS')
}

function canAdd(p, me) {
  return typeof p.canAddPlan === 'boolean' ? p.canAddPlan
    : describe(p, me).key !== 'AUTHORIZED' || (p.authorizations || []).includes('ADD_OTC_REMINDER')
}

module.exports = { describe, PROFILE_TYPE_LABELS, members, relations, canView, canAdd }