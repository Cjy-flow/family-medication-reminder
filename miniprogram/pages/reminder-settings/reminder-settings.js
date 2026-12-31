const api = require('../../utils/api')
const floating = require('../../utils/ai-float')
const app = getApp()

const REAL_NAME_TEXT = {
  UNVERIFIED: '未认证',
  PENDING: '认证中',
  VERIFIED: '已认证',
  FAILED: '认证失败'
}

require('../../utils/care-mode').register({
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
    saving: false,
    careSwitch: false,
    // 账号与安全、关于系统、退出登录已统一收进设置页
    user: {},
    realNameText: '未认证',
    pwdLabel: '修改密码',
    pwdStatusText: '已设置',
    pwdStatusClass: 'menu-status--VERIFIED',
    showPassword: false,
    pwdMode: 'change',
    smsCode: '',
    smsLeft: 0,
    smsSending: false,
    demoCode: '',
    busy: false,
    pwd: {
      currentPassword: '',
      newPassword: '',
      confirmPassword: ''
    }
  },

  onLoad() {
    this.unsubscribeSpeech = floating.subscribeSpeech(autoSpeak => this.setData({ autoSpeak }))
    this.setData({ floatEnabled: floating.enabled(), autoSpeak: floating.autoSpeak() })
    if (app.globalData.user) this.applyAccount(app.globalData.user)
    return this.loadPreferences()
  },

  onShow() {
    this.loadAccount()
  },

  onHide() { this.cancelClosure() },
  onUnload() {
    this.closurePassword = ''
    this.disposed = true
    this.clearSmsTimer()
    if (this.unsubscribeSpeech) this.unsubscribeSpeech()
  },

  applyAccount(user) {
    const hasPassword = user.hasPassword !== false
    this.setData({
      user,
      realNameText: REAL_NAME_TEXT[user.realNameStatus] || '未认证',
      pwdLabel: hasPassword ? '修改密码' : '设置密码',
      pwdStatusText: hasPassword ? '已设置' : '未设置',
      pwdStatusClass: hasPassword ? 'menu-status--VERIFIED' : 'menu-status--UNVERIFIED'
    })
  },

  async loadAccount() {
    try {
      const user = await api.getMe()
      if (this.disposed || !user) return
      app.globalData.user = user
      this.applyAccount(user)
    } catch (_) { /* 设置页其他功能不因账号状态刷新失败而不可用 */ }
  },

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

  enterCare() {
    if (this.data.dirty || this.data.saving) {
      wx.showToast({ title: '请先保存预警设置', icon: 'none' })
      return false
    }
    const mode = require('../../utils/care-mode')
    try {
      mode.update({ enabled: true })
      wx.switchTab({ url: '/pages/home/home', fail() {
        wx.showToast({ title: '请点首页按钮返回', icon: 'none' })
      } })
      return true
    } catch (_) {
      wx.showToast({ title: '关怀设置未保存，请重试', icon: 'none' })
      return false
    }
  },

  toggleCare(e) {
    if (!e.detail.value) return
    this.setData({ careSwitch: true })
    if (this.data.dirty || this.data.saving) {
      this.setData({ careSwitch: false })
      wx.showToast({ title: '请先保存预警设置', icon: 'none' })
      return
    }
    wx.showModal({
      title: '开启关怀模式',
      content: '将切换为大字、简明、可朗读的界面。进入后可在首页右上角「设置」中调整或退出关怀模式。',
      cancelText: '取消',
      confirmText: '开启',
      success: (res) => {
        if (!res.confirm) {
          this.setData({ careSwitch: false })
          return
        }
        if (!this.enterCare()) this.setData({ careSwitch: false })
      },
      fail: () => this.setData({ careSwitch: false })
    })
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
  },

  goRealName() {
    wx.navigateTo({ url: '/pages/real-name/real-name' })
  },

  openPassword() {
    const user = this.data.user || {}
    if (user.mustChangePassword) return
    // 手机号开户账号没有密码，先走短信验证码设置；已有密码则校验当前密码。
    this.setData({
      showPassword: true,
      pwdMode: user.hasPassword === false ? 'set' : 'change',
      smsCode: '',
      demoCode: '',
      pwd: { currentPassword: '', newPassword: '', confirmPassword: '' }
    })
  },

  closePassword() {
    if (this.data.busy) return
    this.clearSmsTimer()
    this.setData({ showPassword: false })
  },

  onPwdInput(e) {
    const key = e.currentTarget.dataset.key
    this.setData({ ['pwd.' + key]: e.detail.value })
  },

  onSmsInput(e) {
    this.setData({ smsCode: e.detail.value })
  },

  /** 验证码发到账号绑定手机号；后端不接收号码，前端也没有明文号码可传 */
  sendPasswordCode() {
    if (this.data.smsSending || this.data.smsLeft > 0) return
    this.setData({ smsSending: true })
    api.sendPasswordCode()
      .then((res) => {
        if (this.disposed) return
        const demoCode = (res && res.demoCode) || ''
        this.setData({
          smsSending: false,
          smsLeft: (res && res.cooldownSeconds) || 60,
          // 演示环境回传随机验证码：直接填入，省掉在短信与页面之间来回看
          smsCode: demoCode || this.data.smsCode,
          demoCode: demoCode
        })
        this.startSmsTimer()
        wx.showToast({ title: '验证码已发送', icon: 'none' })
      })
      .catch(() => { if (!this.disposed) this.setData({ smsSending: false }) })
  },

  startSmsTimer() {
    this.clearSmsTimer()
    this.smsTimer = setInterval(() => {
      if (this.disposed) return this.clearSmsTimer()
      const left = this.data.smsLeft - 1
      if (left <= 0) {
        this.clearSmsTimer()
        this.setData({ smsLeft: 0 })
        return
      }
      this.setData({ smsLeft: left })
    }, 1000)
  },

  clearSmsTimer() {
    if (this.smsTimer) {
      clearInterval(this.smsTimer)
      this.smsTimer = null
    }
  },

  submitPassword() {
    if (this.data.busy) return
    const pwd = this.data.pwd
    const isSet = this.data.pwdMode === 'set'

    if (isSet && !/^\d{6}$/.test(this.data.smsCode)) {
      wx.showToast({ title: '请输入 6 位验证码', icon: 'none' })
      return
    }
    if (!isSet && !pwd.currentPassword) {
      wx.showToast({ title: '请输入当前密码', icon: 'none' })
      return
    }
    if (!pwd.newPassword) {
      wx.showToast({ title: '请输入新密码', icon: 'none' })
      return
    }
    if (pwd.newPassword.length < 8 || pwd.newPassword.length > 72) {
      wx.showToast({ title: '新密码须为 8 至 72 位', icon: 'none' })
      return
    }
    if (!isSet && pwd.currentPassword === pwd.newPassword) {
      wx.showToast({ title: '新密码不能与当前密码相同', icon: 'none' })
      return
    }
    if (pwd.newPassword !== pwd.confirmPassword) {
      wx.showToast({ title: '两次输入不一致', icon: 'none' })
      return
    }

    this.setData({ busy: true })
    const request = isSet
      ? api.setPassword({ code: this.data.smsCode, newPassword: pwd.newPassword })
      : api.changePassword({ currentPassword: pwd.currentPassword, newPassword: pwd.newPassword })

    request
      .then(() => {
        if (this.disposed) return
        this.clearSmsTimer()
        this.setData({
          busy: false, showPassword: false, pwdMode: 'change',
          pwd: { currentPassword: '', newPassword: '', confirmPassword: '' }
        })
        /*
         * 改密/设密都会推进 sessionVersion，旧令牌立即失效。
         * 与其等下一次请求 401 再被静默踢走，不如在这里明确告诉用户用新密码重新登录。
         */
        wx.showModal({
          title: isSet ? '密码已设置' : '密码已修改',
          content: isSet
            ? '现在可用「手机号 + 新密码」登录，也可以继续用手机号验证码登录。为安全起见需要重新登录。'
            : '为安全起见，需要重新登录。',
          showCancel: false,
          confirmText: '去登录',
          complete: () => app.logout()
        })
      })
      .catch(() => { if (!this.disposed) this.setData({ busy: false }) })
  },

  about() {
    wx.showModal({
      title: '关于系统',
      content: '基于 Spring Boot 的家庭用药智能问答提醒系统（毕业设计原型）。\n\n小程序是用户与家属的客户端；Web 端仅提供管理员后台。所有演示数据均为虚构，系统不提供诊断、处方或剂量建议。',
      showCancel: false
    })
  },

  async checkClosure() {
    if (this.data.closing || this.data.busy) return
    this.setData({ closing: true })
    try {
      const state = await api.accountClosure()
      if (!state.canCloseAccount) {
        const active = state.activeRelationCount > 0
        return wx.showModal({ title: '暂不能注销', content: state.message || '请稍后再试',
          showCancel: active, confirmText: active ? '管理关系' : '知道了',
          success: r => { if (active && r.confirm) wx.navigateTo({ url: '/pages/family/family' }) } })
      }
      if (!state.passwordSet) return wx.showModal({ title: '请先设置密码', content: '注销需使用当前密码验证身份。',
        confirmText: '设置密码', success: r => { if (r.confirm) this.openPassword() } })
      this.setData({ showClosure: true })
    } catch (err) { wx.showToast({ title: err.message || '检查失败，请重试', icon: 'none' }) }
    finally { this.setData({ closing: false }) }
  },

  closureInput(e) { this.closurePassword = e.detail.value },
  cancelClosure() {
    if (this.data.closing) return
    this.closurePassword = ''
    this.setData({ showClosure: false })
  },
  confirmClosure() {
    if (this.data.closing || !this.data.showClosure) return
    if (!this.closurePassword) return wx.showToast({ title: '请输入当前密码', icon: 'none' })
    wx.showModal({ title: '确定永久注销账号？', content: '此操作不可撤销。如只想切换账号，请取消并使用退出登录。',
      confirmText: '确认注销', confirmColor: '#b22020', success: async r => {
        if (!r.confirm || this.data.closing || !this.data.showClosure) return
        this.setData({ closing: true })
        try {
          await api.closeMembership(this.closurePassword)
          this.closurePassword = ''
          this.setData({ showClosure: false })
          wx.removeStorageSync('rememberedPhone')
          app.logout()
        } catch (err) {
          wx.showModal({ title: '未能确认注销', content: err.message || '请检查网络后重新核对', showCancel: false })
        } finally { this.setData({ closing: false }) }
      } })
  },

  logout() {
    if (this.data.busy) return
    wx.showModal({
      title: '退出登录',
      content: '退出后将清除本机的登录状态与缓存，需要重新登录才能继续使用。',
      success: (res) => {
        if (!res.confirm) return
        if (this.data.busy) return
        this.setData({ busy: true })
        api.logoutSession().then(() => app.logout()).catch(() => {
          this.setData({ busy: false })
          wx.showModal({ title: '未能确认服务端退出', content: '可稍后重试，或仅清除本机登录状态。', confirmText: '仅本机', success: r => { if (r.confirm) app.logout() } })
        })
      }
    })
  }
})