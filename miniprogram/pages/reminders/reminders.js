const api = require('../../utils/api')
const fmt = require('../../utils/format')
const profileRole = require('../../utils/profile-role')
const tabBar = require('../../utils/tab-bar')
const subscribe = require('../../utils/subscribe')

const app = getApp()

const { collapseDoses } = require('../../utils/reminder-doses')

/* 时间范围 → 后端 from 下界（YYYY-MM-DD）。后端按 from 返回该日期及以后的剂次，历史 + 未来一次取全。 */
function rangeFrom(range) {
  const today = fmt.todayStr()
  if (range === 'TODAY') return today
  if (range === 'WEEK') {
    const now = new Date()
    const start = new Date(now.getTime() - 6 * 86400000)
    const pad = n => (n < 10 ? '0' + n : '' + n)
    return start.getFullYear() + '-' + pad(start.getMonth() + 1) + '-' + pad(start.getDate())
  }
  if (range === 'MONTH') return today.slice(0, 7) + '-01'
  return '1970-01-01' // 全部
}

const SHORTCUTS = [
  { key: 'create', title: '添加', sub: '录入用药计划' },
  { key: 'records', title: '查看', sub: '服药记录' },
  { key: 'calendar', title: '日历', sub: '服药周期' },
  { key: 'channels', title: '提醒方式', sub: '微信、日历与短信' },
  { key: 'plans', title: '调整计划', sub: '按计划管理' },
  { key: 'history', title: '过往计划', sub: '历史记录与溯源' }
]

const ROUTES = {
  records: '/pages/records/records',
  calendar: '/pages/calendar/calendar',
  channels: '/pages/channels/channels',
  plans: '/pages/plans/plans',
  history: '/pages/plan-history/plan-history'
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    tabs: [
      { key: 'PENDING', label: '待服药' },
      { key: 'COMPLETED', label: '已服用' },
      { key: 'MISSED', label: '漏服' },
      { key: 'ALL', label: '全部' }
    ],
    family: false, memberFilter: '', day: '',
    active: 'PENDING',
    // 时间范围：今日 / 近7天 / 本月 / 全部，默认全部以覆盖整个计划的所有剂次
    ranges: [
      { key: 'TODAY', label: '今日' },
      { key: 'WEEK', label: '近7天' },
      { key: 'MONTH', label: '本月' },
      { key: 'ALL', label: '全部' }
    ],
    range: 'ALL',
    rangeLabel: '全部',
    // 日期顺序：false = 正序（今天 → 以后），true = 倒序；当天时刻始终正序
    sortDesc: false,
    list: [],
    loading: true,
    profileName: '未选择档案',
    profileBadge: '',
    pendingCount: 0,
    totalCount: 0,
    totalToday: 0,
    pendingToday: 0,
    // 微信订阅额度：wechatLow 为 true 时在列表上方提示并给出续订入口
    wechatCredits: 0,
    wechatLow: false,
    shortcuts: SHORTCUTS
  },

  onHide() {
    this.loadSeq = (this.loadSeq || 0) + 1
  },

  onShow() {
    if (!app.requireSession()) return
    if (require('../../utils/ai-media').returning(this)) return
    // 从 AI 页（历史抽屉会隐藏标签栏）或其它页面切回来时，一并恢复显示
    tabBar.sync(this, 1, false)
    if (this.session !== app.session) {
      this.session = app.session
      this.singleId = ''
      this.channels = null
      this.setData({ family: false, profileId: '', options: [], filters: [], memberFilter: '', day: '', range: 'ALL', rangeLabel: '全部',
        active: 'PENDING', wechatLow: false, wechatCredits: 0 })
    }
    const requested = app.globalData.reminderProfileId
    app.globalData.reminderProfileId = ''
    if (requested) this.setData({ family: false, active: 'PENDING', day: '', range: 'ALL', rangeLabel: '全部' })
    this.load(requested)
  },

  onPullDownRefresh() {
    this.load().finally(() => wx.stopPullDownRefresh())
  },

  switchMode(e) {
    const family = e.currentTarget.dataset.mode === 'family'
    this.setData({ family, memberFilter: '', day: '', range: 'TODAY', rangeLabel: '今日', active: 'PENDING' })
    return this.load(family ? '' : this.singleId)
  },

  selectMember(e) {
    const selected = this.data.filters[Number(e.detail.value)]
    if (!selected) return
    this.setData({ memberFilter: selected.id })
    return this.load()
  },

  selectDay(e) {
    const day = e.detail.value
    this.setData({ day, range: 'DATE', rangeLabel: day })
    return this.load()
  },

  openMember(e) {
    this.setData({ family: false })
    return this.load(e.currentTarget.dataset.id)
  },

  chooseProfile(e) {
    const p = this.data.options[Number(e.detail.value)]
    if (p) {
      require('../../utils/speech-focus').stop()
      this.load(p.id)
    }
  },

  toggleTools() { this.setData({ toolsOpen: !this.data.toolsOpen }) },

  onShortcut(e) {
    const key = e.currentTarget.dataset.key
    /*
     * 「添加 / 录入用药计划」进计划录入助手：
     * 语音、拍照、截图、长文本、表单五种入口和逐项核对都收在助手一处，
     * 两个入口各维护一套字段迟早会漂移。tabBar 页不能带参数，用一次性标记切换模式。
     */
    if (key === 'profiles') return wx.navigateTo({ url: '/pages/profiles/profiles' })
    if (this.data.loading || this.data.error) return wx.showToast({ title: '请等待读取或下拉刷新', icon: 'none' })
    if (this.data.family || !this.data.profileId) return wx.showToast({ title: '请先选择用药档案', icon: 'none' })
    if ((key === 'records' && !this.data.canReadRecords) || (key === 'create' && !this.data.canCreate)) {
      const action = key === 'records' ? '查看服药记录' : '添加计划'
      return wx.showModal({ title: '当前档案权限不足', showCancel: false,
        content: this.data.profileName + '的档案暂未开放“' + action + '”权限，请在家庭与照护中核对授权。' })
    }
    if (key === 'create') {
      app.globalData.carePlanTarget = this.data.profileId
      app.globalData.aiBackTo = '/pages/reminders/reminders'
      app.globalData.aiEntryFromReminder = true
      app.globalData.aiEntryMode = 'assistant'
      wx.switchTab({ url: '/pages/ai/ai' })
      return
    }
    if (key === 'plans' && this.data.profileId) {
      wx.navigateTo({ url: '/pages/plan-list/plan-list?profileId=' + encodeURIComponent(this.data.profileId) })
      return
    }
    const url = ROUTES[key]
    if (url) {
      // 查看家人提醒不代表可以导出其用药日历。下载接口会再次校验权限。
      const profileId = key === 'channels' ? this.data.calendarProfileId
        : ['records', 'calendar', 'history'].includes(key) && this.data.profileId
      wx.navigateTo({ url: profileId ? url + '?profileId=' + encodeURIComponent(profileId) : url })
    }
  },

  switchTab(e) {
    const key = e.currentTarget.dataset.key
    if (key === this.data.active) return
    this.setData({ active: key, list: [], loading: true })
    this.load()
  },

  switchRange(e) {
    const key = e.currentTarget.dataset.key
    if (key === this.data.range) return
    const range = this.data.ranges.find(r => r.key === key) || { key: 'ALL', label: '全部' }
    this.setData({ day: '', range: key, rangeLabel: range.label, list: [], loading: true })
    this.load()
  },

  async load(requested) {
    const seq = this.loadSeq = (this.loadSeq || 0) + 1
    const { family, memberFilter, day } = this.data
    const id = family ? '' : requested || this.data.profileId || this.singleId
    const session = app.session
    const stale = () => seq !== this.loadSeq || app.session !== session
    this.rawRows = []
    this.setData({ loading: true, list: [], shortcuts: SHORTCUTS, profileId: id || '', calendarProfileId: '', profileName: '读取中',
      profileBadge: '', pendingCount: 0, totalCount: 0, totalToday: 0, pendingToday: 0, firstAt: '', error: '' })
    try {
      // 订阅状态只是提示条的增强信息：接口缺失（旧后端/测试桩）或失败都不能影响提醒列表加载
      const channels = typeof api.getChannels === 'function'
        ? api.getChannels().catch(() => null)
        : null
      const [me, list, settings, links] = await Promise.all([api.getMe(), api.listProfiles(), channels, profileRole.relations(api)])
      if (stale()) return
      if (settings) this.applyWechatSettings(settings)
      const options = profileRole.members(list, links).filter(p => profileRole.canView(p, me)).map(p => Object.assign({}, p, {
          label: p.memberLabel + ' · ' + profileRole.describe(p, me).badge
        }))
      const filters = [{ id: '', label: '全部成员' }, ...options]
      const filterIndex = filters.findIndex(p => p.id === memberFilter)
      const target = id || me.currentProfileId
      const managed = options.filter(p => p.profileType === 'DEPENDENT' && !p.ownerUserId && me.id && p.primaryContactUserId === me.id)
      const profile = options.find(p => p.id === target) ||
        (!id && (options.find(p => p.isOwner) || (managed.length === 1 && managed[0]) || (options.length === 1 && options[0])))
      this.setData({ options, index: Math.max(0, options.indexOf(profile)) })
      if (family) {
        this.setData({ filters, filterIndex, profileName: filterIndex < 0 ? '成员不可用，请重新选择' : filters[filterIndex].label })
        if (filterIndex < 0) return this.setData({ loading: false })
      } else {
        if (!profile) {
          this.singleId = id
          this.setData({ loading: false, profileId: '', profileName: id ? '档案不可用，请重新选择' : '未选择档案' })
          return
        }
        this.setData({
          canCreate: profileRole.canAdd(profile, me),
          canReadRecords: profile.isOwner || managed.includes(profile)
            || (profile.authorizations || []).includes('VIEW_MEDICATION_RECORDS'),
          profileName: profile.memberLabel, profileBadge: profileRole.describe(profile, me).badge,
          profileId: profile.id,
          calendarProfileId: profile.isOwner || managed.includes(profile) ? profile.id : ''
        })
        this.singleId = profile.id
      }
      const today = fmt.todayStr()
      const from = day ? (day < today ? day : today) : rangeFrom(this.data.range)
      const through = this.data.range === 'ALL' ? '' : day && day > today ? day : today
      const selected = family ? options.filter(p => !memberFilter || p.id === memberFilter) : [profile]
      let rows
      if (!family) {
        rows = await api.listReminders('', selected[0].id, from)
      } else {
        try {
          rows = await api.listFamilyReminders(from, through, memberFilter)
        } catch (err) {
          // 旧服务尚未部署汇总路由时，只读已获授权的单档案接口，不跨账号续查。
          if (err.status !== 404 || stale()) throw err
          rows = []
          for (const member of selected) {
            if (stale()) return
            const tasks = await api.listReminders('', member.id, from)
            for (const task of tasks) if (task.profileId === member.id) rows.push(task)
          }
        }
      }
      if (stale()) return
      const buckets = new Map(selected.map(p => [p.id, []]))
      for (const row of rows || []) {
        if (buckets.has(row.profileId)) buckets.get(row.profileId).push(row)
      }
      const doses = []
      for (const p of selected) {
        for (const task of collapseDoses(buckets.get(p.id))) {
          doses.push({ ...task, profileName: p.memberLabel })
        }
      }
      const pending = d => d.status === 'PENDING' || d.status === 'POSTPONED'
      const todays = doses.filter(d => d.scheduledAt.slice(0, 10) === today)
      const next = doses.filter(d => pending(d) && d.scheduledAt.slice(0,10) > today).map(d => d.scheduledAt).sort()[0]
      // 单档案接口只接受下界。近七天和本月至今日不能混入未来任务，全部仍保留未来安排。
      const inRange = this.data.range === 'ALL' ? doses : doses.filter(d => {
        const date = d.scheduledAt.slice(0,10)
        return day ? date === day : date >= from && date <= today
      })
      this.pending = new Map()
      for (const row of inRange) {
        if (pending(row)) this.pending.set(row.profileId, (this.pending.get(row.profileId) || 0) + 1)
      }
      const key = this.data.active
      this.rawRows = inRange.filter(d => key === 'ALL' || (key === 'PENDING' ? pending(d) : key === d.status))
      this.setData({ totalCount: inRange.length, pendingCount: inRange.filter(pending).length,
        totalToday: todays.length, pendingToday: todays.filter(pending).length,
        firstAt: !todays.length && next && next.slice(0, 10) > today ? next.replace('T', ' ').slice(0, 16) : '' })
      this.renderList()
    } catch (err) {
      if (!stale()) this.setData({ loading: false, shortcuts: SHORTCUTS, error: '读取失败，请下拉重试或切换档案' })
    }
  },

  /** 记录服务端返回的微信订阅状态；已配置模板且额度不足时展示提示条 */
  applyWechatSettings(settings) {
    if (settings) this.channels = settings
    this.setData({
      wechatCredits: subscribe.creditsOf(this.channels),
      wechatLow: subscribe.needsTopUp(this.channels)
    })
  },

  /** 只刷新订阅额度，不动列表 */
  refreshWechat() {
    if (typeof api.getChannels !== 'function') return Promise.resolve()
    return api.getChannels()
      .then((settings) => this.applyWechatSettings(settings))
      .catch(() => {})
  },

  /** 列表上方提示条的「续订」：必须是用户点击触发，才能拉起微信订阅授权 */
  renewWechat() {
    if (this.renewing) return
    this.renewing = true
    subscribe.requestOnce(this.channels)
      .then((result) => {
        if (result && result.accepted) {
          wx.showToast({ title: '已补充 1 次微信提醒', icon: 'success' })
          return this.refreshWechat()
        }
        wx.showToast({ title: '未完成订阅，可稍后在「提醒方式」重试', icon: 'none' })
      })
      .catch(() => {})
      .then(() => { this.renewing = false })
  },

  /** 只切换日期的正序 / 倒序；同一天内的时刻不参与翻转，恒按 08:00 → 20:00 排列 */
  toggleSort() {
    if (this.data.loading) return
    const sortDesc = !this.data.sortDesc
    this.setData({ sortDesc })
    this.renderList(sortDesc)
  },

  renderList(sortDesc = this.data.sortDesc) {
    const rows = (this.rawRows || []).slice()
    rows.sort((a, b) => {
      if (this.data.family && a.profileId !== b.profileId) return a.profileId.localeCompare(b.profileId)
      const at = String(a.scheduledAt || '')
      const bt = String(b.scheduledAt || '')
      const ad = at.slice(0, 10)
      const bd = bt.slice(0, 10)
      // 不同日期才按用户选择的方向排；同一天一律按完整时刻正序
      if (ad !== bd) return sortDesc ? bd.localeCompare(ad) : ad.localeCompare(bd)
      return at.localeCompare(bt)
    })

    let lastDate = '', lastMember = ''
    const list = rows.map((item) => {
      const status = fmt.statusMeta(item.status)
      const date = fmt.dateText(item.scheduledAt)
      const showMember = item.profileId !== lastMember
      lastMember = item.profileId
      const showDate = showMember || date !== lastDate
      lastDate = date
      return Object.assign({}, item, {
        time: fmt.timeText(item.scheduledAt),
        date,
        showDate, showMember, memberPending: this.pending.get(item.profileId) || 0,
        weekday: fmt.weekdayText(item.scheduledAt),
        statusText: status.text,
        statusCls: status.cls,
        // MISSED 补记不受确认窗口限制；其余按卡片时间点判断是否可确认
        canConfirm: item.canRecord === true && (item.status === 'MISSED' || item.status === 'PENDING' && fmt.canConfirmMedication(item.scheduledAt))
      })
    })
    this.setData({ list, loading: false })
  },

  goDetail(e) {
    const item = e.currentTarget.dataset.item
    app.globalData.activeReminder = item
    wx.navigateTo({ url: '/pages/reminder-detail/reminder-detail?id=' + item.id })
  },

  quickTake(e) {
    const item = e.currentTarget.dataset.item
    const seq = this.loadSeq
    const session = app.session
    if (item.status === 'POSTPONED' || !item.canRecord || !item.canConfirm || this.submitting) return
    // 不信任列表缓存的 canConfirm，提交前按当前时间再算一次；MISSED 补记不受窗口限制
    if (item.status !== 'MISSED' && !fmt.canConfirmMedication(item.scheduledAt)) return
    wx.showModal({
      title: '确认服药',
      content: item.profileName + '，确认已按计划剂量服用「' + item.medicineName + '」？实际服用量不同时，请在提醒详情填写。',
      confirmText: '已服用',
      success: (res) => {
        if (session !== app.session || seq !== this.loadSeq || !res.confirm || this.submitting) return
        // 剩余额度不足时，在「已服用」这次点击的调用栈里顺带补一次订阅授权；
        // 订阅结果不阻断服药登记，也不会因失败回滚已写入的记录。
        const topUp = subscribe.topUpIfLow(this.channels)
        const target = this.data.profileId
        this.submitting = true
        wx.showLoading({ title: '提交中' })
        api.reminderAction(item.id, 'TAKEN')
          .then(() => {
            wx.hideLoading()
            if (seq !== this.loadSeq || session !== app.session) return
            if (target === this.data.profileId) require('../../utils/care-speech').feedback(this, 'saved')
            wx.showToast({ title: '已记录', icon: 'success' })
            this.load()
            topUp.then((result) => { if (result && result.accepted) this.refreshWechat() })
          })
          .catch(() => { wx.hideLoading(); if (seq === this.loadSeq && session === app.session) this.load() })
          .finally(() => { this.submitting = false })
      }
    })
  }
})
