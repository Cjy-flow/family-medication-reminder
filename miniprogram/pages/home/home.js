const api = require('../../utils/api')
const fmt = require('../../utils/format')
const profileRole = require('../../utils/profile-role')
const tabBar = require('../../utils/tab-bar')
const { collapseDoses } = require('../../utils/reminder-doses')
const app = getApp()
const { important } = require('../../utils/care-notices')
const badges = require('../../utils/inbox-badges')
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
    profileOptions: [],
    profileIndex: 0,
    profileCode: '',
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
    this.ageVisible = true
    this.showAgePrompt()
    tabBar.sync(this, 0, false)
    this.load()
    this.loadUnread()
  },

  async showAgePrompt() {
    if (!api.ageGuidance || !app.getSession) return
    const session = app.getSession()
    if (!session || this.ageChecking || this.acknowledging) return
    this.ageChecking = true
    const current = () => this.ageVisible && app.getSession() === session
    try {
      const { prompt, state } = await api.ageGuidance()
      if (!prompt || !current()) return
      const messages = {
        SENIOR: '为方便您日常用药管理，建议邀请家人协助管理用药档案、用药计划及提醒。也推荐在「我的 → 设置」开启关怀模式。',
        TEEN: '建议邀请家属或监护人协助管理用药。重要计划、用量和时间请与监护人一起核对。',
        UNKNOWN: '请完善账号本人的出生日期，以便使用建档和计划管理功能。已有资料和提醒保留。',
        CHILD: state === 'ACTIVE' ? '请监护人在家庭照护中发起申请并发送档案，核对后再确认授权。' : '请在年龄与监护中完成监护人同意。',
        UNDER_8: '您尚未满8周岁，请由父母或其他监护人为您建立用药档案并协助管理。'
      }
      const family = prompt === 'SENIOR' || prompt === 'TEEN' || (prompt === 'CHILD' && state === 'ACTIVE')
      if (!messages[prompt]) return
      // 原生弹窗按钮有字数限制，完整显示「邀请家人照护」。
      if (family && prompt !== 'CHILD') {
        this.inviteSession = session
        this.setData({ ageInvite: messages[prompt] })
        return
      }
      wx.showModal({
        title: '温馨提示', content: messages[prompt],
        confirmText: family ? '家庭照护' : '查看详情',
        cancelText: '暂不需要',
        success: res => {
          if (!current()) return
          this.acknowledging = true
          api.acknowledgeAge().catch(() => {}).finally(() => { this.acknowledging = false })
          if (res.confirm) wx.navigateTo({ url: family ? '/pages/family/family' : '/pages/age-protection/age-protection' })
        }
      })
    } catch (_) { /* 保留首页；稍后可从设置主动进入 */ }
    finally { this.ageChecking = false }
  },

  respondToInvite(e) {
    if (!this.data.ageInvite || this.acknowledging) return
    this.setData({ ageInvite: '' })
    if (this.inviteSession !== app.getSession()) return
    this.acknowledging = true
    api.acknowledgeAge().catch(() => {}).finally(() => { this.acknowledging = false })
    if (e.currentTarget.dataset.invite) wx.navigateTo({ url: '/pages/family/family?inviteFamily=1' })
  },

  onHide() {
    if (this.data.ageInvite) this.setData({ ageInvite: '' })
    this.ageVisible = false
    this.cancelAiRecord()
    if (this.data.aiOpen) this.setData({ aiOpen: false })
  },

  onUnload() {
    this.ageVisible = false
    if (this.offInbox) this.offInbox()
    this.cancelAiRecord()
  },

  async loadUnread() {
    if (!this.offInbox) this.offInbox = badges.watch((unreadCount, importantCount) => {
      this.noticeSeq++
      this.setData({ unreadCount, importantCount, noticeFailed: false })
    })
    const seq = this.noticeSeq = (this.noticeSeq || 0) + 1
    try {
      const page = await api.getNotifications()
      if (seq !== this.noticeSeq) return
      const items = Array.isArray(page) ? page : page.items
      this.setData({
        importantCount: items.filter(important).length,
        noticeFailed: false,
        unreadCount: typeof page.unreadCount === 'number' ? page.unreadCount : items.filter(x => !x.read).length
      })
    } catch {
      if (seq === this.noticeSeq) this.setData({ noticeFailed: true })
    }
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
        // 首页只保留一个展示档案，其他有查看权限的档案只出现在选择器里。
        const options = [...(own ? [own] : []), ...care]
        if (this.homeSelection && this.homeSelection.userId !== me.id) this.homeSelection = null
        const profile = this.homeSelection
          ? options.find(p => p.id === this.homeSelection.id)
          : own || (managed.length === 1 ? managed[0] : care.length === 1 ? care[0] : null)
        const profileOptions = options.map(p => ({
          id: p.id,
          text: p.displayName + ' · ' + profileRole.describe(p, me).badge + ' · ' + p.id.slice(-6)
        }))
        // 没有明确档案时留出提示项，避免把第一位家人当成用户选择。
        if (!profile && options.length) profileOptions.unshift({ id: '', text: '请选择用药档案' })
        const picker = {
          profileOptions,
          profileIndex: profile ? profileOptions.findIndex(p => p.id === profile.id) : 0,
          profileCode: profile ? profile.id.slice(-6) : ''
        }
        app.globalData.user = me
        app.globalData.profileId = (own && own.id) || ''

        if (!profile) {
          this.setData({
            greeting: fmt.greeting(),
            user: me,
            initial: String(me.displayName || '我').slice(0, 1),
            profileId: '',
            ...picker,
            role: options.length ? '请选择档案' : '本人型',
            profileName: options.length ? '选择档案查看提醒' : '尚未创建档案',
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
              ...picker,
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
          user: null, initial: '我', next: null, hasProfile: false, profileOptions: [], profileIndex: 0, profileCode: '', pendingCount: 0,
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
      if (d.profileOptions.length > 1) parts.push('可切换档案')
      items.push({ id: 'care-daily', text: parts.join('，') })
    } else if (!d.loading) {
      items.push({ id: 'care-daily', text: d.profileOptions.length ? '请选择用药档案查看提醒' : '去新建用药档案' })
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
    this.openProfilePage(e.currentTarget.dataset.page)
  },

  openProfilePage(page) {
    if (page === 'profile') return wx.switchTab({ url: '/pages/profile/profile' })
    if (!['calendar', 'plan-list', 'records', 'statistics'].includes(page)) return
    if (!this.data.profileId) return this.goProfiles()
    const name = this.data.profileName
    const planScope = page === 'plan-list' && name
      ? '&name=' + encodeURIComponent(name) + '&purpose=' + (this.data.ownPlan ? 'own' : 'family') : ''
    wx.navigateTo({ url: '/pages/' + page + '/' + page + '?profileId=' + encodeURIComponent(this.data.profileId) + planScope })
  },

  toggleMore() { this.setData({ more: !this.data.more }) },

  switchHomeProfile(e) {
    const choice = this.data.profileOptions[Number(e.detail.value)]
    if (!choice || !choice.id || choice.id === this.data.profileId || !this.data.user) return
    require('../../utils/speech-focus').stop()
    this.homeSelection = { userId: this.data.user.id, id: choice.id }
    // 旧任务立即撤下，重新核对权限后再一次性展示新档案、计数与列表。
    this.setData({ loading: true, profileId: '', profileName: '读取档案中', role: '',
      todayList: [], pendingCount: 0, firstAt: '', upcoming: '', next: null })
    return this.load()
  },

  goReminders() {
    if (!this.data.profileId) {
      if (!this.data.loading) wx.showToast({ title: '请先选择用药档案', icon: 'none' })
      return
    }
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
    if (this.data.profileId && !this.data.canReadRecords) {
      wx.showToast({ title: '没有查看该档案服药记录的权限', icon: 'none' })
      return
    }
    this.openProfilePage('records')
  },

  goAi() {
    wx.switchTab({ url: '/pages/ai/ai' })
  },

  goFamily() {
    wx.navigateTo({ url: '/pages/family/family' })
  },

  goProfiles() {
    const query = this.data.profileId ? '?profileId=' + encodeURIComponent(this.data.profileId) : ''
    wx.navigateTo({ url: '/pages/profiles/profiles' + query })
  },

  goStatistics() {
    this.openProfilePage('statistics')
  },

  goNotifications() {
    wx.navigateTo({ url: '/pages/notifications/notifications' })
  }
})
