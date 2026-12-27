const api = require('../../utils/api')
const fmt = require('../../utils/format')
const { collapseDoses } = require('../../utils/reminder-doses')
const app = getApp()

Page({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    greeting: '',
    user: null,
    initial: '我',
    profileName: '',
    today: '',
    weekday: '',
    pendingCount: 0,
    careEntries: [],
    loadError: false,
    unreadCount: 0,
    next: null,
    todayList: [],
    hasProfile: true,
    loading: true
  },

  onShow() {
    if (!app.requireSession()) return
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      this.getTabBar().setData({ selected: 0, hidden: false })
    }
    this.load()
    this.loadUnread()
  },

  /** 首页角标与消息中心各自取数，通知接口失败不影响首页主体加载 */
  loadUnread() {
    return api.getNotifications()
      .then((page) => this.setData({
        unreadCount: page && typeof page.unreadCount === 'number' ? page.unreadCount : 0
      }))
      .catch(() => {})
  },

  onPullDownRefresh() {
    this.load().then(() => wx.stopPullDownRefresh())
  },

  load() {
    const seq = this.loadSeq = (this.loadSeq || 0) + 1
    this.setData({ loadError: false })
    const today = fmt.todayStr()
    return Promise.all([api.getMe(), api.listProfiles()])
      .then(([me, profiles]) => {
        if (seq !== this.loadSeq) return
        const list = profiles || []
        const own = list.find(p => p.isOwner && p.id === me.currentProfileId) || list.find(p => p.isOwner)
        const managed = list.filter(p => p.profileType === 'DEPENDENT' && !p.ownerUserId && me.id && p.primaryContactUserId === me.id)
        const care = list.filter(p => !p.isOwner &&
          (managed.includes(p) || (p.authorizations || []).includes('VIEW_REMINDERS')))
        const profile = own || (managed.length === 1 ? managed[0] : care.length === 1 ? care[0] : null)
        // 首页代管待办不改变本人档案，进入提醒页始终传实际档案 ID。
        const entries = care.filter(p => p !== profile)
        this.setData({ careEntries: entries.map(p => ({ id: p.id, name: p.displayName,
          label: managed.includes(p) ? '我负责提醒' : '家人授权', shortId: p.id.slice(-6) })) })
        app.globalData.user = me
        app.globalData.profileId = (own && own.id) || ''

        if (!profile) {
          this.setData({
            greeting: fmt.greeting(),
            user: me,
            initial: String(me.displayName || '我').slice(0, 1),
            profileId: '',
            role: entries.length ? '照护型' : '本人型',
            profileName: entries.length ? '选择家属查看提醒' : '尚未创建档案',
            firstAt: '', viewOnly: false,
            hasProfile: false,
            today: today.slice(5).replace('-', ' / '),
            weekday: fmt.weekdayText(today + 'T00:00'),
            pendingCount: 0,
            next: null,
            todayList: [],
            loading: false
          })
          return null
        }

        return api.listReminders('', profile.id)
          .then(rows => {
            if (seq !== this.loadSeq) return
            const pending = collapseDoses((rows || []).filter(r => !r.profileId || r.profileId === profile.id))
              .filter(r => r.status === 'PENDING' || r.status === 'POSTPONED')
            const todayList = pending
              .filter((item) => String(item.scheduledAt || '').indexOf(today) === 0)
              .sort((a, b) => String(a.scheduledAt).localeCompare(String(b.scheduledAt)))
              .map((item) => this.decorate(item))
            const next = todayList[0] || null

            this.setData({
              greeting: fmt.greeting(),
              user: me,
              initial: String(me.displayName || '我').slice(0, 1),
              profileId: profile.id,
              profileName: profile.displayName, role: profile.relationLabel,
              hasProfile: true,
              viewOnly: !profile.isOwner && !managed.includes(profile) &&
                !(profile.authorizations || []).includes('CONFIRM_MEDICATION'),
              today: today.slice(5).replace('-', ' / '),
              weekday: fmt.weekdayText(today + 'T00:00'),
              firstAt: !todayList.length && pending && pending.length
                ? pending.map(x => x.scheduledAt).sort()[0].replace('T', ' ').slice(0, 16) : '',
              pendingCount: todayList.length,
              next,
              todayList: todayList.slice(0, 4),
              loading: false
            })
          })
      })
      .catch(() => {
        if (seq !== this.loadSeq) return
        this.setData({ loading: false, loadError: true, profileId: '', profileName: '档案读取失败', role: '',
          user: null, initial: '我', next: null, hasProfile: false, careEntries: [], pendingCount: 0,
          todayList: [], firstAt: '' })
      })
  },

  decorate(item) {
    const status = fmt.statusMeta(item.status)
    return Object.assign({}, item, {
      time: fmt.timeText(item.scheduledAt),
      statusText: status.text,
      statusCls: status.cls
    })
  },

  goCareReminders(e) {
    app.globalData.reminderProfileId = e.currentTarget.dataset.id
    wx.switchTab({ url: '/pages/reminders/reminders' })
  },

  goReminders() {
    app.globalData.reminderProfileId = this.data.profileId
    wx.switchTab({ url: '/pages/reminders/reminders' })
  },

  goDetail(e) {
    app.globalData.activeReminder = e.currentTarget.dataset.item
    wx.navigateTo({ url: '/pages/reminder-detail/reminder-detail?id=' + e.currentTarget.dataset.item.id })
  },

  goRecords() {
    wx.navigateTo({ url: '/pages/records/records' })
  },

  goAi() {
    wx.switchTab({ url: '/pages/ai/ai' })
  },

  goFamily() {
    wx.navigateTo({ url: '/pages/family/family' })
  },

  goProfiles() {
    wx.navigateTo({ url: '/pages/profiles/profiles' })
  },

  goStatistics() {
    wx.navigateTo({ url: '/pages/statistics/statistics' })
  },

  goNotifications() {
    wx.navigateTo({ url: '/pages/notifications/notifications' })
  }
})
