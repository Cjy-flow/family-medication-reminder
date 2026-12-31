// 把各业务页当前可见内容整理成从上到下、从左到右的朗读条目。
// 固定界面文案与动态内容都走 care-page-speech：每条太长时按句子拆开，避免单次合成超时。
const TITLES = {
  'pages/reminders/reminders': '用药提醒',
  'pages/reminder-detail/reminder-detail': '提醒详情',
  'pages/notifications/notifications': '消息中心',
  'pages/announcements/announcements': '公告中心',
  'pages/announcement-detail/announcement-detail': '公告详情',
  'pages/records/records': '服药记录',
  'pages/statistics/statistics': '用药统计',
  'pages/calendar/calendar': '用药日历',
  'pages/channels/channels': '提醒方式',
  'pages/plans/plans': '用药计划',
  'pages/plan-list/plan-list': '计划列表',
  'pages/plan-history/plan-history': '过往计划',
  'pages/plan-code/plan-code': '计划口令',
  'pages/plan-entry/plan-entry': '录入用药计划',
  'pages/profiles/profiles': '用药档案',
  'pages/profile/profile': '我的',
  'pages/profile-create/profile-create': '新建档案',
  'pages/profile-detail/profile-detail': '档案详情',
  'pages/profile-medicine-edit/profile-medicine-edit': '编辑药品',
  'pages/family/family': '家庭照护',
  'pages/reminder-settings/reminder-settings': '提醒设置',
  'pages/real-name/real-name': '实名认证'
}

function clean(value) {
  return String(value == null ? '' : value).replace(/\s+/g, ' ').trim()
}

function add(list, id, text) {
  const value = clean(text)
  if (value) list.push({ id, text: value })
}

function addLong(list, id, text, max) {
  const value = clean(text)
  if (!value) return
  const limit = max || 110
  if (value.length <= limit) {
    add(list, id, value)
    return
  }
  const parts = value.match(/[^。！？!?；;\n]+[。！？!?；;]?/g) || [value]
  let buf = ''
  let seq = 0
  const flush = () => {
    if (!buf) return
    add(list, id + '-' + seq, buf)
    seq++
    buf = ''
  }
  parts.forEach((part) => {
    let piece = clean(part)
    while (piece) {
      if (piece.length > limit) {
        flush()
        add(list, id + '-' + seq, piece.slice(0, limit))
        seq++
        piece = piece.slice(limit)
        continue
      }
      if (buf && (buf + piece).length > limit) flush()
      buf += piece
      break
    }
  })
  flush()
}

function listOf(value) {
  return Array.isArray(value) ? value : []
}

function reminders(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '用药提醒。')
  if (d.error) add(out, 'error', d.error)
  if (d.profileName) {
    const next = d.firstAt ? '下一次提醒 ' + clean(d.firstAt).replace('T', ' ') + '。' : ''
    const scope = d.rangeLabel || '今日'
    add(out, 'profile', (d.family ? '全家提醒，' : '当前用药档案，') + d.profileName + '。' + scope + '待服药 ' + (d.pendingCount || 0) + ' 次，' + scope + '共 ' + (d.totalCount || 0) + ' 次。' + next)
  }
  const tabs = listOf(d.tabs)
  const active = tabs.find(item => item.key === d.active)
  if (active) add(out, 'tab', '当前查看，' + active.label + '。')
  const rows = listOf(d.list)
  if (d.loading) {
    add(out, 'loading', '正在加载服药清单。')
  } else if (!rows.length) {
    add(out, 'empty', '这个分类下还没有记录。')
  } else {
    rows.slice(0, 10).forEach((row, index) => {
      const date = row.showDate ? (row.date || '') + ' ' + (row.weekday || '') + '，' : ''
      const base = date + (row.time || '') + '，' + (row.medicineName || '未命名药品') + '，' + (row.statusText || '') + '。' +
        (row.dosageText || '') + '。' + (row.profileName || '本人') + '，' + (row.sourceLabel || '用药计划') + '。'
      const action = row.canConfirm ? (row.status === 'MISSED' ? '可以补记服药。' : '可以点确认服药。') : ''
      addLong(out, 'reminder-' + index, base + action, 120)
    })
    if (rows.length > 10) add(out, 'more', '还有 ' + (rows.length - 10) + ' 条提醒，请在屏幕上继续查看。')
  }
  if (d.toolsOpen) {
    const names = listOf(d.shortcuts).map(item => item.title + '，' + item.sub).join('。')
    if (names) add(out, 'tools', '更多功能，' + names + '。')
  }
  return out
}

function notifications(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '消息中心。')
  if (d.loadError) {
    add(out, 'load-error', '消息没加载出来，请检查网络后重试。')
    return out
  }
  if (d.loading) {
    add(out, 'loading', '正在加载消息。')
    return out
  }
  add(out, 'unread', d.unreadCount > 0 ? '当前共有 ' + d.unreadCount + ' 条未读。' : '全部消息已读。')
  const rows = listOf(d.list)
  const care = d.care || {}
  const order = care.enabled ? listOf(d.priorityOrder) : listOf(d.originalOrder)
  const visible = order.length ? order.map(row => rows[row]).filter(Boolean) : rows
  if (!visible.length) {
    add(out, 'empty', '暂无消息。用药提醒、照护申请和预警会显示在这里。')
  }
  visible.slice(0, 10).forEach((item, index) => {
    const urgent = care.enabled && item.priority && item.unread ? '重要消息，' : ''
    const body = item.body ? item.body + '。' : ''
    const state = (item.unread ? '未读' : '已读') + (item.actionText ? '，' + item.actionText : '') + '。'
    addLong(out, 'msg-' + index, urgent + (item.title || '') + '。' + body + (item.timeText || '') + '，' + state, 130)
  })
  if (visible.length > 10) add(out, 'more', '还有 ' + (visible.length - 10) + ' 条消息，请在屏幕上继续查看。')
  return out
}

function announcements(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '公告中心。')
  const rows = listOf(d.announcements)
  if (d.state === 'loading') add(out, 'loading', '正在加载公告。')
  else if (d.state === 'error') add(out, 'error', '公告加载失败，可点击重新加载。')
  else if (!rows.length) add(out, 'empty', '暂无公告。')
  rows.forEach((item, index) => {
    addLong(out, 'notice-' + index, (item.title || '') + '。发布时间 ' + (item.timeText || '') + '，' +
      (item.unread ? '未读' : '已读') + '。' + (item.summary || ''), 110)
  })
  return out
}

function announcementDetail(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '公告详情。')
  if (d.state === 'loading') add(out, 'loading', '正在加载公告。')
  else if (d.state === 'missing') add(out, 'empty', '公告不存在或已下架。')
  else if (d.state === 'error') add(out, 'error', '公告加载失败，请稍后重试。')
  else if (d.notice) {
    add(out, 'notice-title', '公告，' + (d.notice.title || '') + '。发布时间 ' + (d.notice.timeText || '') + '。')
    addLong(out, 'notice-content', d.notice.content || '', 120)
  }
  return out
}

function reminderDetail(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '提醒详情。')
  if (d.loading) {
    add(out, 'loading', '正在加载提醒。')
    return out
  }
  if (!d.item) {
    add(out, 'empty', d.emptyReason === 'network' ? '加载失败，请检查网络后重试。' : '该提醒已不可用，或你已失去这份档案的访问权限。')
    return out
  }
  const item = d.item
  add(out, 'head', (item.date || '') + ' ' + (item.weekday || '') + '，' + (item.time || '') + '。' +
    (item.medicineName || '') + '，' + (item.statusText || '') + '。' + (item.dosageText || '') + '。')
  add(out, 'profile', '用药档案，' + (item.profileName || '本人') + '。计划来源，' + (item.sourceLabel || '用药计划') + '。')
  if (d.planText) add(out, 'plan', '计划周期，' + d.planText + '。')
  if (item.postponedText) add(out, 'postpone', '延后至 ' + item.postponedText + '。')
  if (item.status === 'PENDING') {
    const acts = []
    if (item.canConfirm) acts.push('确认已服药')
    if (item.canPostpone) acts.push('延后三十分钟')
    acts.push('标记漏服', '跳过本次')
    add(out, 'actions', '可以操作：' + acts.join('、') + '。')
  }
  add(out, 'note', '系统不提供补服建议，也不会自动调整下一次服药时间。')
  return out
}

function records(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '服药记录。')
  if (d.loading) {
    add(out, 'loading', '正在加载服药记录。')
    return out
  }
  add(out, 'count', '共 ' + (d.total || 0) + ' 条服药事实记录。只追加，不覆盖。')
  const rows = listOf(d.list)
  if (!rows.length) add(out, 'empty', '还没有服药记录。')
  rows.slice(0, 10).forEach((item, index) => {
    const date = item.showDate ? (item.date || '') + '，' : ''
    addLong(out, 'record-' + index, date + (item.time || '') + '，' + (item.medicineName || '') + '，' + (item.actionText || '') + '。' +
      (item.profileName || '本人') + '，记录人 ' + (item.actorName || '本人') + '。' + (item.dosageText || ''), 120)
  })
  if (rows.length > 10) add(out, 'more', '还有 ' + (rows.length - 10) + ' 条记录，请在屏幕上继续查看。')
  return out
}

function num(value) {
  return value === null || value === undefined || value === '' ? '-' : String(value)
}

function statistics(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '用药统计。')
  add(out, 'range', '统计区间，' + (d.from || '') + ' 至 ' + (d.to || '') + (d.profileName ? '，档案 ' + d.profileName : '') + '。')
  if (d.loading) {
    add(out, 'loading', '正在统计。')
    return out
  }
  if (d.failed) {
    add(out, 'error', '统计暂时无法加载，请稍后重试。')
    return out
  }
  const s = d.summary || {}
  add(out, 'rate', '按时服药率，' + (d.rateText || '暂无数据') + '。应服 ' + num(s.expected) + ' 次，已服 ' + num(s.taken) +
    ' 次，漏服 ' + num(s.missed) + ' 次，跳过 ' + num(s.skipped) + ' 次，待确认 ' + num(s.pending) + ' 次，有安排 ' + num(s.activeDays) + ' 天。')
  const expiring = listOf(d.expiring)
  if (!expiring.length) add(out, 'expiry-empty', '近 ' + (d.withinDays || 30) + ' 天没有到期的在服药品。')
  expiring.slice(0, 5).forEach((item, index) => {
    const days = item.daysToExpiry < 0 ? '已过期' : '还有 ' + item.daysToExpiry + ' 天过期'
    const remain = item.remainingQuantity !== null && item.remainingQuantity !== undefined ? '，剩余 ' + num(item.remainingQuantity) + (item.quantityUnit || '') : ''
    addLong(out, 'expiry-' + index, '有效期预警，' + (item.medicineName || '') + '，' + (item.profileName || '') + '，' + days + '，有效期至 ' + (item.expiryDate || '') + remain + '。', 110)
  })
  const plans = listOf(d.plans)
  plans.slice(0, 6).forEach((item, index) => {
    const remaining = item.remainingQuantity === null || item.remainingQuantity === undefined
      ? '未登记库存数量。'
      : '剩余 ' + num(item.remainingQuantity) + (item.quantityUnit || '') + (item.daysRemaining !== null && item.daysRemaining !== undefined ? '，预计可用 ' + item.daysRemaining + ' 天' : '') + '。'
    addLong(out, 'plan-' + index, (item.medicineName || '') + '，' + (item.dosageText || '用法未填写') + '。已服 ' + item.takenDoses + ' 次，漏服 ' + item.missedDoses + ' 次。' + remaining, 120)
  })
  if (d.disclaimer) addLong(out, 'disclaimer', d.disclaimer, 120)
  return out
}

function calendar(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '用药日历。')
  add(out, 'month', (d.monthText || '') + '，' + (d.profileName || '未选择档案') + '。按时服药率 ' + (d.rateText || '暂无数据') + '。')
  if (d.selectedDate) add(out, 'selected', '当前选中 ' + d.selectedDate + '。')
  if (d.loading) add(out, 'loading', '正在加载日历。')
  const plans = listOf(d.plans)
  plans.slice(0, 6).forEach((plan, index) => {
    addLong(out, 'plan-' + index, (plan.medicineName || '') + '，' + (plan.periodText || '') + '。' + (plan.hintText || ''), 110)
  })
  if (!plans.length && !d.loading) add(out, 'empty', '当前没有可显示的用药计划。')
  return out
}

function family(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '家庭照护。')
  if (d.loading) {
    add(out, 'loading', '正在加载家庭照护关系。')
    return out
  }
  if (d.pendingError) add(out, 'pending-error', '待接收计划加载失败，请重试。')
  listOf(d.pendingPlans).forEach((plan, i) => {
    add(out, 'pending-' + i, '待接收用药计划，' + (plan.providerName || '家人') + '，' +
      (plan.change ? '计划变更' : '新计划') + '，' + (plan.time || '') + '。')
  })
  const incoming = listOf(d.incoming)
  const outgoing = listOf(d.outgoing)
  const list = listOf(d.list)
  incoming.forEach((req, index) => {
    add(out, 'incoming-' + index, '待处理的照护申请，' + (req.displayName || req.targetName || req.relatedUserName || '家人') + '，' + (req.relationText || '') + '，' + (req.statusText || '待接收') + '。')
  })
  outgoing.forEach((req, index) => {
    add(out, 'outgoing-' + index, '我发起的照护申请，' + (req.displayName || req.targetName || req.relatedUserName || '家人') + '，' + (req.statusText || '待接收') + '。')
  })
  if (list.length) add(out, 'list-count', '已授权的照护关系，' + list.length + ' 个。')
  list.forEach((item, index) => {
    const status = item.active ? '生效中' : '已撤销'
    const extra = item.sentPlans && item.sentPlans.length ? '已发送 ' + item.sentPlans.length + ' 个用药计划。' : ''
    addLong(out, 'relation-' + index, (item.displayName || '家人') + '，' + (item.roleTag || '') + '，' + (item.roleLine || '') + '。' +
      (item.profileLine || '') + '。' + (item.contactLine || '') + '。' + status + '。' + extra, 130)
  })
  if (!list.length && !incoming.length && !outgoing.length && !listOf(d.pendingPlans).length) {
    add(out, 'empty', '还没有家庭照护关系。填写对方手机号或用户名发起照护申请，对方在家庭照护同意后授权生效。')
  }
  add(out, 'note', '照护授权默认只开放查看档案与用药提醒；勾选允许代为建立用药计划后，对方才能代录用药计划。')
  return out
}

function profile(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '我的。')
  if (d.loading) {
    add(out, 'loading', '正在加载账号信息。')
    return out
  }
  if (d.loadError) add(out, 'error', '账号信息加载失败，请下拉重试。')
  const user = d.user || {}
  add(out, 'user', (user.displayName || user.nickname || '当前账号') + (d.roleText ? '，' + d.roleText : '') + '。' +
    (d.accountLine || '') + '。')
  add(out, 'stats', '可访问档案 ' + (d.profileCount || 0) + ' 个，家庭照护关系 ' + (d.familyCount || 0) + ' 个，未读消息 ' + (d.unreadCount || 0) + ' 条。')
  add(out, 'menu', '常用功能：用药档案，服药记录，消息中心，家庭与照护授权，设置。')
  return out
}

function profiles(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '用药档案。')
  if (d.loading) {
    add(out, 'loading', '正在加载用药档案。')
    return out
  }
  const list = listOf(d.list)
  if (!list.length) add(out, 'empty', '还没有用药档案。')
  list.slice(0, 6).forEach((item, index) => {
    add(out, 'profile-' + index, (item.displayName || '未命名档案') + '，' + (item.typeText || item.relationText || '') + (item.isCurrent ? '，正在查看' : '') + '。')
  })
  const cur = d.current
  if (cur) {
    add(out, 'current', '当前档案，' + (cur.displayName || '') + '。出生日期 ' + (cur.birthText || '未填写') + '，性别 ' + (cur.genderText || '未填写') +
      '，身高 ' + (cur.heightText || '未填写') + '，体重 ' + (cur.weightText || '未填写') + '。紧急联系人 ' + (cur.contactText || '未填写') + '。')
  }
  const meds = listOf(d.medicines)
  meds.slice(0, 5).forEach((med, index) => {
    add(out, 'med-' + index, (med.displayName || '药品') + '，' + (med.spec || '规格未填') + '，' + (med.hasExpiry ? (med.expiryText || '') + '，' + (med.daysLabel || '') : '有效期待补充') + '。')
  })
  return out
}

function profileDetail(page) {
  const d = page.data || {}
  const out = []
  add(out, 'title', '档案详情。')
  if (d.loading) {
    add(out, 'loading', '正在加载档案。')
    return out
  }
  if (d.missing || !d.profile) {
    add(out, 'empty', '档案不存在，或你无权查看。')
    return out
  }
  const p = d.profile
  add(out, 'base', (p.displayName || '') + '，' + (p.typeText || '') + '，' + (p.statusText || '') + '。真实姓名 ' + (p.personNameText || '未填写') +
    '，出生日期 ' + (p.birthText || '未填写') + '，性别 ' + (p.genderText || '未填写') + '，身高 ' + (p.heightText || '未填写') + '，体重 ' + (p.weightText || '未填写') + '。')
  if (p.profileType === 'DEPENDENT') add(out, 'relation', '家属关系，' + (p.dependentRelationText || '未填写') + '。')
  addLong(out, 'history', '既往病史，' + (p.medicalHistory || '未填写') + '。过敏史，' + (p.allergyHistory || '未填写') + '。', 130)
  if (d.editHint) addLong(out, 'hint', d.editHint, 120)
  return out
}

const ADAPTERS = {
  'pages/reminders/reminders': reminders,
  'pages/notifications/notifications': notifications,
  'pages/announcements/announcements': announcements,
  'pages/announcement-detail/announcement-detail': announcementDetail,
  'pages/reminder-detail/reminder-detail': reminderDetail,
  'pages/records/records': records,
  'pages/statistics/statistics': statistics,
  'pages/calendar/calendar': calendar,
  'pages/family/family': family,
  'pages/profile/profile': profile,
  'pages/profiles/profiles': profiles,
  'pages/profile-detail/profile-detail': profileDetail
}

const SKIP_KEY = /^(care|careClass|loading|busy|saving|submitting|error|loadError|failed|missing|open|visible|show|options|index|active|sortDesc|tabs|actions|shortcuts|from|to|today|month|selectedDate|id|.*Id|.*Ids|.*Cls|.*Class|.*Key|.*At|_.*)$/

function generic(page) {
  const out = []
  const title = TITLES[page.route] || '当前页面'
  add(out, 'title', title + '。')
  const seen = new Set()
  const strings = []
  const walk = (value, depth) => {
    if (value == null || strings.length >= 24) return
    if (typeof value === 'string') {
      const text = clean(value)
      if (text.length >= 2 && text.length <= 160 && /[\u4e00-\u9fa5]/.test(text) && !seen.has(text)) {
        seen.add(text)
        strings.push(text)
      }
      return
    }
    if (Array.isArray(value)) {
      if (depth > 2) return
      value.slice(0, 8).forEach(item => walk(item, depth + 1))
      return
    }
    if (typeof value === 'object') {
      if (depth > 2) return
      Object.keys(value).forEach((key) => {
        if (SKIP_KEY.test(key) || /^care/.test(key)) return
        walk(value[key], depth + 1)
      })
    }
  }
  const data = page.data || {}
  Object.keys(data).forEach((key) => {
    if (SKIP_KEY.test(key) || /^care/.test(key)) return
    walk(data[key], 1)
  })
  if (!strings.length) add(out, 'empty', '当前页面暂无可朗读内容。')
  else addLong(out, 'content', strings.join('。'), 130)
  return out
}

function itemsFor(page) {
  if (!page) return []
  const route = page.route || ''
  const adapter = ADAPTERS[route]
  try {
    const items = adapter ? adapter(page) : generic(page)
    return items.filter(item => item && clean(item.text))
  } catch (err) {
    console.warn('[页面朗读] 生成内容失败', err)
    return []
  }
}

module.exports = { itemsFor, TITLES }