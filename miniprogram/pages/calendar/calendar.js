const api = require('../../utils/api')
const fmt = require('../../utils/format')

/**
 * 管理弹窗的动作菜单。基础三项与 Web 端 ReminderCalendarView.vue 的 PLAN_ACTIONS 同源；
 * 「暂停 / 恢复」按计划当前状态二选一，「停止」保留原计划和历史。
 */
const BASE_ACTIONS = [
  { key: 'times', name: '修改服药时间', subname: '改每天几点吃，应用到计划内每一天' },
  { key: 'cycle', name: '调整用药周期', subname: '改一共吃多久、隔几天吃一次' },
  { key: 'medicine', name: '修改药品', subname: '药名选错了在这里更正' }
]
const PLAN_ACTIONS = BASE_ACTIONS.concat([
  { key: 'pause', name: '暂停提醒', subname: '保留计划与记录，稍后可恢复' },
  { key: 'delete', name: '停止提醒', subname: '作废尚未确认的提醒；已记录的事实保留', danger: true }
])
const PLAN_ACTIONS_PAUSED = BASE_ACTIONS.concat([
  { key: 'resume', name: '恢复提醒', subname: '按原时间规则继续提醒，暂停期间记为跳过' },
  { key: 'delete', name: '停止提醒', subname: '作废尚未确认的提醒；已记录的事实保留', danger: true }
])

/**
 * 与 Web 端 ReminderPlanSheet 一致：次数由服药时间数量决定，最多 4 次。
 * 默认时间点也和 Web 端逐字相同，步进器增减时才依次取用。
 */
const DEFAULT_TIMES = ['08:00', '12:00', '18:00', '21:00']
const MAX_DOSES = DEFAULT_TIMES.length
const MAX_INTERVAL_DAYS = 30

function pad(n) {
  return n < 10 ? '0' + n : '' + n
}

function monthLabel(month) {
  const parts = String(month || '').split('-')
  return parts.length === 2 ? Number(parts[0]) + '年' + Number(parts[1]) + '月' : ''
}

function shift(month, delta) {
  const parts = String(month).split('-').map(Number)
  const d = new Date(parts[0], parts[1] - 1 + delta, 1)
  return d.getFullYear() + '-' + pad(d.getMonth() + 1)
}

/** 与 Web 端 utils/format.js 的 intervalLabel 保持一致：隔日不是「每 2 天」 */
function intervalLabel(days) {
  const interval = Math.max(1, Math.round(Number(days) || 1))
  if (interval === 1) return '每天'
  if (interval === 2) return '隔日'
  return '每 ' + interval + ' 天'
}

/** 与 Web 端 utils/format.js 的 doseDayCount 同源：服药日数由周期长度与间隔推导 */
function doseDayCount(days, interval) {
  const d = Math.max(0, Math.floor(Number(days) || 0))
  const i = Math.max(1, Math.round(Number(interval) || 1))
  return d <= 0 ? 0 : Math.floor((d - 1) / i) + 1
}

function dateLabels(startDate, days) {
  const parts = String(startDate || '').slice(0, 10).split('-')
  if (parts.length !== 3) return null
  const start = new Date(Number(parts[0]), Number(parts[1]) - 1, Number(parts[2]), 12)
  const end = new Date(start)
  end.setDate(end.getDate() + days - 1)
  const text = (d) => (d.getMonth() + 1) + ' 月 ' + d.getDate() + ' 日'
  return { start: text(start), end: text(end) }
}

/** 与 Web 端 ReminderPeriodSheet 的 preview 同源：改动在保存前就看得见 */
function cyclePreviewOf(startDate, days, interval) {
  const labels = dateLabels(startDate, days)
  if (!labels) return ''
  return labels.start + ' 起共 ' + days + ' 天，至 ' + labels.end + '；'
    + intervalLabel(interval) + '服药，共 ' + doseDayCount(days, interval) + ' 个服药日'
}

/** 与 Web 端 ReminderPeriodSheet 的 impact 同源：明确告知会补出还是取消待服提醒 */
function cycleImpactOf(plan, days, interval) {
  const currentDays = Number(plan.durationDays) || 0
  const currentInterval = Math.max(1, Math.round(Number(plan.intervalDays) || 1))
  const parts = []
  if (currentDays && days !== currentDays) {
    parts.push(days > currentDays
      ? '周期延长 ' + (days - currentDays) + ' 天'
      : '周期缩短 ' + (currentDays - days) + ' 天')
  }
  if (interval !== currentInterval) {
    parts.push('服药间隔由「' + intervalLabel(currentInterval) + '」改为「' + intervalLabel(interval)
      + '」，服药日' + (interval > currentInterval ? '减少' : '增加'))
  }
  if (!parts.length) return '周期与服药间隔都没有变化。'
  return parts.join('；') + '；待服药提醒会按新周期补出或取消，已确认或已漏服的记录会保留。'
}

/** 10 月 18 日 起 · 共 3 天（至 10 月 20 日）· 每天服药 */
function periodTextOf(plan) {
  if (!plan.startDate || !plan.durationDays) return '周期未知'
  const parts = String(plan.startDate).slice(0, 10).split('-')
  if (parts.length !== 3) return '周期未知'
  const start = new Date(Number(parts[0]), Number(parts[1]) - 1, Number(parts[2]), 12)
  const end = new Date(start)
  end.setDate(end.getDate() + Number(plan.durationDays) - 1)
  return (start.getMonth() + 1) + ' 月 ' + start.getDate() + ' 日 起 · 共 ' + plan.durationDays
    + ' 天（至 ' + (end.getMonth() + 1) + ' 月 ' + end.getDate() + ' 日）· '
    + intervalLabel(plan.intervalDays) + '服药'
}

/** 与 Web 端 ReminderCalendarView.vue 的 hintText 同源（暂停行为为小程序先行） */
function hintTextOf(plan) {
  const source = plan.sourceLabel || '未知来源'
  if (plan.deleted) return '计划已停止，以下只是它留下的记录 · ' + source
  if (plan.paused) return '提醒已暂停，可在「管理」里恢复 · ' + source
  if (!plan.canEdit) return plan.blockReason || '当前账号不能修改该计划'
  if (plan.pendingCount) return '计划内待服 ' + plan.pendingCount + ' 次 · ' + source
  return '计划内已无待服药提醒（历史记录仍保留）· ' + source
}

// 同药同周期也可能是不同计划，日历标记和管理目标仅按计划 ID 对应。
function dedupePlans(plans) {
  const unique = new Map()
  for (const plan of plans || []) {
    if (plan.planId && !unique.has(plan.planId)) unique.set(plan.planId, {
      ...plan, groupPlanIds: [plan.planId], mergedCount: 1
    })
  }
  return Array.from(unique.values())
}

function idsToMap(ids) {
  const map = {}
  ;(ids || []).forEach((id) => { map[id] = true })
  return map
}

/** 选中某组时，组内所有 planId 的标记/明细都算「高亮」 */
function activeIdsOf(groups, selectedPlanId) {
  if (!selectedPlanId) return null
  const group = (groups || []).find((g) => g.planId === selectedPlanId)
  return group ? idsToMap(group.groupPlanIds) : null
}

/** 把后端按「有剂次的日期」返回的 days 铺成 7 列月历，前面补当月 1 号的星期偏移 */
function buildCells(month, days, selectedPlanId, activeIds) {
  const parts = String(month).split('-').map(Number)
  const lead = new Date(parts[0], parts[1] - 1, 1).getDay()
  const total = new Date(parts[0], parts[1], 0).getDate()
  const byDate = {}
  ;(days || []).forEach((day) => { byDate[day.date] = day })
  const today = fmt.todayStr()
  const cells = []
  for (let i = 0; i < lead; i++) cells.push({ key: 'blank-' + i, blank: true })
  for (let d = 1; d <= total; d++) {
    const date = parts[0] + '-' + pad(parts[1]) + '-' + pad(d)
    const info = byDate[date]
    // 一个计划一个标记：环色=哪条计划，芯色=该计划当天的汇总状态
    const marks = (info && info.planMarks ? info.planMarks : []).map((m) => ({
      key: m.planId,
      color: m.color || '#c8d2e0',
      statusCls: 'mark--' + String(m.status || 'pending').toLowerCase(),
      dim: !!selectedPlanId && (activeIds ? !activeIds[m.planId] : m.planId !== selectedPlanId)
    }))
    cells.push({
      key: date,
      date,
      blank: false,
      dayNumber: d,
      hasData: !!info,
      marks,
      isToday: date === today,
      statusCls: info && info.status ? 'cal-cell--' + String(info.status).toLowerCase() : '',
      expected: info ? info.expected : 0,
      taken: info ? info.taken : 0
    })
  }
  return cells
}

function decoratePlans(plans, selectedPlanId) {
  return (plans || []).map((p) => Object.assign({}, p, {
    color: p.color || '#c8d2e0',
    timesText: (p.times || []).join(' / ') || '未设置时间点',
    periodText: periodTextOf(p),
    hintText: hintTextOf(p),
    isActive: !!selectedPlanId && selectedPlanId === p.planId
  }))
}

function decorateItems(items) {
  return (items || []).map((item) => {
    const meta = fmt.statusMeta(item.status)
    return Object.assign({}, item, {
      time: fmt.timeText(item.scheduledAt),
      statusText: meta.text,
      statusCls: meta.cls
    })
  })
}

/** 时间点由原生 picker 生成，这里只兜底校验 HH:mm，不排序、不去重（与 Web 端一致） */
function isTimeText(value) {
  return /^([01]\d|2[0-3]):[0-5]\d$/.test(String(value || ''))
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    weekdays: ['日', '一', '二', '三', '四', '五', '六'],
    actions: PLAN_ACTIONS,
    month: '',
    monthText: '',
    cells: [],
    days: [],
    summary: {},
    rateText: '暂无数据',
    plans: [],
    range: null,
    selectedDate: '',
    selectedDay: null,
    profileName: '未选择档案',
    selectedPlanId: '',
    selectedPlanName: '',
    loading: true,
    // 管理动作弹窗
    manageOpen: false,
    managePlan: null,
    // 二级表单弹窗：与 Web 端 ReminderPlanSheet / ReminderPeriodSheet / MedicinePicker 同款
    formOpen: false,
    formType: '',
    formTitle: '',
    // 改服药时间
    timeRows: [],
    doseCount: 1,
    dosageInput: '',
    // 调周期
    cycleDuration: 7,
    cycleInterval: 1,
    cyclePreview: '',
    cycleImpact: '',
    // 改药品
    medicineKeyword: '',
    medicineOptions: [],
    medicineSelectedId: '',
    submitting: false
  },

  onLoad(options) {
    this.profileId = (options && options.profileId) || ''
    const now = new Date()
    this.loadSeq = 0
    this.rawPlans = []
    this.planGroups = []
    this.allMedicines = []
    this.setData({ month: now.getFullYear() + '-' + pad(now.getMonth() + 1) })
  },

  onShow() {
    if (require('../../utils/ai-media').returning(this)) return
    // 从「切换档案」页返回时档案已变，重新取档案名与日历
    this.load({ withProfile: true })
  },

  onPullDownRefresh() {
    this.load({ withProfile: true }).then(() => wx.stopPullDownRefresh())
  },

  load(options) {
    const opts = options || {}
    // 切档案/翻月/提交改动时旧请求可能后到，用序号丢弃过期响应；
    // 自初始化，避免 onLoad 尚未执行时 ++undefined 得到 NaN 而把首个响应也丢掉
    this.loadSeq = (this.loadSeq || 0) + 1
    const seq = this.loadSeq
    const jobs = [api.getCalendar({ month: this.data.month, ...(this.profileId ? { profileId: this.profileId } : {}) })]
    if (opts.withProfile) jobs.push(api.getMe(), api.listProfiles())

    return Promise.all(jobs)
      .then((res) => {
        if (seq !== this.loadSeq) return
        const data = res[0] || {}
        const month = data.month || this.data.month
        const summary = data.summary || {}
        this.rawPlans = data.plans || []
        this.planGroups = dedupePlans(this.rawPlans)
        // 计划被删除后，原来选中的组可能已经不存在，别留着一个指向空组的筛选
        const group = this.planGroups.find((g) => g.planId === this.data.selectedPlanId)
        const selectedPlanId = group ? this.data.selectedPlanId : ''
        const activeIds = activeIdsOf(this.planGroups, selectedPlanId)
        const patch = {
          month,
          monthText: monthLabel(month),
          days: data.days || [],
          cells: buildCells(month, data.days, selectedPlanId, activeIds),
          summary,
          rateText: summary.rate === null || summary.rate === undefined
            ? '暂无数据' : summary.rate + '%',
          plans: decoratePlans(this.planGroups, selectedPlanId),
          range: data.range || null,
          selectedDate: '',
          selectedDay: null,
          selectedPlanId,
          selectedPlanName: group ? group.medicineName : '',
          loading: false
        }
        if (opts.withProfile) {
          const me = res[1] || {}
          const profiles = Array.isArray(res[2]) ? res[2] : []
          const current = profiles.find((p) => p.id === (this.profileId || me.currentProfileId))
          patch.profileId = this.profileId || (current && current.id) || ''
          patch.profileName = current ? current.displayName : (this.profileId ? '授权照护档案' : '尚未创建本人档案')
        }
        this.setData(patch)
      })
      .catch(() => {
        if (seq === this.loadSeq) this.setData({ loading: false })
      })
  },

  /** 筛选只改本地视图，不必重新请求服务端 */
  refreshLocal() {
    const selectedPlanId = this.data.selectedPlanId
    const activeIds = activeIdsOf(this.planGroups, selectedPlanId)
    const group = (this.planGroups || []).find((p) => p.planId === selectedPlanId)
    const patch = {
      cells: buildCells(this.data.month, this.data.days, selectedPlanId, activeIds),
      plans: decoratePlans(this.planGroups, selectedPlanId),
      selectedPlanName: group ? group.medicineName : ''
    }
    if (this.data.selectedDate) {
      const day = (this.data.days || []).find((d) => d.date === this.data.selectedDate)
      if (day) patch.selectedDay = this.dayDetail(day, selectedPlanId, activeIds)
    }
    this.setData(patch)
  },

  dayDetail(day, selectedPlanId, activeIds) {
    const items = (day.items || []).filter((i) => !selectedPlanId ||
      (activeIds ? !!activeIds[i.planId] : i.planId === selectedPlanId))
    return {
      date: day.date,
      dateText: fmt.dateText(day.date + 'T00:00'),
      items: decorateItems(items)
    }
  },

  shiftMonth(e) {
    const delta = Number(e.currentTarget.dataset.delta)
    const month = shift(this.data.month, delta)
    const range = this.data.range
    if (range && (month < range.firstMonth || month > range.lastMonth)) {
      wx.showToast({ title: '没有更多服药记录', icon: 'none' })
      return
    }
    // 换月后上月的计划筛选不再适用，清掉避免整月标记都被淡化
    this.setData({ month, selectedPlanId: '', selectedPlanName: '', selectedDate: '', selectedDay: null, loading: true })
    this.load()
  },

  onCell(e) {
    const date = e.currentTarget.dataset.date
    if (!date || !e.currentTarget.dataset.has) {
      this.setData({ selectedDate: '', selectedDay: null })
      return
    }
    const day = (this.data.days || []).find((d) => d.date === date)
    if (!day) return
    this.setData({
      selectedDate: date,
      selectedDay: this.dayDetail(day, this.data.selectedPlanId,
        activeIdsOf(this.planGroups, this.data.selectedPlanId))
    })
  },

  closeDay() {
    this.setData({ selectedDate: '', selectedDay: null })
  },

  togglePlan(e) {
    const planId = e.currentTarget.dataset.planId || ''
    this.setData({ selectedPlanId: this.data.selectedPlanId === planId ? '' : planId })
    this.refreshLocal()
  },

  clearFilter() {
    if (!this.data.selectedPlanId) return
    this.setData({ selectedPlanId: '' })
    this.refreshLocal()
  },

  goProfiles() {
    wx.navigateTo({ url: '/pages/profiles/profiles' })
  },

  /* --------------------- 管理：原地弹窗，不跳页 --------------------- */

  /** catchtap 阻止冒泡，避免点「管理」时误触发整条计划的筛选 */
  async managePlan(e) {
    const planId = e.currentTarget.dataset.planId
    const plan = (this.data.plans || []).find((p) => p.planId === planId)
    if (!plan) return
    let detail
    try { detail = await api.getPlanHistory(planId) } catch (err) { return }
    if (!detail || detail.id !== planId || detail.profileId !== this.data.profileId) return
    if (detail.shared || detail.canStop && !detail.canManage) {
      wx.navigateTo({ url: '/pages/plan-list/plan-list?profileId=' + encodeURIComponent(detail.profileId)
        + '&planId=' + encodeURIComponent(planId) })
      return
    }
    // 是否可调整由服务端判定（canEdit / blockReason），前端不自作判断；
    // 但每条卡片都有按钮，不可用时把原因说清楚，而不是让按钮点不动。
    if (!plan.canEdit || !detail.canManage) {
      wx.showModal({
        title: '无法管理该计划',
        content: plan.deleted
          ? '计划已删除，只保留历史服药记录，不能再修改。'
          : (plan.blockReason || '当前账号没有修改该计划的权限。'),
        showCancel: false
      })
      return
    }
    this.setData({
      manageOpen: true,
      managePlan: { ...plan, revision: detail.revision, profileId: detail.profileId },
      actions: (plan.paused ? PLAN_ACTIONS_PAUSED : PLAN_ACTIONS).filter(a => a.key !== 'delete' || detail.canStop)
    })
  },

  closeManage() {
    this.setData({ manageOpen: false, managePlan: null })
  },

  chooseAction(e) {
    const key = e.currentTarget.dataset.action
    const plan = this.data.managePlan
    if (!plan) return
    // 关掉动作菜单再打开对应表单，等价于 Web 端 action-sheet 的 close-on-click-action
    this.setData({ manageOpen: false })
    if (key === 'delete') {
      this.confirmDelete(plan)
      return
    }
    if (key === 'pause') {
      wx.showModal({
        title: '暂停提醒',
        content: '「' + plan.medicineName + '」未来的待服提醒会被作废（共 '
          + (plan.pendingCount || 0) + ' 次），计划与已记录的服药事实全部保留，之后可随时恢复。',
        cancelText: '取消',
        cancelColor: '#16191f',
        confirmText: '暂停',
        confirmColor: '#16191f',
        success: (res) => {
          if (res.confirm) this.runSubmit(api.pausePlan(plan.planId), '提醒已暂停')
        }
      })
      return
    }
    if (key === 'resume') {
      wx.showModal({
        title: '恢复提醒',
        content: '「' + plan.medicineName + '」将按原时间规则继续提醒。暂停期间错过的剂次会记为「跳过」，不算漏服。',
        cancelText: '取消',
        cancelColor: '#16191f',
        confirmText: '恢复',
        confirmColor: '#16191f',
        success: (res) => {
          if (res.confirm) this.runSubmit(api.resumePlan(plan.planId), '提醒已恢复')
        }
      })
      return
    }
    if (key === 'times') {
      const raw = (plan.times && plan.times.length)
        ? plan.times.slice(0, MAX_DOSES) : [DEFAULT_TIMES[0]]
      const rows = raw.map((value, i) => ({ key: 't' + i, value: String(value) }))
      this.setData({
        formOpen: true, formType: 'times', formTitle: '修改服药时间与用法用量',
        timeRows: rows, doseCount: rows.length,
        dosageInput: plan.dosageText || '',
        submitting: false
      })
    } else if (key === 'cycle') {
      const d = Math.min(365, Math.max(1, Math.round(Number(plan.durationDays) || 7)))
      const i = Math.min(MAX_INTERVAL_DAYS, Math.max(1, Math.round(Number(plan.intervalDays) || 1)))
      this.setData({
        formOpen: true, formType: 'cycle', formTitle: '调整用药周期',
        cycleDuration: d, cycleInterval: i,
        cyclePreview: cyclePreviewOf(plan.startDate, d, i),
        cycleImpact: cycleImpactOf(plan, d, i),
        submitting: false
      })
    } else if (key === 'medicine') {
      this.setData({
        formOpen: true, formType: 'medicine', formTitle: '修改药品',
        medicineKeyword: '', medicineSelectedId: plan.medicineId || '',
        medicineOptions: [], submitting: false
      })
      // 目录只拉一次，之后搜索在本地过滤（与 Web 端 MedicinePicker 一致）
      this.loadMedicines()
    }
  },

  closeForm() {
    this.setData({ formOpen: false, formType: '', managePlan: null })
  },

  /* --------------------- 表单 1：修改服药时间与用法用量 --------------------- */

  onDosageInput(e) { this.setData({ dosageInput: e.detail.value }) },

  /** 步进器：次数由时间点数量决定，增减时自动增删时间点 */
  changeDoseCount(e) {
    this.setDoseCount(this.data.timeRows.length + Number(e.currentTarget.dataset.delta))
  },

  setDoseCount(target) {
    const n = Math.min(MAX_DOSES, Math.max(1, Math.round(Number(target) || 1)))
    const rows = this.data.timeRows.slice()
    while (rows.length < n) {
      rows.push({ key: 't' + rows.length, value: DEFAULT_TIMES[rows.length] || '20:00' })
    }
    while (rows.length > n) rows.pop()
    this.setData({ timeRows: rows, doseCount: n })
  },

  /** 显式追加：新时间点排在末尾，不打乱已有任务按位置对应的关系 */
  addTime() {
    if (this.data.timeRows.length >= MAX_DOSES) {
      wx.showToast({ title: '最多设置 ' + MAX_DOSES + ' 个服药时间', icon: 'none' })
      return
    }
    this.setDoseCount(this.data.timeRows.length + 1)
  },

  onTimeChange(e) {
    const index = Number(e.currentTarget.dataset.index)
    const rows = this.data.timeRows.slice()
    if (!rows[index]) return
    rows[index] = Object.assign({}, rows[index], { value: e.detail.value })
    this.setData({ timeRows: rows })
  },

  /* --------------------- 表单 2：调整用药周期 --------------------- */

  changeCycle(e) {
    const field = e.currentTarget.dataset.field
    const delta = Number(e.currentTarget.dataset.delta)
    const duration = field === 'duration'
      ? this.data.cycleDuration + delta : this.data.cycleDuration
    const interval = field === 'interval'
      ? this.data.cycleInterval + delta : this.data.cycleInterval
    this.setCycleValues(duration, interval)
  },

  setCycleValues(duration, interval) {
    const plan = this.data.managePlan || {}
    const d = Math.min(365, Math.max(1, Math.round(Number(duration) || 1)))
    const i = Math.min(MAX_INTERVAL_DAYS, Math.max(1, Math.round(Number(interval) || 1)))
    this.setData({
      cycleDuration: d, cycleInterval: i,
      cyclePreview: cyclePreviewOf(plan.startDate, d, i),
      cycleImpact: cycleImpactOf(plan, d, i)
    })
  },

  /* --------------------- 表单 3：修改药品（点选即生效） --------------------- */

  loadMedicines() {
    return api.listMedicines('')
      .then((rows) => {
        this.allMedicines = rows || []
        this.applyMedicineFilter(this.data.medicineKeyword)
      })
      .catch(() => {
        this.allMedicines = []
        this.applyMedicineFilter('')
      })
  },

  applyMedicineFilter(keyword) {
    const text = String(keyword || '').trim()
    const options = (this.allMedicines || []).filter((m) =>
      !text || String(m.displayName || '').indexOf(text) >= 0 ||
      String(m.genericName || '').indexOf(text) >= 0)
      .map((m) => Object.assign({}, m, {
        selected: m.id === this.data.medicineSelectedId,
        subText: (m.categoryName || '') + ' · 说明书 ' +
          ((m.leaflet && m.leaflet.versionLabel) || '-')
      }))
    this.setData({ medicineOptions: options })
  },

  onMedicineKeyword(e) {
    const keyword = e.detail.value
    this.setData({ medicineKeyword: keyword })
    this.applyMedicineFilter(keyword)
  },

  /** 特殊药品当场说明原因；普通药品点选即提交，真正的闸门仍在服务端 */
  onPickMedicine(e) {
    const id = e.currentTarget.dataset.id
    if (e.currentTarget.dataset.special) {
      wx.showToast({ title: '特殊管理药品不能在客户端直接选用', icon: 'none' })
      return
    }
    const plan = this.data.managePlan
    if (!plan) return
    const options = (this.data.medicineOptions || []).map((m) =>
      Object.assign({}, m, { selected: m.id === id }))
    this.setData({ medicineSelectedId: id, medicineOptions: options })
    if (id === plan.medicineId) {
      wx.showToast({ title: '药品没有变化', icon: 'none' })
      this.closeForm()
      return
    }
    this.runSubmit(api.updatePlanMedicine(plan.planId, { medicineId: id }), '药品已更正')
  },

  /* --------------------- 提交与确认 --------------------- */

  confirmDelete(plan) {
    wx.showModal({
      title: '停止提醒',
      content: '「' + plan.medicineName + '」计划内尚未确认的提醒会被作废（共 '
        + (plan.pendingCount || 0) + ' 次）。已经记录的服药事实会保留，并标注为「计划已停止」，不会被删除。停止的是小程序提醒，不代表停止用药。',
      cancelText: '取消',
      cancelColor: '#16191f',
      confirmText: '停止',
      confirmColor: '#16191f',
      success: (res) => {
        if (!res.confirm) return
        const job = api.planAction(plan.planId, 'stop', { profileId: plan.profileId, revision: plan.revision })
          .then(result => {
            if (!result || result.id !== plan.planId || result.status !== 'STOPPED') throw new Error('请刷新核对计划状态')
          })
        this.runSubmit(job, '提醒已停止')
      }
    })
  },

  submitForm() {
    const plan = this.data.managePlan
    if (!plan || this.data.submitting) return
    const type = this.data.formType
    let job = null
    let successText = ''
    if (type === 'times') {
      const times = (this.data.timeRows || []).map((r) => String(r.value || ''))
      if (!times.length || !times.every(isTimeText)) {
        wx.showToast({ title: '服药时间格式应为 HH:mm', icon: 'none' })
        return
      }
      job = api.updatePlanTimes(plan.planId, { times, dosageText: this.data.dosageInput })
      successText = '服药时间已更新'
    } else if (type === 'cycle') {
      const d = this.data.cycleDuration
      const i = this.data.cycleInterval
      if (!(d >= 1 && d <= 365) || !(i >= 1 && i <= MAX_INTERVAL_DAYS)) {
        wx.showToast({ title: '持续 1~365 天、间隔 1~30 天', icon: 'none' })
        return
      }
      job = api.updatePlanCycle(plan.planId, { durationDays: d, intervalDays: i })
      successText = '周期已更新'
    }
    if (job) this.runSubmit(job, successText)
  },

  /** 统一处理提交态：成功后关闭全部弹层并重载日历（计划改动可能跨月） */
  runSubmit(job, successText) {
    this.setData({ submitting: true })
    wx.showLoading({ title: '提交中' })
    return Promise.resolve(job)
      .then(() => {
        wx.hideLoading()
        wx.showToast({ title: successText, icon: 'success' })
        this.setData({
          formOpen: false, formType: '', manageOpen: false,
          managePlan: null, submitting: false
        })
        return this.load()
      })
      .catch(() => {
        wx.hideLoading()
        this.setData({ submitting: false })
      })
  }
})
