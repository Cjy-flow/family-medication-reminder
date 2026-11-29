const api = require('../../utils/api')
const fmt = require('../../utils/format')

Page({
  data: {
    code: '',
    preview: null,
    plans: [],
    profiles: [],
    profileNames: [],
    profileIndex: 0,
    loading: false,
    busy: false
  },

  onLoad() {
    this.loadProfiles()
  },

  loadProfiles() {
    api.listProfiles()
      .then((rows) => {
        const profiles = rows || []
        this.setData({
          profiles,
          profileNames: profiles.map((p) => p.displayName + '（' + (p.profileType === 'SELF' ? '本人' : '家庭成员') + '）')
        })
      })
      .catch(() => {})
  },

  onCode(e) {
    this.setData({ code: String(e.detail.value || '').toUpperCase(), preview: null, plans: [] })
  },

  paste() {
    wx.getClipboardData({
      success: (res) => {
        const value = String(res.data || '').trim().toUpperCase()
        if (value) this.setData({ code: value, preview: null, plans: [] })
      }
    })
  },

  verify() {
    const code = this.data.code.trim()
    if (code.length < 4) {
      wx.showToast({ title: '请输入完整的用药计划码', icon: 'none' })
      return
    }
    this.setData({ loading: true })
    api.previewPlanCode(code)
      .then((res) => {
        const plans = (res.plans || []).map((p) => Object.assign({}, p, {
          timeText: (p.times || []).join(' / ')
        }))
        this.setData({
          preview: Object.assign({}, res, {
            expiresText: fmt.dateTimeText(res.expiresAt),
            codeTypeText: res.codeType === 'FAMILY_OTC' ? '家属代录 · 非处方药' : '本人录入 · 用药计划'
          }),
          plans,
          loading: false
        })
      })
      .catch(() => this.setData({ loading: false }))
  },

  onProfile(e) {
    this.setData({ profileIndex: Number(e.detail.value) })
  },

  accept() {
    const { preview, profiles, profileIndex, code, busy } = this.data
    if (busy || !preview) return
    if (!profiles.length) {
      wx.showToast({ title: '请先创建用药档案', icon: 'none' })
      return
    }
    if (preview.accepted) {
      wx.showToast({ title: '该计划码已被领取', icon: 'none' })
      return
    }
    const profile = profiles[profileIndex]
    wx.showModal({
      title: '确认接收用药计划',
      content: '提供人：' + (preview.providerName || '-') + '；接收档案：' + profile.displayName + '。确认后才会生成提醒。',
      confirmText: '确认接收',
      success: (res) => {
        if (!res.confirm) return
        this.setData({ busy: true })
        api.acceptPlanCode(code, { profileId: profile.id, confirmed: true })
          .then(() => {
            wx.showToast({ title: '已接收并生成提醒', icon: 'success' })
            setTimeout(() => wx.switchTab({ url: '/pages/reminders/reminders' }), 700)
          })
          .catch(() => this.setData({ busy: false }))
      }
    })
  }
})
