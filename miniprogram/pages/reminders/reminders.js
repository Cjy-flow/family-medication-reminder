const api = require('../../utils/api')
const fmt = require('../../utils/format')

const app = getApp()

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
    const root = rootIdOf(row, byId)
    if (!groups[root]) groups[root] = []
    groups[root].push(row)
  })
  return Object.keys(groups).map((root) => groups[root].reduce((best, item) =>
    (OUTCOME_RANK[item.status] || 0) > (OUTCOME_RANK[best.status] || 0) ? item : best))
}

const SHORTCUTS = [
  { key: 'profiles', title: '切换', sub: '用药档案' },
  { key: 'create', title: '添加', sub: '录入用药计划' },
  { key: 'records', title: '查看', sub: '服药记录' },
  { key: 'calendar', title: '日历', sub: '服药周期' },
  { key: 'plancode', title: '家庭计划码', sub: '接收家人代录计划' },
  { key: 'channels', title: '提醒方式', sub: '日历、语音与短信' },
  { key: 'plans', title: '调整计划', sub: '按计划管理', wide: true },
  { key: 'history', title: '过往计划', sub: '历史记录与溯源', wide: true }
]

const ROUTES = {
  profiles: '/pages/profiles/profiles',
  records: '/pages/records/records',
  calendar: '/pages/calendar/calendar',
  plancode: '/pages/plan-code/plan-code',
  channels: '/pages/channels/channels',
  plans: '/pages/plans/plans',
  history: '/pages/plan-history/plan-history'
}

Page({
  data: {
    tabs: [
      { key: 'PENDING', label: '待服药' },
      { key: 'COMPLETED', label: '已确认' },
      { key: 'MISSED', label: '漏服' },
      { key: 'ALL', label: '全部' }
    ],
    active: 'PENDING',
    list: [],
    loading: true,
    profileName: '未选择档案',
    pendingToday: 0,
    totalToday: 0,
    shortcuts: SHORTCUTS
  },

  onShow() {
    if (!wx.getStorageSync('token')) {
      wx.reLaunch({ url: '/pages/login/login' })
      return
    }
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      // 从 AI 页（历史抽屉会隐藏标签栏）或其它页面切回来时，一并恢复显示
      this.getTabBar().setData({ selected: 1, hidden: false })
    }
    this.load()
    this.loadBoard()
  },

  onPullDownRefresh() {
    Promise.all([this.load(), this.loadBoard()]).then(() => wx.stopPullDownRefresh())
  },

  /** 顶部概览：档案名 + 今日剂次。/reminders 只返回今天及以后的任务，按日期过滤即可 */
  loadBoard() {
    const today = fmt.todayStr()
    return Promise.all([api.getMe(), api.listProfiles(), api.listReminders('')])
      .then(([me, profiles, rows]) => {
        const list = profiles || []
        const profile = list.find((p) => p.id === me.currentProfileId) || list[0]
        const todayRows = (rows || []).filter((row) =>
          String(row.scheduledAt || '').indexOf(today) === 0)
        const doses = collapseDoses(todayRows)
        this.setData({
          profileName: profile ? profile.displayName : '未创建档案',
          pendingToday: doses.filter((d) => d.status === 'PENDING' || d.status === 'POSTPONED').length,
          totalToday: doses.length
        })
      })
      .catch(() => {})
  },

  onShortcut(e) {
    const key = e.currentTarget.dataset.key
    /*
     * 「添加 / 录入用药计划」进计划录入助手，而不是独立的新建提醒页：
     * 语音、拍照、截图、长文本、表单五种入口和逐项核对都收在助手一处，
     * 两个入口各维护一套字段迟早会漂移。tabBar 页不能带参数，用一次性标记切换模式。
     */
    if (key === 'create') {
      app.globalData.aiEntryMode = 'assistant'
      wx.switchTab({ url: '/pages/ai/ai' })
      return
    }
    const url = ROUTES[key]
    if (url) wx.navigateTo({ url })
  },

  goProfiles() {
    wx.navigateTo({ url: ROUTES.profiles })
  },

  switchTab(e) {
    const key = e.currentTarget.dataset.key
    if (key === this.data.active) return
    this.setData({ active: key, list: [], loading: true })
    this.load()
  },

  load() {
    const key = this.data.active
    const jobs = key === 'PENDING'
      ? [api.listReminders('PENDING'), api.listReminders('POSTPONED')]
      : [api.listReminders(key === 'ALL' ? '' : key)]

    return Promise.all(jobs)
      .then((groups) => {
        let rows = []
        groups.forEach((g) => { rows = rows.concat(g || []) })
        rows.sort((a, b) => String(a.scheduledAt).localeCompare(String(b.scheduledAt)))
        if (key === 'ALL') rows.reverse()

        let lastDate = ''
        const list = rows.map((item) => {
          const status = fmt.statusMeta(item.status)
          const date = fmt.dateText(item.scheduledAt)
          const showDate = date !== lastDate
          lastDate = date
          return Object.assign({}, item, {
            time: fmt.timeText(item.scheduledAt),
            date,
            showDate,
            weekday: fmt.weekdayText(item.scheduledAt),
            statusText: status.text,
            statusCls: status.cls,
            // MISSED 补记不受确认窗口限制；其余按卡片时间点判断是否可确认
            canConfirm: item.status === 'MISSED' ? true : fmt.canConfirmMedication(item.scheduledAt)
          })
        })
        this.setData({ list, loading: false })
      })
      .catch(() => this.setData({ loading: false }))
  },

  goDetail(e) {
    const item = e.currentTarget.dataset.item
    wx.setStorageSync('activeReminder', item)
    wx.navigateTo({ url: '/pages/reminder-detail/reminder-detail?id=' + item.id })
  },

  quickTake(e) {
    const item = e.currentTarget.dataset.item
    if (!item.canConfirm) return
    // 不信任列表缓存的 canConfirm，提交前按当前时间再算一次；MISSED 补记不受窗口限制
    if (item.status !== 'MISSED' && !fmt.canConfirmMedication(item.scheduledAt)) return
    wx.showModal({
      title: '确认服药',
      content: '确认为「' + item.medicineName + '」' + item.dosageText + ' 已服用？确认后会写入不可覆盖的服药记录。',
      confirmText: '已服用',
      success: (res) => {
        if (!res.confirm) return
        wx.showLoading({ title: '提交中' })
        api.reminderAction(item.id, 'TAKEN')
          .then(() => {
            wx.hideLoading()
            wx.showToast({ title: '已记录', icon: 'success' })
            this.load()
            this.loadBoard()
          })
          .catch(() => wx.hideLoading())
      }
    })
  }
})
