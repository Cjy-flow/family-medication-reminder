const api = require('../../utils/api')
const app = getApp()

function validPhone(phone) {
  return /^1[3-9][0-9]{9}$/.test(phone)
}

function message(error) {
  return error && error.status && error.status < 500
    ? error.message
    : '请求未完成，请稍后重试'
}

Page({
  data: {
    step: 'phone',
    phone: '',
    code: '',
    demoCode: '',
    newPassword: '',
    confirmPassword: '',
    phoneError: '',
    codeError: '',
    passwordError: '',
    confirmError: '',
    saving: false,
    sending: false,
    verifying: false,
    countdown: 0
  },

  onLoad() {
    const opener = this.getOpenerEventChannel && this.getOpenerEventChannel()
    if (opener && opener.on) opener.on('prefill', ({ phone }) => {
      if (typeof phone === 'string') this.setData({ phone: phone.replace(/[^0-9]/g, '').slice(0, 11) })
    })
  },

  onUnload() {
    this.unloaded = true
    this.ticket = ''
    clearInterval(this.timer)
  },

  inputPhone(e) {
    const raw = e.detail.value
    const phone = raw.replace(/[^0-9]/g, '').slice(0, 11)
    if (phone !== this.data.phone) this.setData({ phone, code: '', demoCode: '', phoneError: '', codeError: '' })
    if (phone !== raw) return phone
  },

  inputCode(e) {
    const raw = e.detail.value
    const code = raw.replace(/[^0-9]/g, '').slice(0, 6)
    this.setData({ code, codeError: '', demoCode: '' })
    if (code !== raw) return code
  },

  inputPassword(e) {
    const field = e.currentTarget.dataset.field
    this.setData({ [field]: e.detail.value, passwordError: '', confirmError: '' })
  },

  startCountdown(seconds) {
    clearInterval(this.timer)
    const deadline = Date.now() + seconds * 1000
    const refresh = () => {
      const countdown = Math.max(0, Math.ceil((deadline - Date.now()) / 1000))
      this.setData({ countdown })
      if (!countdown) clearInterval(this.timer)
    }
    refresh()
    if (this.data.countdown) this.timer = setInterval(refresh, 250)
  },

  async sendCode() {
    const { phone, countdown, step } = this.data
    if (this.pending || countdown || step !== 'phone') return
    if (!validPhone(phone)) {
      this.setData({ phoneError: '请输入有效的 11 位手机号' })
      return
    }

    this.pending = true
    this.setData({ sending: true, phoneError: '', codeError: '', code: '', demoCode: '' })
    try {
      const result = await api.sendPasswordResetCode({ phone })
      if (this.unloaded) return
      if (!result || !Number.isFinite(result.cooldownSeconds)) throw new Error('Invalid SMS response')
      const demoCode = result.demo && /^[0-9]{6}$/.test(result.demoCode) ? result.demoCode : ''
      this.setData({ code: demoCode, demoCode })
      this.startCountdown(result.cooldownSeconds)
      if (!demoCode) wx.showToast({ title: '验证码已发送', icon: 'none' })
    } catch (error) {
      if (!this.unloaded) this.setData({ phoneError: message(error) })
    } finally {
      this.pending = false
      if (!this.unloaded) this.setData({ sending: false })
    }
  },

  async verifyCode() {
    const { phone, code, step } = this.data
    if (this.pending || step !== 'phone') return
    if (!validPhone(phone)) {
      this.setData({ phoneError: '请输入有效的 11 位手机号' })
      return
    }
    if (!/^[0-9]{6}$/.test(code)) {
      this.setData({ codeError: '请输入 6 位短信验证码' })
      return
    }

    this.pending = true
    this.setData({ verifying: true, codeError: '', phoneError: '' })
    try {
      const result = await api.verifyPasswordResetCode({ phone, code })
      if (this.unloaded) return
      if (!result || !/^[A-Za-z0-9_-]{43}$/.test(result.ticket)) throw new Error('Invalid reset ticket')
      this.ticket = result.ticket
      this.setData({ step: 'password', code: '', demoCode: '' })
    } catch (error) {
      if (!this.unloaded) this.setData({ codeError: message(error), demoCode: '' })
    } finally {
      this.pending = false
      if (!this.unloaded) this.setData({ verifying: false })
    }
  },

  reverify() {
    if (this.pending) return
    this.ticket = ''
    this.setData({ step: 'phone', newPassword: '', confirmPassword: '', passwordError: '', confirmError: '' })
  },

  async savePassword() {
    const { phone, newPassword, confirmPassword, step } = this.data
    if (this.pending || this.saved || step !== 'password' || !this.ticket) return
    if (!newPassword.trim() || newPassword.length < 8 || newPassword.length > 72) {
      this.setData({ passwordError: '请输入 8 至 72 位新密码' })
      return
    }
    if (newPassword !== confirmPassword) {
      this.setData({ confirmError: '两次输入的密码不一致' })
      return
    }

    this.pending = true
    this.setData({ saving: true, passwordError: '', confirmError: '' })
    try {
      await api.completePasswordReset({ ticket: this.ticket, newPassword, confirmPassword })
      if (this.unloaded) return
      this.saved = true
      this.ticket = ''
      this.setData({ newPassword: '', confirmPassword: '' })
      app.passwordResetPhone = phone
      wx.navigateBack({ fail: () => wx.reLaunch({ url: '/pages/login/login' }) })
    } catch (error) {
      if (this.unloaded) return
      if (error && error.code === 'PASSWORD_RESET_TICKET_INVALID') {
        this.pending = false
        this.reverify()
        this.setData({ codeError: message(error) })
      } else {
        this.setData({ passwordError: message(error) })
      }
    } finally {
      this.pending = false
      if (!this.unloaded) this.setData({ saving: false })
    }
  }
})
