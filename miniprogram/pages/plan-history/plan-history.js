const api = require('../../utils/api')
const fmt = require('../../utils/format')

const STATUS_TABS = [
  { key: 'ALL', label: '全部' },
  { key: 'ENDED', label: '已结束' },
  { key: 'PAUSED', label: '已暂停' },
  { key: 'STOPPED', label: '已停止' },
  { key: 'WITHDRAWN', label: '已撤回' },
  { key: 'DELETED', label: '已删除' }
]

function statusCls(state) {
  if (state === 'STOPPED') return 'tag--orange'
  if (state === 'ACTIVE') return 'tag--green'
  if (state === 'PAUSED') return 'tag--blue'
  return 'tag--gray'
}

function decorate(items) {
  return (items || []).map((item) => Object.assign({}, item, {
    key: item.id,
    statusCls: statusCls(item.historyStatus),
    timesText: (item.times || []).join(' / ') || '未记录时间点',
    endText: item.deletedAt ? (fmt.dateTimeText(item.deletedAt) || item.deletedAt)
      : (item.endDate || '—'),
    sourceText: item.sourceLabel || '历史录入计划'
  }))
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    tabs: STATUS_TABS,
    status: 'ALL',
    keyword: '',
    page: 1,
    total: 0,
    pageSize: 20,
    totalPages: 1,
    items: [],
    profileId: '',
    detailId: '',
    detail: null,
    loading: true
  },

  onLoad(options) {
    if (options && options.profileId) this.setData({ profileId: options.profileId })
  },

  onShow() {
    this.load()
  },

  onPullDownRefresh() {
    this.load().then(() => wx.stopPullDownRefresh())
  },

  /** 暂停计划在本页的恢复入口：暂停后计划不再有待服剂次，这是它的稳定落脚点 */
  resumePausedPlan(e) {
    const id = e.currentTarget.dataset.id
    const name = e.currentTarget.dataset.name
    if (!id) return
    wx.showModal({
      title: '恢复提醒',
      content: (this.data.profileName || '') + ' · 恢复「' + (name || '该计划') + '」后，将按原时间规则继续提醒；暂停期间错过的剂次记为「跳过」，不算漏服。',
      confirmText: '恢复',
      confirmColor: '#2f6fed',
      success: (res) => {
        if (!res.confirm) return
        wx.showLoading({ title: '提交中' })
        api.resumePlan(id, this.data.profileId)
          .then(result => {
            if (!result || result.planId !== id) throw new Error('请刷新核对计划状态')
            wx.hideLoading()
            wx.showToast({ title: '提醒已恢复', icon: 'success' })
            return this.load()
          })
          .catch(() => wx.hideLoading())
      }
    })
  },

  ensureProfile() {
    const target = this.data.profileId
    return Promise.all([api.getMe(), api.listProfiles()])
      .then(([me, profiles]) => {
        const list = require('../../utils/profile-role').members(profiles)
        const personal = list.find(entry => target ? entry.id === target : entry.id === me.currentProfileId && entry.isOwner)
        if (target && !personal) throw new Error('档案不可用')
        const id = personal ? personal.id : ''
        this.setData({ profileId: id, profileName: personal ? personal.memberLabel : '' })
        return id
      })
  },

  load() {
    const seq = this.loadSeq = (this.loadSeq || 0) + 1
    this.setData({ items: [], total: 0, loading: true })
    this.closeDetail()
    return this.ensureProfile()
      .then((profileId) => {
        if (!profileId) {
          this.setData({ items: [], total: 0, loading: false })
          return
        }
        return api.listPlanHistory({
          profileId,
          status: this.data.status,
          keyword: this.data.keyword,
          page: this.data.page
        }).then((data) => {
          if (seq !== this.loadSeq) return
          const pageSize = data.pageSize || 20
          const total = data.total || 0
          this.setData({
            items: decorate(data.items),
            total,
            pageSize,
            totalPages: Math.max(1, Math.ceil(total / pageSize)),
            loading: false
          })
        })
      })
      .catch(() => { if (seq === this.loadSeq) this.setData({ loading: false }) })
  },

  onKeyword(e) {
    this.setData({ keyword: e.detail.value })
  },

  doSearch() {
    this.setData({ page: 1, detailId: '', detail: null, loading: true })
    this.load()
  },

  switchStatus(e) {
    const status = e.currentTarget.dataset.key
    if (status === this.data.status) return
    this.setData({ status, page: 1, detailId: '', detail: null, loading: true })
    this.load()
  },

  changePage(e) {
    const delta = Number(e.currentTarget.dataset.delta)
    const page = this.data.page + delta
    if (page < 1 || page > this.data.totalPages) return
    this.setData({ page, detailId: '', detail: null, loading: true })
    this.load()
  },

  openDetail(e) {
    const id = e.currentTarget.dataset.id
    if (this.data.detailId === id) {
      this.setData({ detailId: '', detail: null })
      return
    }
    wx.showLoading({ title: '加载中' })
    api.getPlanHistory(id)
      .then((data) => {
        wx.hideLoading()
        const source = data || {}
        if (source.id !== id || source.profileId !== this.data.profileId) return
        const records = (source.records && source.records.items) || []
        this.setData({
          detailId: id,
          detail: Object.assign({}, source, {
            canViewRecords: !!source.canViewRecords,
            timesText: (source.times || []).join(' / ') || '未记录时间点',
            records: records.map((row) => Object.assign({}, row, {
              key: row.id,
              actionText: fmt.recordActionText(row.action),
              timeText: fmt.dateTimeText(row.actualAt) || '—',
              scheduledText: fmt.dateTimeText(row.scheduledAt) || '—'
            }))
          })
        })
      })
      .catch(() => wx.hideLoading())
  },

  closeDetail() {
    this.setData({ detailId: '', detail: null })
  }
})
