const api = require('../../utils/api')
const fmt = require('../../utils/format')
const app = getApp()

Page({
  data: {
    greeting: '',
    user: null,
    initial: '我',
    profileName: '',
    today: '',
    weekday: '',
    pendingCount: 0,
    next: null,
    todayList: [],
    hasProfile: true,
    loading: true
  },

  onShow() {
    if (!wx.getStorageSync('token')) {
      wx.reLaunch({ url: '/pages/login/login' })
      return
    }
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      this.getTabBar().setData({ selected: 0, hidden: false })
    }
    this.load()
  },

  onPullDownRefresh() {
    this.load().then(() => wx.stopPullDownRefresh())
  },

  load() {
    const today = fmt.todayStr()
    return Promise.all([api.getMe(), api.listProfiles()])
      .then(([me, profiles]) => {
        const list = profiles || []
        const profile = list.find((p) => p.id === me.currentProfileId) || list[0]
        app.globalData.user = me
        app.globalData.profileId = (profile && profile.id) || me.currentProfileId || ''
        wx.setStorageSync('user', me)

        if (!list.length) {
          this.setData({
            greeting: fmt.greeting(),
            user: me,
            initial: String(me.displayName || '我').slice(0, 1),
            profileName: '尚未创建档案',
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

        return Promise.all([api.listReminders('PENDING'), api.listReminders('POSTPONED')])
          .then(([pending, postponed]) => {
            const all = (pending || []).concat(postponed || [])
            const todayList = all
              .filter((item) => String(item.scheduledAt || '').indexOf(today) === 0)
              .sort((a, b) => String(a.scheduledAt).localeCompare(String(b.scheduledAt)))
              .map((item) => this.decorate(item))
            const next = todayList[0] || null

            this.setData({
              greeting: fmt.greeting(),
              user: me,
              initial: String(me.displayName || '我').slice(0, 1),
              profileName: profile.displayName,
              hasProfile: true,
              today: today.slice(5).replace('-', ' / '),
              weekday: fmt.weekdayText(today + 'T00:00'),
              pendingCount: todayList.length,
              next,
              todayList: todayList.slice(0, 4),
              loading: false
            })
          })
      })
      .catch(() => this.setData({ loading: false }))
  },

  decorate(item) {
    const status = fmt.statusMeta(item.status)
    return Object.assign({}, item, {
      time: fmt.timeText(item.scheduledAt),
      statusText: status.text,
      statusCls: status.cls
    })
  },

  goReminders() {
    wx.switchTab({ url: '/pages/reminders/reminders' })
  },

  goDetail(e) {
    wx.setStorageSync('activeReminder', e.currentTarget.dataset.item)
    wx.navigateTo({ url: '/pages/reminder-detail/reminder-detail?id=' + e.currentTarget.dataset.item.id })
  },

  goPlanCode() {
    wx.navigateTo({ url: '/pages/plan-code/plan-code' })
  },

  goCreate() {
    wx.navigateTo({ url: '/pages/reminder-create/reminder-create' })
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
  }
})
