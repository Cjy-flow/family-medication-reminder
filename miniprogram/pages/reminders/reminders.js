const api = require('../../utils/api')
const fmt = require('../../utils/format')
const profileRole = require('../../utils/profile-role')
const tabBar = require('../../utils/tab-bar')
const subscribe = require('../../utils/subscribe')

const app = getApp()

const { collapseDoses } = require('../../utils/reminder-doses')

const SHORTCUTS = [
  { key: 'profiles', title: '切换', sub: '用药档案' },
  { key: 'create', title: '添加', sub: '录入用药计划' },
  { key: 'records', title: '查看', sub: '服药记录' },
  { key: 'calendar', title: '日历', sub: '服药周期' },
  { key: 'channels', title: '提醒方式', sub: '微信、日历与短信' },
  { key: 'plans', title: '调整计划', sub: '按计划管理', wide: true },
  { key: 'history', title: '过往计划', sub: '历史记录与溯源', wide: true }
]

const ROUTES = {
  profiles: '/pages/profiles/profiles',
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
      { key: 'COMPLETED', label: '已确认' },
      { key: 'MISSED', label: '漏服' },
      { key: 'ALL', label: '全部' }
    ],
    active: 'PENDING',
    // 日期顺序：false = 正序（今天 → 以后），true = 倒序；当天时刻始终正序
    sortDesc: false,
    list: [],
    loading: true,
    profileName: '未选择档案',
    profileBadge: '',
    pendingToday: 0,
    totalToday: 0,
    // 微信订阅额度：wechatLow 为 true 时在列表上方提示并给出续订入口
    wechatCredits: 0,
    wechatLow: false,
    shortcuts: SHORTCUTS
  },

  onShow() {
    if (!app.requireSession()) return
    if (require('../../utils/ai-media').returning(this)) return
    // 从 AI 页（历史抽屉会隐藏标签栏）或其它页面切回来时，一并恢复显示
    tabBar.sync(this, 1, false)
    const requested = app.globalData.reminderProfileId
    app.globalData.reminderProfileId = ''
    if (requested) this.setData({ active: 'PENDING' })
    this.load(requested)
  },

  onPullDownRefresh() {
    this.load().finally(() => wx.stopPullDownRefresh())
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
    if (key === 'create') {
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

  async load(requested) {
    const seq = this.loadSeq = (this.loadSeq || 0) + 1
    const id = requested || this.data.profileId
    this.rawRows = []
    this.setData({ loading: true, list: [], profileId: id || '', calendarProfileId: '', profileName: '读取中',
      profileBadge: '', pendingToday: 0, totalToday: 0, firstAt: '', error: '' })
    try {
      // 订阅状态只是提示条的增强信息：接口缺失（旧后端/测试桩）或失败都不能影响提醒列表加载
      const channels = typeof api.getChannels === 'function'
        ? api.getChannels().catch(() => null)
        : null
      const [me, list, settings] = await Promise.all([api.getMe(), api.listProfiles(), channels])
      if (settings) this.applyWechatSettings(settings)
      if (seq !== this.loadSeq) return
      const options = (list || []).filter(p => p.isOwner ||
        (p.profileType === 'DEPENDENT' && !p.ownerUserId && me.id && p.primaryContactUserId === me.id) ||
        (p.authorizations || []).includes('VIEW_REMINDERS')).map(p => Object.assign({}, p, {
          label: p.displayName + ' · ' + profileRole.describe(p, me).badge + ' · ' + p.id.slice(-6)
        }))
      const target = id || me.currentProfileId
      const managed = options.filter(p => p.profileType === 'DEPENDENT' && !p.ownerUserId && me.id && p.primaryContactUserId === me.id)
      const profile = options.find(p => p.id === target) ||
        (!id && (options.find(p => p.isOwner) || (managed.length === 1 && managed[0]) || (options.length === 1 && options[0])))
      this.setData({ options, index: Math.max(0, options.indexOf(profile)) })
      if (!profile) {
        this.setData({ loading: false, profileId: '', profileName: id ? '档案不可用，请重新选择' : '未选择档案' })
        return
      }
      this.setData({
        profileName: profile.displayName, profileBadge: profileRole.describe(profile, me).badge,
        profileId: profile.id,
        calendarProfileId: profile.isOwner || managed.includes(profile) ? profile.id : ''
      })
      const rows = await api.listReminders('', profile.id)
      if (seq !== this.loadSeq) return
      const doses = collapseDoses((rows || []).filter(r => !r.profileId || r.profileId === profile.id))
      const today = fmt.todayStr()
      const pending = d => d.status === 'PENDING' || d.status === 'POSTPONED'
      const todays = doses.filter(d => d.scheduledAt.slice(0, 10) === today)
      const next = doses.filter(pending).map(d => d.scheduledAt).sort()[0]
      const key = this.data.active
      this.rawRows = doses.filter(d => key === 'ALL' || (key === 'PENDING' ? pending(d) : key === d.status))
      this.setData({ totalToday: todays.length, pendingToday: todays.filter(pending).length,
        firstAt: !todays.length && next && next.slice(0, 10) > today ? next.replace('T', ' ').slice(0, 16) : '' })
      this.renderList()
    } catch (err) {
      if (seq === this.loadSeq) this.setData({ loading: false, error: '读取失败，请下拉重试或切换档案' })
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
    const sortDesc = !this.data.sortDesc
    this.setData({ sortDesc })
    this.renderList(sortDesc)
  },

  renderList(sortDesc = this.data.sortDesc) {
    const rows = (this.rawRows || []).slice()
    rows.sort((a, b) => {
      const at = String(a.scheduledAt || '')
      const bt = String(b.scheduledAt || '')
      const ad = at.slice(0, 10)
      const bd = bt.slice(0, 10)
      // 不同日期才按用户选择的方向排；同一天一律按完整时刻正序
      if (ad !== bd) return sortDesc ? bd.localeCompare(ad) : ad.localeCompare(bd)
      return at.localeCompare(bt)
    })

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
        canConfirm: item.canRecord === true && (item.status === 'MISSED' || fmt.canConfirmMedication(item.scheduledAt))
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
    if (!item.canRecord || !item.canConfirm || this.submitting) return
    // 不信任列表缓存的 canConfirm，提交前按当前时间再算一次；MISSED 补记不受窗口限制
    if (item.status !== 'MISSED' && !fmt.canConfirmMedication(item.scheduledAt)) return
    wx.showModal({
      title: '确认服药',
      content: '确认已按计划剂量服用「' + item.medicineName + '」？实际服用量不同时，请在提醒详情填写。',
      confirmText: '已服用',
      success: (res) => {
        if (!res.confirm || this.submitting) return
        // 剩余额度不足时，在「已服用」这次点击的调用栈里顺带补一次订阅授权；
        // 订阅结果不阻断服药登记，也不会因失败回滚已写入的记录。
        const topUp = subscribe.topUpIfLow(this.channels)
        const target = this.data.profileId
        this.submitting = true
        wx.showLoading({ title: '提交中' })
        api.reminderAction(item.id, 'TAKEN')
          .then(() => {
            wx.hideLoading()
            if (target === this.data.profileId) require('../../utils/care-speech').feedback(this, 'saved')
            wx.showToast({ title: '已记录', icon: 'success' })
            this.load()
            topUp.then((result) => { if (result && result.accepted) this.refreshWechat() })
          })
          .catch(() => { wx.hideLoading(); this.load() })
          .finally(() => { this.submitting = false })
      }
    })
  }
})
