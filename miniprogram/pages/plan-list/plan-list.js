const api = require('../../utils/api')

const app = getApp()

/**
 * 计划列表与「过往计划」共用 /reminders/plan-history 的查询：
 * PLANS 是未删除计划的全集，其余是状态页签。
 * 不另建接口，是因为状态判定、权限与字段口径必须与历史页完全一致，
 * 两套查询迟早会把"未启用"和"已暂停"解释成不同的东西。
 */
const TABS = [
  { key: 'PLANS', label: '全部' },
  { key: 'ACTIVE', label: '提醒中' },
  { key: 'DISABLED', label: '未启用' },
  { key: 'PAUSED', label: '已暂停' },
  { key: 'ENDED', label: '已结束' }
]

const STATUS_CLASS = {
  ACTIVE: 'tag--blue',
  DISABLED: 'tag--green',
  PAUSED: 'tag--orange',
  ENDED: 'tag--gray',
  STOPPED: 'tag--gray',
  DELETED: 'tag--red'
}

function decorate(item) {
  const times = item.times || []
  const interval = Number(item.intervalDays || 1)
  const duration = Number(item.durationDays || 0)
  const cycle = []
  if (duration > 0) cycle.push('共 ' + duration + ' 天')
  if (interval > 1) cycle.push('每 ' + interval + ' 天一次')
  return Object.assign({}, item, {
    key: item.id,
    statusCls: STATUS_CLASS[item.historyStatus] || 'tag--gray',
    timesText: times.length ? times.join(' / ') : '未记录时间点',
    periodText: (item.startDate || '—') + ' 至 ' + (item.endDate || '—'),
    cycleText: cycle.join(' · '),
    dosageLine: item.dosageText || item.frequencyText || '未记录用法用量',
    canEnable: item.historyStatus === 'DISABLED',
    canResume: item.historyStatus === 'PAUSED'
  })
}

Page({
  data: {
    tabs: TABS,
    status: 'PLANS',
    items: [],
    total: 0,
    page: 1,
    pageSize: 20,
    loading: true
  },

  onLoad() {
    this.profileId = app.globalData.profileId || ''
    this.busy = false
    // 切换页签会连续发起请求；旧响应回来时不能覆盖当前页签的数据
    this.loadSeq = 0
  },

  onShow() {
    this.load(false)
  },

  onPullDownRefresh() {
    this.load(false).then(() => wx.stopPullDownRefresh())
  },

  ensureProfile() {
    if (this.profileId) return Promise.resolve(this.profileId)
    return Promise.all([api.getMe(), api.listProfiles()])
      .then(([me, profiles]) => {
        const list = profiles || []
        const id = (me && me.currentProfileId) || (list[0] && list[0].id) || ''
        this.profileId = id
        if (id) app.globalData.profileId = id
        return id
      })
  },

  load(append) {
    // 首次加载/切换页签允许并发，用序号丢弃旧响应；加载更多则避免重复请求同一页
    if (append && this.busy) return Promise.resolve()
    const seq = ++this.loadSeq
    this.busy = true
    return this.ensureProfile()
      .then((profileId) => {
        if (!profileId) {
          this.setData({ items: [], total: 0, loading: false })
          return
        }
        const page = append ? this.data.page + 1 : 1
        if (!append) this.setData({ loading: true })
        return api.listPlanHistory({
          profileId,
          status: this.data.status,
          page
        }).then((data) => {
          if (seq !== this.loadSeq) return
          const rows = (data.items || []).map(decorate)
          this.setData({
            items: append ? this.data.items.concat(rows) : rows,
            total: data.total || 0,
            page: data.page || page,
            pageSize: data.pageSize || 20,
            loading: false
          })
        })
      })
      .catch(() => {
        if (seq === this.loadSeq) this.setData({ loading: false })
      })
      .then(() => {
        if (seq === this.loadSeq) this.busy = false
      })
  },

  switchStatus(e) {
    const status = e.currentTarget.dataset.key
    if (status === this.data.status) return
    this.setData({ status, items: [], total: 0, page: 1 })
    this.load(false)
  },

  loadMore() {
    if (this.data.items.length >= this.data.total) return
    this.load(true)
  },

  /** 未启用的计划只是保存了配置，开启后才按时间规则排期 */
  enablePlan(e) {
    const item = this.data.items[Number(e.currentTarget.dataset.index)]
    if (!item || this.busy) return
    wx.showModal({
      title: '开启用药提醒',
      content: '开启「' + item.medicineName + '」后，将按 ' + item.timesText +
        ' 从现在起提醒；已经过去的时刻记为跳过，不算漏服。',
      confirmText: '开启',
      confirmColor: '#2f7bf6',
      success: (res) => {
        if (!res.confirm) return
        wx.showLoading({ title: '开启中' })
        api.enablePlan(item.id)
          .then(() => {
            wx.hideLoading()
            wx.showToast({ title: '提醒已开启', icon: 'success' })
            return this.load(false)
          })
          .catch(() => wx.hideLoading())
      }
    })
  },

  resumePlan(e) {
    const item = this.data.items[Number(e.currentTarget.dataset.index)]
    if (!item || this.busy) return
    wx.showModal({
      title: '恢复提醒',
      content: '恢复「' + item.medicineName + '」后，将按原时间规则继续提醒；暂停期间错过的剂次记为跳过，不算漏服。',
      confirmText: '恢复',
      confirmColor: '#2f7bf6',
      success: (res) => {
        if (!res.confirm) return
        wx.showLoading({ title: '恢复中' })
        api.resumePlan(item.id)
          .then(() => {
            wx.hideLoading()
            wx.showToast({ title: '提醒已恢复', icon: 'success' })
            return this.load(false)
          })
          .catch(() => wx.hideLoading())
      }
    })
  },

  openAssistant() {
    app.globalData.aiEntryMode = 'assistant'
    wx.switchTab({ url: '/pages/ai/ai' })
  }
})
