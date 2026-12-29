const api = require('../../utils/api')
const fmt = require('../../utils/format')
const profileRole = require('../../utils/profile-role')
const tabBar = require('../../utils/tab-bar')
const { collapseDoses } = require('../../utils/reminder-doses')
const app = getApp()
const { important } = require('../../utils/care-notices')
const announcementRead = require('../../utils/announcement-read')
const voice = require('../../components/ai-composer/voice')
const modules = [
  { id: 'today', title: '今日服药', hint: '查看提醒、确认和补记' },
  { id: 'manage', title: '用药管理', hint: '用药档案、计划和库存' },
  { id: 'ask', title: 'AI问答', hint: '说话、打字或拍照提问' },
  { id: 'family', title: '家庭照护', hint: '家人授权和接收计划' },
  { id: 'news', title: '消息与预警', hint: '查看申请、预警和公告' }
]

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    modules, reading: false, playingId: '', importantCount: 0,
    aiOpen: false, aiRecording: false, aiTranscribing: false, aiCancel: false,
    greeting: '',
    user: null,
    initial: '我',
    profileName: '',
    today: '',
    weekday: '',
    pendingCount: 0,
    careEntries: [],
    loadError: false,
    noticeFailed: false,
    unreadCount: 0,
    next: null,
    todayList: [],
    hasProfile: true,
    loading: true
  },

  onShow() {
    if (!app.requireSession()) return
    tabBar.sync(this, 0, false)
    this.load()
    this.loadUnread()
  },

  onHide() {
    this.cancelAiRecord()
    if (this.data.aiOpen) this.setData({ aiOpen: false })
  },

  onUnload() {
    this.cancelAiRecord()
  },

  /** 首页角标同时统计站内消息与未读系统公告，任一接口失败仍保留另一边的结果 */
  loadUnread() {
    const seq = this.noticeSeq = (this.noticeSeq || 0) + 1
    const settle = promise => promise.then(value => ({ ok: true, value }), () => ({ ok: false, value: null }))
    return Promise.all([settle(api.getNotifications()), settle(api.getAnnouncements())])
      .then(([noticeResult, announcementResult]) => {
        if (seq !== this.noticeSeq) return
        const noticeOk = noticeResult.ok
        const announcementOk = announcementResult.ok
        const page = noticeOk ? noticeResult.value : null
        const items = (page && page.items) || (Array.isArray(page) ? page : [])
        const personalUnread = page && typeof page.unreadCount === 'number'
          ? page.unreadCount
          : items.filter(x => !x.read).length
        const announcementUnread = announcementOk && Array.isArray(announcementResult.value)
          ? announcementRead.unreadCount(announcementResult.value)
          : 0
        this.setData({
          importantCount: items.filter(important).length,
          noticeFailed: !noticeOk || !announcementOk,
          unreadCount: (noticeOk ? personalUnread : 0) + announcementUnread
        })
      })
  },

  onPullDownRefresh() {
    this.loadUnread()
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
          label: profileRole.describe(p, me).badge, shortId: p.id.slice(-6) })) })
        app.globalData.user = me
        app.globalData.profileId = (own && own.id) || ''

        if (!profile) {
          this.setData({
            greeting: fmt.greeting(),
            user: me,
            initial: String(me.displayName || '我').slice(0, 1),
            profileId: '',
            role: entries.length ? '请选择档案' : '本人型',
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
            const now = new Date()
            const upcoming = pending.map(x => String(x.scheduledAt || '').replace(' ', 'T'))
              .filter(x => x.slice(0, 10) > today || (x.startsWith(today) &&
                Number(x.slice(11, 13)) * 60 + Number(x.slice(14, 16)) >= now.getHours() * 60 + now.getMinutes()))
              .sort()[0]

            this.setData({
              greeting: fmt.greeting(),
              user: me,
              initial: String(me.displayName || '我').slice(0, 1),
              profileId: profile.id,
              profileName: profile.displayName, role: profileRole.describe(profile, me).badge,
              hasProfile: true,
              viewOnly: !profile.isOwner && !managed.includes(profile) &&
                !(profile.authorizations || []).includes('CONFIRM_MEDICATION'),
              today: today.slice(5).replace('-', ' / '),
              weekday: fmt.weekdayText(today + 'T00:00'),
              firstAt: !todayList.length && pending && pending.length
                ? pending.map(x => x.scheduledAt).sort()[0].replace('T', ' ').slice(0, 16) : '',
              pendingCount: todayList.length,
              upcoming: upcoming ? (upcoming.startsWith(today) ? upcoming.slice(11, 16) : upcoming.slice(0, 16).replace('T', ' ')) : '',
              ownPlan: profile.isOwner,
              canReadRecords: !!profile.isOwner || managed.includes(profile) ||
                (profile.authorizations || []).includes('VIEW_MEDICATION_RECORDS'),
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

  careReadingItems() {
    const d = this.data
    const name = (d.user && d.user.displayName) || '未获取到昵称'
    const items = [
      { id: 'bar-settings', asset: 'page-settings' },
      { id: 'bar-exit', asset: 'page-exit' },
      { id: 'care-identity', text: [d.greeting, '当前登录账号', name].filter(Boolean).join('，') }
    ]

    if (d.loadError) {
      items.push({ id: 'care-daily', text: '读取失败，点击重试' })
    } else if (d.hasProfile && !d.loading) {
      const parts = []
      if (d.role || d.profileName) parts.push([d.role, d.profileName || '读取档案中'].filter(Boolean).join('，'))
      parts.push('今日待服药' + (d.pendingCount || 0) + '次')
      if (d.upcoming) parts.push('下一次提醒' + d.upcoming)
      if (d.next) parts.push('待确认' + d.next.time + '，' + d.next.medicineName + '，' + d.next.dosageText)
      else if (!d.upcoming) parts.push('今天没有待服药提醒')
      if (d.viewOnly) parts.push('当前档案仅可查看')
      items.push({ id: 'care-daily', text: parts.join('，') })
    } else if (!d.loading) {
      if (!d.careEntries || !d.careEntries.length) items.push({ id: 'care-daily', text: '去新建用药档案' })
      else d.careEntries.forEach(entry => items.push({
        id: 'care-daily',
        text: [entry.name, entry.label, '查看提醒'].filter(Boolean).join('，')
      }))
    }

    if (d.importantCount) items.push({ id: 'care-urgent', text: d.importantCount + '条重要消息未读，查看' })
    items.push({ id: 'care-features', asset: 'page-features' })

    // 与页面宫格的视觉顺序一致：从上到下逐行、同一行从左到右。
    modules.forEach(item => {
      if (item.id === 'news' && d.noticeFailed) {
        items.push({ id: item.id, text: '消息与预警，消息读取失败，点此查看' })
      } else if (item.id === 'news' && d.unreadCount) {
        items.push({ id: item.id, text: '消息与预警，' + d.unreadCount + '条未读消息' })
      } else {
        items.push({ id: item.id, asset: 'page-' + item.id })
      }
    })

    items.push({ id: 'care-more', asset: 'page-more' })
    items.push({ id: 'care-note', asset: 'page-note' })
    return items
  },

  revealCareReading(playingId) {
    if (playingId === 'bar-settings' || playingId === 'bar-exit') {
      if (wx.pageScrollTo) wx.pageScrollTo({ scrollTop: 0, duration: 200 })
      return
    }
    if (!wx.createSelectorQuery) return
    const anchors = {
      'care-identity': '#care-identity',
      'care-daily': '#care-daily',
      'care-urgent': '#care-urgent',
      'care-features': '#care-features',
      'care-more': '#care-more',
      'care-note': '#care-note'
    }
    const query = wx.createSelectorQuery()
    query.select(anchors[playingId] || '#care-' + playingId).boundingClientRect()
    query.selectViewport().scrollOffset()
    query.exec(([rect, scroll]) => {
      if (this.data.playingId !== playingId || !rect || !scroll) return
      const info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync()
      const topGuard = 112
      const bottomGuard = 112
      if (rect.top < topGuard || rect.bottom > info.windowHeight - bottomGuard) {
        wx.pageScrollTo({ scrollTop: Math.max(0, scroll.scrollTop + rect.top - 124), duration: 200 })
      }
    })
  },

  readModules() {
    if (this.data.reading) return require('../../utils/speech-focus').stop()
    if (!this.data.care || !this.data.care.read) {
      wx.showToast({ title: '请先在右上角设置中开启功能模块朗读', icon: 'none' })
      return
    }
    const items = this.careReadingItems()
    const started = require('../../utils/care-page-speech').page(items, (playingId, reading) => {
      this.setData({ playingId, reading })
      if (playingId) this.revealCareReading(playingId)
    })
    if (!started) wx.showToast({ title: '当前有语音或录音正在进行，请稍后再试', icon: 'none' })
  },

  noop() {},

  openAiVoice() {
    require('../../utils/speech-focus').stop()
    this.cancelAiRecord()
    this.setData({ aiOpen: true, aiRecording: false, aiTranscribing: false, aiCancel: false })
  },

  closeAiVoice() {
    this.cancelAiRecord()
    if (this.data.aiOpen) this.setData({ aiOpen: false })
  },

  cancelAiRecord() {
    const press = this.aiPress
    this.aiPress = null
    if (press) press(true)
    if (this.data.aiRecording || this.data.aiTranscribing || this.data.aiCancel) {
      this.setData({ aiRecording: false, aiTranscribing: false, aiCancel: false })
    }
  },

  startAiVoice(e) {
    if (this.aiPress || this.data.aiTranscribing) return
    const touch = e && e.touches && e.touches[0]
    this.aiStartY = touch ? touch.clientY : 0
    this.setData({ aiRecording: true, aiCancel: false })
    this.aiPress = voice.begin((state, message) => {
      if (!state) this.aiPress = null
      if (!this.data.aiOpen) return
      const recording = state === 'asking' || state === 'listening'
      const transcribing = state === 'waiting'
      if (this.data.aiRecording !== recording || this.data.aiTranscribing !== transcribing) {
        this.setData({ aiRecording: recording, aiTranscribing: transcribing })
      }
      if (message) wx.showToast({ title: message, icon: 'none' })
    }, text => {
      if (!this.data.aiOpen) return
      this.setData({ aiOpen: false, aiRecording: false, aiTranscribing: false, aiCancel: false })
      this.openAiQuestion(text)
    }, () => this.data.aiCancel)
  },

  moveAiVoice(e) {
    if (!this.aiPress || !this.data.aiRecording) return
    const touch = e && e.touches && e.touches[0]
    if (!touch) return
    const cancel = this.aiStartY - touch.clientY > 60
    if (cancel !== this.data.aiCancel) this.setData({ aiCancel: cancel })
  },

  endAiVoice() {
    const press = this.aiPress
    if (!press) return
    this.aiPress = null
    press(this.data.aiCancel)
  },

  openAiQuestion(text) {
    app.globalData.aiEntryMode = 'chat'
    app.globalData.aiPendingQuestion = text
    wx.switchTab({
      url: '/pages/ai/ai',
      fail: () => {
        app.globalData.aiPendingQuestion = ''
        wx.showToast({ title: '未能打开 AI 助手，请重试', icon: 'none' })
      }
    })
  },

  openModule(e) {
    const key = e.currentTarget.dataset.id
    if (key === 'manage') return this.setData({ management: !this.data.management })
    if (key === 'today') return this.goReminders()
    if (key === 'ask') {
      app.globalData.aiEntryMode = 'chat'
      return this.goAi()
    }
    if (key === 'family') return this.goFamily()
    if (key === 'news') return this.goNotifications()
  },

  manageRoute(e) {
    const page = e.currentTarget.dataset.page
    if (page === 'profile') return wx.switchTab({ url: '/pages/profile/profile' })
    if (!['calendar', 'plan-list', 'records', 'statistics'].includes(page)) return
    if (!this.data.profileId) return this.goProfiles()
    const name = this.data.profileName
    const planScope = page === 'plan-list' && name
      ? '&name=' + encodeURIComponent(name) + '&purpose=' + (this.data.ownPlan ? 'own' : 'family') : ''
    wx.navigateTo({ url: '/pages/' + page + '/' + page + '?profileId=' + encodeURIComponent(this.data.profileId) + planScope })
  },

  toggleMore() { this.setData({ more: !this.data.more }) },

  goCareReminders(e) {
    app.globalData.reminderProfileId = e.currentTarget.dataset.id
    wx.switchTab({ url: '/pages/reminders/reminders' })
  },

  goReminders() {
    app.globalData.reminderProfileId = this.data.profileId
    wx.switchTab({ url: '/pages/reminders/reminders' })
  },

  /** 点击今日用药概况卡，进入与第二张参考图一致的提醒页 */
  openDaily() {
    if (this.data.loading || !this.data.hasProfile || !this.data.profileId) return
    this.goReminders()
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
