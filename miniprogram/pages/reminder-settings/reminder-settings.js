const api = require('../../utils/api')
const floating = require('../../utils/ai-float')

Page({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  onFloatLayout: floating.onFloatLayout,
  data: {
    warning: '90',
    autoMissed: '120',
    snooze: false,
    interval: '10',
    count: '1',
    saveError: '',
    doseWarning: true,
    careAlerts: false,
    autoSpeak: true,
    floatEnabled: false,
    ready: false,
    loadFailed: false,
    dirty: false,
    saving: false
  },

  onLoad() {
    this.unsubscribeSpeech = floating.subscribeSpeech(autoSpeak => this.setData({ autoSpeak }))
    this.setData({ floatEnabled: floating.enabled(), autoSpeak: floating.autoSpeak() })
    return this.loadPreferences()
  },

  onUnload() { this.disposed = true; if (this.unsubscribeSpeech) this.unsubscribeSpeech() },

  async loadPreferences() {
    this.setData({ loadFailed: false })
    try {
      const p = await api.getReminderPreferences()
      if (!p) throw new Error('预警设置为空')
      this.saved = {
        warning: String(p.warningMinutes),
        autoMissed: String(Number(p.warningMinutes) + 30),
        snooze: p.snoozeEnabled === true,
        interval: String(p.snoozeMinutes ?? 10), count: String(Math.min(2, p.snoozeCount || 1)),
        doseWarning: p.doseWarningEnabled !== false, careAlerts: p.careAlertsEnabled === true
      }
      this.setData({ ...this.saved, ready: true })
    } catch (_) {
      this.setData({ loadFailed: true })
    }
  },

  field(e) {
    if (!this.data.ready || this.data.saving) return
    const key = e.currentTarget.dataset.field
    const value = e.detail.value
    if (key === 'autoMissed') return
    const patch = { [key]: value, saveError: '' }
    if (key === 'warning') patch.autoMissed = /^[0-9]+$/.test(value) && Number(value) >= 5 && Number(value) <= 1410
      ? String(Number(value) + 30) : '—'
    this.setData(patch)
    this.markDirty(Object.keys(this.saved).some(key => this.data[key] !== this.saved[key]))
  },

  markDirty(dirty) {
    if (dirty === this.data.dirty) return
    this.setData({ dirty })
    if (!wx.enableAlertBeforeUnload || !wx.disableAlertBeforeUnload) return
    if (dirty) {
      wx.enableAlertBeforeUnload({ message: '预警设置尚未保存，返回将丢失本次修改。确定返回吗？' })
    } else {
      wx.disableAlertBeforeUnload({})
    }
  },

  changeFloat(e) {
    try {
      floating.setEnabled(e.detail.value)
    } catch (_) {
      wx.showToast({ title: '未能保存悬浮球设置，请重试', icon: 'none' })
    }
    this.setData({ floatEnabled: floating.enabled() })
  },

  changeVoice(e) {
    const autoSpeak = e.detail.value
    try {
      floating.setAutoSpeak(autoSpeak)
    } catch (_) {
      this.setData({ autoSpeak: this.data.autoSpeak })
      wx.showToast({ title: '自动播报设置保存失败，请重试', icon: 'none' })
      return
    }
    this.setData({ autoSpeak })
  },

  async save() {
    if (!this.data.ready || !this.data.dirty || this.data.saving) return
    const { warning, autoMissed, snooze, interval, count, doseWarning, careAlerts } = this.data
    const valid = (value, min) => /^[0-9]+$/.test(value) && Number(value) >= min && Number(value) <= 1440
    let saveError = ''
    if (!valid(warning, 5) || Number(warning) > 1410 || Number(autoMissed) !== Number(warning) + 30) {
      saveError = '漏服预警时间请填写 5 至 1410 的整数分钟。'
    } else if (snooze && (!valid(count, 1) || Number(count) > 2)) {
      saveError = '稍后提醒只能设置 1 或 2 次。'
    } else if (snooze && (!valid(interval, 1) || Number(interval) * Number(count) > Number(warning))) {
      saveError = '间隔须为正整数，间隔 × 次数不能超过漏服预警时间。'
    }
    if (saveError) return this.setData({ saveError })
    this.setData({ saving: true, saveError: '' })
    try {
      const next = { warning, autoMissed, snooze, interval: snooze ? interval : this.saved.interval,
        count: snooze ? count : this.saved.count, doseWarning, careAlerts }
      await api.updateReminderPreferences({
        warningMinutes: Number(warning), autoMissedMinutes: Number(autoMissed),
        snoozeEnabled: snooze, snoozeMinutes: Number(next.interval), snoozeCount: Number(next.count),
        doseWarningEnabled: doseWarning, careAlertsEnabled: careAlerts
      })
      if (this.disposed) return
      this.saved = next
      this.setData(next)
      this.markDirty(false)
      wx.showToast({ title: '已保存预警设置', icon: 'success' })
    } catch (error) {
      if (!this.disposed) this.setData({ saveError: '预警设置保存失败，请重试。' })
    } finally {
      if (!this.disposed) this.setData({ saving: false })
    }
  }
})
