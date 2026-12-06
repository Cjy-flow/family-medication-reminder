const api = require('../../utils/api')

function checkMinutes(value, label, min, max) {
  const text = String(value == null ? '' : value).trim()
  if (!text) return label + '不能为空'
  if (!/^\d+$/.test(text)) return label + '必须是整数'
  const n = Number(text)
  if (n < min || n > max) return label + '需在 ' + min + ' 至 ' + max + ' 分钟之间'
  return ''
}

Page({
  data: {
    warning: '30',
    autoMissed: '60',
    min: 5,
    max: 1440,
    warningError: '',
    autoError: '',
    saving: false
  },

  onLoad() {
    const cached = wx.getStorageSync('reminderPrefs')
    if (cached && cached.warningMinutes != null && cached.autoMissedMinutes != null) {
      this.setData({
        warning: String(cached.warningMinutes),
        autoMissed: String(cached.autoMissedMinutes)
      })
    }
    api.getReminderPreferences()
      .then((p) => {
        if (!p) return
        this.setData({
          min: p.minMinutes != null ? p.minMinutes : this.data.min,
          max: p.maxMinutes != null ? p.maxMinutes : this.data.max,
          warning: String(p.warningMinutes),
          autoMissed: String(p.autoMissedMinutes),
          warningError: '',
          autoError: ''
        })
      })
      .catch(() => {})
  },

  onWarning(e) {
    this.setData({ warning: e.detail.value })
    this.check()
  },

  onAuto(e) {
    this.setData({ autoMissed: e.detail.value })
    this.check()
  },

  check() {
    const { warning, autoMissed, min, max } = this.data
    const warningError = checkMinutes(warning, '漏服预警时间', min, max)
    let autoError = checkMinutes(autoMissed, '自动标记漏服时间', min, max)
    if (!warningError && !autoError && Number(autoMissed) <= Number(warning)) {
      autoError = '自动标记漏服时间必须晚于预警时间'
    }
    this.setData({ warningError, autoError })
    return { warningError, autoError }
  },

  save() {
    if (this.data.saving) return
    const errors = this.check()
    if (errors.warningError || errors.autoError) return
    const payload = {
      warningMinutes: Number(this.data.warning),
      autoMissedMinutes: Number(this.data.autoMissed)
    }
    this.setData({ saving: true })
    api.updateReminderPreferences(payload)
      .then(() => {
        wx.setStorageSync('reminderPrefs', payload)
        wx.showToast({ title: '设置已保存', icon: 'success' })
        setTimeout(() => wx.navigateBack(), 600)
      })
      .catch(() => this.setData({ saving: false }))
  }
})
