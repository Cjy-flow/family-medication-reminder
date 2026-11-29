const api = require('../../utils/api')
const fmt = require('../../utils/format')

const CHANNEL_LABELS = {
  IN_APP: '站内消息',
  SMS: '短信',
  PUSH: '推送',
  SYSTEM: '系统消息',
  VOICE: '语音'
}

const STATUS_LABELS = {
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

Page({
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
    loading: true
  },

  onShow() {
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
