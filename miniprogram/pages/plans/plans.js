const api = require('../../utils/api')
const fmt = require('../../utils/format')

/**
 * 在服计划列表由「今天及以后的提醒任务」按 planId 聚合而来。
 * 后端 /reminders 已经做了档案级权限校验，这里不再另外按 profileId 取数。
 * 时间点从任务排期还原（同一时刻跨多天只保留一次），周期取计划上的原始值。
 */
function aggregate(rows) {
  const map = {}
  ;(rows || []).forEach((row) => {
    if (!row.planId) return
    if (!map[row.planId]) {
      map[row.planId] = {
        planId: row.planId,
        medicineName: row.medicineName || '未命名药品',
        dosageText: row.dosageText || '',
        frequencyText: row.frequencyText || '',
        startDate: row.startDate || row.planStartDate || '',
        durationDays: row.planDurationDays || row.durationDays || 0,
        intervalDays: row.planIntervalDays || row.intervalDays || 1,
        taskCount: 0,
        timesSet: {},
        paused: false
      }
    }
    const plan = map[row.planId]
    plan.taskCount++
    plan.paused = plan.paused || !!row.planPausedAt
    const time = fmt.timeText(row.scheduledAt)
    if (time !== '--:--') plan.timesSet[time] = true
  })
  return Object.keys(map).map((id) => {
    const plan = map[id]
    const times = Object.keys(plan.timesSet).sort()
    return Object.assign({}, plan, {
      times,
      timesText: times.length ? times.join(' / ') : '未设置时间点',
      editTimes: times.join(','),
      editDuration: String(plan.durationDays || ''),
      editInterval: String(plan.intervalDays || 1),
      expanded: false
    })
  })
}

function parseTimes(text) {
  const parts = String(text || '').split(/[,，\s]+/).filter(Boolean)
  const times = []
  for (let i = 0; i < parts.length; i++) {
    const m = parts[i].match(/^(\d{1,2}):(\d{2})$/)
    if (!m || Number(m[1]) > 23 || Number(m[2]) > 59) return null
    const value = (m[1].length === 1 ? '0' + m[1] : m[1]) + ':' + m[2]
    if (times.indexOf(value) === -1) times.push(value)
  }
  return times.length ? times.sort() : null
}

function parsePositiveInt(text, min, max) {
  const m = String(text || '').trim().match(/^\d+$/)
  if (!m) return null
  const value = Number(m[0])
  return value >= min && value <= max ? value : null
}

Page({
  data: {
    plans: [],
    loading: true
  },

  onLoad(options) {
    // 从服药日历页点「管理」跳转过来时，自动展开对应计划
    this.focusPlanId = (options && options.planId) || ''
    this.focusWarned = false
  },

  onShow() {
    this.load()
  },

  onPullDownRefresh() {
    this.load().then(() => wx.stopPullDownRefresh())
  },

  load() {
    return api.listReminders('')
      .then((rows) => {
        const plans = aggregate(rows)
        if (this.focusPlanId) {
          const index = plans.findIndex((p) => p.planId === this.focusPlanId)
          if (index >= 0) plans[index].expanded = true
          else if (!this.focusWarned) {
            // 日历列的是「本月涉及的计划」，含已结束的；这里只列仍有待服剂次的计划
            this.focusWarned = true
            wx.showToast({ title: '该计划暂无待服剂次', icon: 'none' })
          }
        }
        this.setData({ plans, loading: false })
      })
      .catch(() => this.setData({ loading: false }))
  },

  toggle(e) {
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['plans[' + index + '].expanded']: !this.data.plans[index].expanded })
  },

  onTimesInput(e) {
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['plans[' + index + '].editTimes']: e.detail.value })
  },

  onDurationInput(e) {
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['plans[' + index + '].editDuration']: e.detail.value })
  },

  onIntervalInput(e) {
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['plans[' + index + '].editInterval']: e.detail.value })
  },

  saveTimes(e) {
    const index = Number(e.currentTarget.dataset.index)
    const plan = this.data.plans[index]
    const times = parseTimes(plan.editTimes)
    if (!times) {
      wx.showToast({ title: '时间点格式应为 HH:mm，多个用逗号分隔', icon: 'none' })
      return
    }
    wx.showModal({
      title: '调整服药时间',
      content: '把「' + plan.medicineName + '」的服药时间改为 ' + times.join('、') + '？排期会重算，已确认过的剂次原样保留。',
      success: (res) => {
        if (!res.confirm) return
        wx.showLoading({ title: '提交中' })
        api.updatePlanTimes(plan.planId, { times })
          .then(() => {
            wx.hideLoading()
            wx.showToast({ title: '时间点已更新', icon: 'success' })
            return this.load()
          })
          .catch(() => wx.hideLoading())
      }
    })
  },

  saveCycle(e) {
    const index = Number(e.currentTarget.dataset.index)
    const plan = this.data.plans[index]
    const durationDays = parsePositiveInt(plan.editDuration, 1, 365)
    const intervalDays = parsePositiveInt(plan.editInterval, 1, 30)
    if (durationDays === null || intervalDays === null) {
      wx.showToast({ title: '持续 1~365 天、间隔 1~30 天', icon: 'none' })
      return
    }
    wx.showModal({
      title: '调整用药周期',
      content: '改为持续 ' + durationDays + ' 天、每 ' + intervalDays + ' 天一次？缺失剂次会补上，多余的会作废。',
      success: (res) => {
        if (!res.confirm) return
        wx.showLoading({ title: '提交中' })
        api.updatePlanCycle(plan.planId, { durationDays, intervalDays })
          .then(() => {
            wx.hideLoading()
            wx.showToast({ title: '周期已更新', icon: 'success' })
            return this.load()
          })
          .catch(() => wx.hideLoading())
      }
    })
  },

  stopPlan(e) {
    const index = Number(e.currentTarget.dataset.index)
    const plan = this.data.plans[index]
    wx.showModal({
      title: '停止计划',
      content: '停止「' + plan.medicineName + '」后，待服剂次会作废，已发生的服药记录会原样保留，可在「过往计划」中溯源。若只是暂时不想被提醒，请选「暂停提醒」。',
      confirmText: '停止计划',
      confirmColor: '#b23c33',
      success: (res) => {
        if (!res.confirm) return
        wx.showLoading({ title: '提交中' })
        api.deletePlan(plan.planId)
          .then(() => {
            wx.hideLoading()
            wx.showToast({ title: '计划已停止', icon: 'success' })
            return this.load()
          })
          .catch(() => wx.hideLoading())
      }
    })
  },

  /** 暂停与恢复是同一组互斥状态的两个方向，共用一个处理入口 */
  pauseResume(e) {
    const index = Number(e.currentTarget.dataset.index)
    const mode = e.currentTarget.dataset.mode
    const plan = this.data.plans[index]
    if (!plan) return
    const pause = mode === 'pause'
    wx.showModal({
      title: pause ? '暂停提醒' : '恢复提醒',
      content: pause
        ? '暂停「' + plan.medicineName + '」后，未来的待服提醒会作废，计划与已记录的服药事实保留，之后可随时恢复。'
        : '恢复「' + plan.medicineName + '」后，将按原时间规则继续提醒；暂停期间错过的剂次记为「跳过」，不算漏服。',
      confirmText: pause ? '暂停' : '恢复',
      confirmColor: '#2f6fed',
      success: (res) => {
        if (!res.confirm) return
        wx.showLoading({ title: '提交中' })
        ;(pause ? api.pausePlan(plan.planId) : api.resumePlan(plan.planId))
          .then(() => {
            wx.hideLoading()
            wx.showToast({ title: pause ? '提醒已暂停' : '提醒已恢复', icon: 'success' })
            // 暂停后该计划不再有待服剂次，会从本列表消失；恢复后重新出现
            return this.load()
          })
          .catch(() => wx.hideLoading())
      }
    })
  }
})
