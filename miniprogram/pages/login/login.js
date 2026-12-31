const api = require('../../utils/api')
const app = getApp()

const REMEMBER_PHONE = 'rememberedPhone'

function normalizePhone(value) {
  return String(value || '')
    .replace(/[\s-]/g, '')
    .replace(/^\+86/, '')
    .replace(/^0086/, '')
}

function validPhone(value) {
  return /^1[3-9]\d{9}$/.test(value)
}

function userFrom(res) {
  return {
    id: res.userId,
    username: res.username,
    displayName: res.displayName,
    roles: res.roles || [],
    currentProfileId: res.currentProfileId || '',
    avatar: res.avatar || '',
    mustChangePassword: !!res.mustChangePassword,
    phoneMasked: res.phoneMasked || '',
    realNameStatus: res.realNameStatus || 'UNVERIFIED',
    newUser: !!res.newUser
  }
}

Page({
  data: {
    mode: 'sms', // sms | password
    phone: '',
    smsCode: '',
    password: '',
    remember: false,
    showPassword: false,
    focusField: '',
    topInset: 72,
    loading: false,
    sending: false,
    countdown: 0,
    countdownText: '获取验证码',
    demoCode: '',
    phoneError: '',
    codeError: '',
    loginError: '',
    // 密码登录被后端判定为「未注册」或「尚未设密」时，切回验证码登录后的说明条
    smsNotice: ''
  },

  onLoad() {
    // 自定义导航栏：按状态栏高度让出顶部空间，避免卡片钻进状态栏/胶囊按钮
    const info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync()
    this.setData({ topInset: (info.statusBarHeight || 20) + 24 })
    this.timers = {}
    if (app.isLoggedIn()) {
      this.openAccount(app.globalData.user)
      return
    }
    app.clearSession()
    wx.removeStorageSync('rememberedUsername')
    const phone = wx.getStorageSync(REMEMBER_PHONE)
    this.setData({ phone: validPhone(phone) ? phone : '', remember: validPhone(phone) })
  },

  onShow() {
    const phone = app.passwordResetPhone
    if (!phone) return
    delete app.passwordResetPhone
    this.setData({ mode: 'password', phone, password: '', showPassword: false,
      smsCode: '', demoCode: '', phoneError: '', codeError: '', loginError: '', smsNotice: '', focusField: '' })
    wx.showToast({ title: '密码已重设', icon: 'success' })
  },

  message(err) {
    return err && err.status && err.status < 500 ? err.message : '暂时无法完成请求，请检查网络后重试'
  },

  onUnload() {
    this.unloaded = true
    Object.keys(this.timers || {}).forEach((key) => {
      if (this.timers[key]) clearInterval(this.timers[key])
    })
  },

  switchMode(e) {
    if (this.data.loading) return
    const mode = e.currentTarget.dataset.mode
    if (mode && mode !== this.data.mode) {
      this.setData({ mode, focusField: '', loginError: '', showPassword: false, smsNotice: '' })
    }
  },

  onInput(e) {
    const field = e.currentTarget.dataset.field
    const patch = { [field]: e.detail.value, loginError: '' }
    if (field === 'smsCode') Object.assign(patch, { codeError: '', demoCode: '' })
    this.setData(patch)
  },

  onPhoneInput(e) {
    const raw = e.detail.value
    const phone = raw.replace(/[^0-9]/g, '').slice(0, 11)
    if (phone !== this.data.phone) {
      this.setData({ phone, phoneError: '', smsCode: '', codeError: '', demoCode: '', loginError: '', smsNotice: '' })
    }
    // 将过滤后的值直接交给原生输入框，即使页面数据没有变化。
    if (phone !== raw) return phone
  },

  onFocus(e) {
    this.setData({ focusField: e.currentTarget.dataset.field || '' })
  },

  onBlur() {
    this.setData({ focusField: '' })
  },

  togglePassword() {
    this.setData({ showPassword: !this.data.showPassword })
  },

  toggleRemember() {
    const remember = !this.data.remember
    this.setData({ remember })
    if (!remember) wx.removeStorageSync(REMEMBER_PHONE)
  },

  startCountdown(seconds, field) {
    const key = 'login'
    const textField = 'countdownText'
    if (this.timers[key]) clearInterval(this.timers[key])
    this.setData({ [field]: seconds, [textField]: seconds + 's' })
    this.timers[key] = setInterval(() => {
      const next = Number(this.data[field] || 0) - 1
      if (next <= 0) {
        clearInterval(this.timers[key])
        this.timers[key] = null
        this.setData({ [field]: 0, [textField]: '获取验证码' })
      } else {
        this.setData({ [field]: next, [textField]: next + 's' })
      }
    }, 1000)
  },

  /* ------------------------------ 手机号验证码登录 ------------------------------ */

  sendLoginCode() {
    if (this.data.loading || this.data.sending) return
    const phone = normalizePhone(this.data.phone)
    if (this.data.countdown) return
    if (!validPhone(phone)) return this.setData({ phoneError: '请输入有效的 11 位手机号' })
    const active = () => !this.unloaded
    this.setData({ sending: true, phoneError: '', codeError: '' })
    api.sendSmsCode(phone, 'LOGIN')
      .then(res => {
        if (!active()) return
        if (normalizePhone(this.data.phone) !== phone) return
        const demo = res.demo === true && typeof res.demoCode === 'string' && /^[0-9]{6}$/.test(res.demoCode)
          ? res.demoCode : ''
        this.setData({ demoCode: demo, smsCode: demo })
        this.startCountdown(res.cooldownSeconds || 60, 'countdown')
        if (res.demo === true && !demo) this.setData({ codeError: '未能获取演示验证码，请稍后重试' })
        else if (!demo) wx.showToast({ title: '验证码已发送', icon: 'none' })
      })
      .catch(err => { if (active()) this.setData({ phoneError: this.message(err) }) })
      .then(() => { if (active()) this.setData({ sending: false }) })
  },

  submitSms() {
    // setData 是异步的，连续两次点击可能在 loading 生效前都进来；
    // 验证码只能消费一次，第二次请求会把"已登录成功"覆盖成"验证码已失效"
    if (this.data.loading || this.smsSubmitting || this.data.sending) return
    const phone = normalizePhone(this.data.phone)
    const code = String(this.data.smsCode || '').trim()
    if (!validPhone(phone)) {
      this.setData({ phoneError: '请输入有效的 11 位手机号' })
      return
    }
    if (!/^\d{6}$/.test(code)) {
      this.setData({ codeError: '请输入 6 位验证码' })
      return
    }
    this.smsSubmitting = true
    this.setData({ loading: true })
    api.loginByPhone({ phone, code })
      .then(res => {
        if (res && res.state === 'NEED_BIRTH') {
          this.setData({ smsCode: '', demoCode: '' })
          this.selectComponent('#registration').start(res)
        } else this.finishLogin(res)
      })
      .catch(err => this.setData({ codeError: this.message(err), demoCode: '' }))
      .then(() => {
        this.smsSubmitting = false
        this.setData({ loading: false })
      })
  },

  /* -------------------------------- 密码登录 -------------------------------- */

  submitPassword() {
    const { password, loading, remember } = this.data
    if (loading) return
    const phone = normalizePhone(this.data.phone)
    if (!validPhone(phone)) {
      this.setData({ loginError: '请输入有效的 11 位手机号' })
      return
    }
    if (!password) {
      this.setData({ loginError: '请输入密码' })
      return
    }
    this.setData({ loading: true, loginError: '' })
    api.loginByPhonePassword({ phone, password })
      .then((res) => {
        if (remember && this.data.remember && res && res.accessToken && res.userId) {
          wx.setStorageSync(REMEMBER_PHONE, phone)
        }
        this.finishLogin(res)
      })
      .catch(err => {
        // 后端明确告知该手机号未注册，或账号还没有设置密码：
        // 继续让用户猜密码没有意义，直接切回短信验证码登录并保留已输入的手机号。
        // 新手机号在验码后继续完善注册资料。
        if (err && err.code === 'ACCOUNT_NOT_FOUND') {
          this.switchToSms('ACCOUNT_NOT_FOUND')
          return
        }
        if (err && err.code === 'PASSWORD_NOT_SET') {
          this.switchToSms('PASSWORD_NOT_SET')
          return
        }
        this.setData({ loginError: this.message(err) })
      })
      .then(() => this.setData({ loading: false }))
  },

  /** 密码登录无法继续时切回验证码登录：保留手机号，清掉密码与旧报错，并给出原因提示 */
  switchToSms(reason) {
    const unregistered = reason === 'ACCOUNT_NOT_FOUND'
    this.setData({
      mode: 'sms',
      password: '',
      showPassword: false,
      smsCode: '',
      demoCode: '',
      phoneError: '',
      codeError: '',
      loginError: '',
      focusField: '',
      smsNotice: unregistered
        ? '该手机号尚未注册，已切换到验证码登录，验证后请完善注册信息。'
        : '该账号尚未设置密码，请使用验证码登录，登录后可在「我的」中设置密码。'
    })
    wx.showToast({
      title: unregistered ? '手机号未注册，已切换验证码登录' : '账号未设密码，请用验证码登录',
      icon: 'none',
      duration: 2200
    })
  },

  /* -------------------------------- 登录完成 -------------------------------- */

  onRegistered(e) { this.finishLogin(e.detail) },
  finishLogin(res) {
    if (!res || !res.accessToken || !res.userId) {
      wx.showToast({ title: '登录结果异常，请重新登录', icon: 'none' })
      return
    }
    if (this.unloaded) return
    const user = userFrom(res)
    app.setSession(res.accessToken, user, res.expiresIn)
    this.openAccount(user)
  },

  openAccount(user) {
    const home = '/pages/home/home'
    const url = user.mustChangePassword ? '/pages/profile/profile' : app.loginTarget || home
    app.loginTarget = ''
    wx.reLaunch({
      url,
      fail: () => wx.switchTab({
        url: user.mustChangePassword ? '/pages/profile/profile' : home,
        fail: () => wx.showToast({ title: '已登录，但页面打开失败，请重试', icon: 'none' })
      })
    })
  },

  openPrivacy() {
    const fail = () => wx.showToast({ title: '暂时无法打开隐私保护指引，请稍后重试', icon: 'none' })
    if (wx.openPrivacyContract) wx.openPrivacyContract({ fail })
    else fail()
  },

  forgotPassword() {
    if (this.data.loading) return
    const phone = this.data.phone
    wx.navigateTo({
      url: '/pages/password-reset/password-reset',
      success: ({ eventChannel }) => eventChannel.emit('prefill', { phone }),
      fail: () => wx.showToast({ title: '暂时无法打开重设密码页面', icon: 'none' })
    })
  }
})
