const api = require('../../utils/api')
const app = getApp()

const REMEMBER_KEY = 'rememberedUsername'

Page({
  data: {
    username: '',
    password: '',
    remember: true,
    showPassword: false,
    focusField: '',
    topInset: 72,
    loading: false,
    accounts: [
      { username: 'demo', password: 'demo1234', label: '普通用户' },
      { username: 'guardian', password: 'guardian1234', label: '家属' }
    ],
    showRegister: false,
    registerForm: {
      username: '',
      password: '',
      displayName: ''
    }
  },

  onLoad() {
    // 自定义导航栏：按状态栏高度让出顶部空间，避免卡片钻进状态栏/胶囊按钮
    const info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync()
    this.setData({ topInset: (info.statusBarHeight || 20) + 24 })
    if (wx.getStorageSync('token')) {
      wx.switchTab({ url: '/pages/home/home' })
      return
    }
    const saved = wx.getStorageSync(REMEMBER_KEY)
    if (saved) {
      this.setData({ username: saved, password: '', remember: true })
    } else {
      // 本系统为演示环境，默认填好一组可用账号，方便直接体验
      this.setData({ username: 'demo', password: 'demo1234' })
    }
  },

  onInput(e) {
    this.setData({ [e.currentTarget.dataset.field]: e.detail.value })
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
    if (!remember) wx.removeStorageSync(REMEMBER_KEY)
  },

  fill(e) {
    const item = e.currentTarget.dataset.item
    this.setData({ username: item.username, password: item.password })
  },

  submit() {
    const { password, loading, remember } = this.data
    const username = (this.data.username || '').trim()
    if (loading) return
    if (!username || !password) {
      wx.showToast({ title: '请输入账号和密码', icon: 'none' })
      return
    }
    if (remember) {
      wx.setStorageSync(REMEMBER_KEY, username)
    } else {
      wx.removeStorageSync(REMEMBER_KEY)
    }
    this.setData({ loading: true })
    api
      .login({ username, password })
      .then((res) => {
        const user = {
          id: res.userId,
          username: res.username,
          displayName: res.displayName,
          roles: res.roles || [],
          currentProfileId: res.currentProfileId || '',
          avatar: res.avatar || '',
          mustChangePassword: res.mustChangePassword
        }
        app.setSession(res.accessToken, user)
        if (res.mustChangePassword) {
          wx.showModal({
            title: '需要修改密码',
            content: '当前为管理员重置的临时密码，请进入「我的 → 修改密码」设置新密码后再使用。',
            confirmText: '去修改',
            showCancel: false,
            success: () => wx.switchTab({ url: '/pages/profile/profile' })
          })
          return
        }
        wx.switchTab({ url: '/pages/home/home' })
      })
      .catch(() => {})
      .then(() => this.setData({ loading: false }))
  },

  forgotPassword() {
    wx.showModal({
      title: '忘记密码',
      content: '请让家庭管理员在 Web 后台重置密码，重置后使用初始密码登录，并尽快在「我的 → 修改密码」更换。',
      showCancel: false,
      confirmText: '知道了'
    })
  },

  openRegister() {
    this.setData({
      showRegister: true,
      registerForm: { username: '', password: '', displayName: '' }
    })
  },

  closeRegister() {
    this.setData({ showRegister: false })
  },

  onRegisterInput(e) {
    const key = e.currentTarget.dataset.key
    this.setData({ ['registerForm.' + key]: e.detail.value })
  },

  submitRegister() {
    const form = this.data.registerForm
    const username = (form.username || '').trim()
    const displayName = (form.displayName || '').trim()
    if (!/^[A-Za-z0-9_]{4,64}$/.test(username)) {
      wx.showToast({ title: '用户名 4-64 位字母或数字', icon: 'none' })
      return
    }
    if (!form.password || form.password.length < 8) {
      wx.showToast({ title: '密码至少 8 位', icon: 'none' })
      return
    }
    if (!displayName) {
      wx.showToast({ title: '请填写称呼', icon: 'none' })
      return
    }
    this.setData({ loading: true })
    api.register({ username, password: form.password, displayName })
      .then((res) => {
        const user = {
          id: res.userId,
          username: res.username,
          displayName: res.displayName,
          roles: res.roles || [],
          currentProfileId: res.currentProfileId || '',
          avatar: res.avatar || ''
        }
        app.setSession(res.accessToken, user)
        if (this.data.remember) wx.setStorageSync(REMEMBER_KEY, username)
        this.setData({ loading: false, showRegister: false })
        wx.showModal({
          title: '账号已创建',
          content: '先新建一份用药档案，之后就能接收提醒与提问。',
          confirmText: '去建档',
          showCancel: false,
          success: () => wx.switchTab({ url: '/pages/home/home' })
        })
      })
      .catch(() => this.setData({ loading: false }))
  },

  openWebTip() {
    wx.showModal({
      title: '管理后台',
      content: 'Web 端只提供管理员后台：用户管理、安全告警与审计日志。普通用户与家属的功能全部在本小程序内完成。',
      showCancel: false
    })
  }
})
