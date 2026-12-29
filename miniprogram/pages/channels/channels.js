const api = require('../../utils/api')
const fmt = require('../../utils/format')

const CHANNEL_LABELS = {
  IN_APP: '站内消息',
  SMS: '短信',
  SMS_DEMO: '模拟短信',
  WECHAT: '微信订阅消息',
  PUSH: '推送',
  SYSTEM: '系统消息',
  VOICE: '语音'
}

const STATUS_LABELS = {
  ACCEPTED: '已受理',
  CREATED: '已写入',
  SIMULATED: '已模拟',
  SENDING: '提交中',
  SENT: '已提交网关',
  DELIVERED: '已送达',
  FAILED: '发送失败',
  SKIPPED: '已跳过',
  PENDING: '待发送'
}

function decorateDeliveries(rows) {
  return (rows || []).map((row, index) => Object.assign({}, row, {
    key: 'delivery-' + index,
    channelText: CHANNEL_LABELS[row.channel] || row.channel || '其他渠道',
    statusText: STATUS_LABELS[row.status] || row.status || '未知状态',
    timeText: fmt.dateTimeText(row.createdAt) || '—'
  }))
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    settings: {
      phoneMasked: '',
      phoneVerified: false,
      smsEnabled: false,
      smsConfigured: false
    },
    phone: '',
    code: '',
    sending: false,
    deliveries: [],
    exporting: false,
    canExport: false,
    subscribing: false,
    subscriptionError: '',
    loading: true
  },

  onLoad(query = {}) {
    this.profileId = query.profileId || ''
    const supported = typeof wx.downloadFile === 'function' &&
      typeof wx.shareFileMessage === 'function' && typeof wx.getFileSystemManager === 'function'
    this.setData({ canExport: !!(this.profileId && supported && wx.env && wx.env.USER_DATA_PATH) })
  },

  async exportCalendar() {
    if (this.data.exporting || !this.data.canExport) return
    const app = getApp()
    const session = app.requireSession()
    if (!session) return
    this.setData({ exporting: true })
    const path = wx.env.USER_DATA_PATH + '/reminders-' + Date.now() + '.ics'
    let fs
    try {
      fs = wx.getFileSystemManager()
      await api.exportCalendar(this.profileId, path)
      // 网关有时会返回 HTTP 200 的错误页，避免把错误正文当作日历转发。
      const header = await new Promise((resolve, reject) => fs.readFile({
        filePath: path, encoding: 'utf8', position: 0, length: 15, success: resolve, fail: reject
      }))
      if (!header.data.startsWith('BEGIN:VCALENDAR')) throw new Error('无效的日历文件')
      if (this.unloaded || session !== app.getSession()) return
      await new Promise((resolve, reject) => wx.shareFileMessage({
        filePath: path, fileName: '用药提醒.ics', success: resolve, fail: reject
      }))
    } catch (err) {
      if (!this.unloaded && session === app.getSession() && !/cancel/i.test(err && err.errMsg)) {
        wx.showModal({ title: '导出失败', content: '导出失败，请检查网络或稍后重试', showCancel: false })
      }
    } finally {
      if (fs && fs.unlink) fs.unlink({ filePath: path, fail: () => {} })
      if (!this.unloaded) this.setData({ exporting: false })
    }
  },

  onUnload() { this.unloaded = true },

  onShow() {
    if (require('../../utils/ai-media').returning(this)) return
    this.load()
  },

  onPullDownRefresh() {
    this.load().then(() => wx.stopPullDownRefresh())
  },

  load() {
    return Promise.all([
      api.getChannels(),
      api.getDeliveryHistory().catch(() => [])
    ])
      .then(([settings, rows]) => {
        this.setData({
          settings: settings || this.data.settings,
          deliveries: decorateDeliveries(rows),
          loading: false
        })
      })
      .catch(() => this.setData({ loading: false }))
  },

  async subscribe() {
    const template = this.data.settings.wechatTemplate
    if (!template || this.data.subscribing) return
    if (typeof wx.requestSubscribeMessage !== 'function' || typeof wx.login !== 'function') {
      return this.setData({ subscriptionError: '当前微信版本不支持订阅，请升级后重试。' })
    }
    this.setData({ subscribing: true, subscriptionError: '' })
    try {
      const choice = await new Promise((resolve, reject) => wx.requestSubscribeMessage({
        tmplIds: [template], success: resolve, fail: reject
      }))
      if (choice[template] !== 'accept') {
        this.setData({ subscriptionError: '本次未授权。可在微信小程序设置里允许订阅后重试。' })
        return
      }
      // 仅换取当前微信的订阅身份，不改变登录会话或绑定账号。
      const login = await new Promise((resolve, reject) => wx.login({ success: resolve, fail: reject }))
      if (!login.code) throw new Error('未能确认当前微信，请重试。')
      await api.subscribeReminder(login.code, template)
      wx.showToast({ title: '已登记一次订阅', icon: 'success' })
      await this.load()
    } catch (err) {
      this.setData({ subscriptionError: (err && err.message) || '订阅未完成，请检查网络或微信授权后重试。' })
    } finally { this.setData({ subscribing: false }) }
  },

  async cancelSubscription() {
    if (this.data.subscribing) return
    this.setData({ subscribing: true, subscriptionError: '' })
    try {
      await api.cancelReminderSubscription()
      this.setData({ 'settings.hasSubscription': false, 'settings.wechatCredits': 0 })
      wx.showToast({ title: '已停止微信提醒', icon: 'success' })
    } catch (err) {
      this.setData({ subscriptionError: '停止失败，请重试。' })
    } finally { this.setData({ subscribing: false }) }
  },

  onPhone(e) {
    this.setData({ phone: e.detail.value })
  },

  onCode(e) {
    this.setData({ code: e.detail.value })
  },

  sendCode() {
    const phone = String(this.data.phone || '').trim()
    if (!/^\+?[0-9]{8,15}$/.test(phone)) {
      wx.showToast({ title: '请填写有效手机号', icon: 'none' })
      return
    }
    if (this.data.sending) return
    this.setData({ sending: true })
    api.requestPhoneCode(phone)
      .then(() => wx.showToast({ title: '验证码已发送', icon: 'success' }))
      .catch(() => {})
      .then(() => this.setData({ sending: false }))
  },

  verifyCode() {
    const code = String(this.data.code || '').trim()
    if (!/^[0-9]{6}$/.test(code)) {
      wx.showToast({ title: '请输入 6 位验证码', icon: 'none' })
      return
    }
    wx.showLoading({ title: '验证中' })
    api.verifyPhone(code)
      .then(() => {
        wx.hideLoading()
        wx.showToast({ title: '手机号已验证', icon: 'success' })
        this.setData({ code: '' })
        return this.load()
      })
      .catch(() => wx.hideLoading())
  },

  switchSms(e) {
    const enabled = e.detail.value
    if (enabled && (!this.data.settings.smsConfigured || !this.data.settings.phoneVerified)) {
      wx.showToast({ title: '请先验证手机号并配置短信服务', icon: 'none' })
      this.load()
      return
    }
    api.setSmsChannel(enabled)
      .then(() => {
        wx.showToast({ title: enabled ? '已开启短信提醒' : '已关闭短信提醒', icon: 'none' })
        return this.load()
      })
      .catch(() => this.load())
  }
})
