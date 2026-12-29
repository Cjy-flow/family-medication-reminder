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
      typeLabel,
      detail: '这位家人没有自己的账号，档案、计划和提醒都建在当前账号下，提醒也只由当前账号接收。'
    }
  }
  return {
    key: 'AUTHORIZED',
    badge: '家人账号 · 已授权',
    typeLabel,
    detail: p.ownerUserId
      ? '这位家人有自己的账号，档案、计划和提醒属于对方账号；当前账号按授权协助管理，提醒仍发给对方。'
      : '这是对方账号授权的家人档案，当前账号按授权协助管理。'
  }
}

module.exports = { describe, PROFILE_TYPE_LABELS }