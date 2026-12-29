const careMode = require('./utils/care-mode')
const LOGIN_PATH = 'pages/login/login'
const PASSWORD_RESET_PATH = 'pages/password-reset/password-reset'
const BACKGROUND_LOCK_MS = 5 * 60 * 1000
const SESSION_KEY = 'medremind.session.v1'
const LEGACY_SESSION_KEYS = ['token', 'tokenExpiresAt', 'user', 'activeReminder', 'reminderPrefs', 'lastPhone']

App({
  careMode,
  globalData: {
    user: null,
    profileId: ''
  },

  onLaunch() {
    LEGACY_SESSION_KEYS.forEach((key) => wx.removeStorageSync(key))
    this.restoreSession()
  },

  restoreSession() {
    let saved
    try {
      saved = wx.getStorageSync(SESSION_KEY)
    } catch (error) {
      // 本次启动没有可恢复的凭证。
    }
    const now = Date.now()
    if (!saved || typeof saved.token !== 'string' || !saved.token ||
        !Number.isFinite(saved.expiresAt) || saved.expiresAt <= now ||
        !saved.user || typeof saved.user.id !== 'string' || !saved.user.id ||
        (saved.backgroundAt && now - saved.backgroundAt >= BACKGROUND_LOCK_MS)) {
      this.clearSession()
      return
    }

    this.session = { token: saved.token, expiresAt: saved.expiresAt }
    this.globalData.user = saved.user
    careMode.bind(saved.user.id)
    this.globalData.profileId = saved.user.currentProfileId || ''
    this.backgroundAt = saved.backgroundAt || null
  },

  persistSession() {
    const session = this.getSession()
    const user = this.globalData.user
    if (!session || !session.expiresAt || !user || !user.id) return
    try {
      wx.setStorageSync(SESSION_KEY, {
        token: session.token,
        expiresAt: session.expiresAt,
        backgroundAt: this.backgroundAt || null,
        user: {
          id: user.id,
          currentProfileId: this.globalData.profileId || '',
          mustChangePassword: !!user.mustChangePassword
        }
      })
    } catch (error) {
      // 存储不可用时，当前页面仍可继续使用内存中的会话。
    }
  },

  onShow(options) {
    const backgroundAt = this.backgroundAt
    this.backgroundAt = null
    if (backgroundAt != null && Date.now() - backgroundAt >= BACKGROUND_LOCK_MS) {
      this.clearSession()
    } else if (backgroundAt != null) {
      this.persistSession()
    }
    const pages = getCurrentPages()
    const current = pages.length ? pages[pages.length - 1].route : options && options.path
    if (current && current !== LOGIN_PATH && current !== PASSWORD_RESET_PATH && !this.isLoggedIn()) this.redirectToLogin(true, options)
  },

  onHide() {
    require('./utils/speech-focus').stop()
    this.backgroundAt = Date.now()
    this.persistSession()
  },

  getSession() {
    const session = this.session
    if (!session || !session.token) return null
    if (session.expiresAt && session.expiresAt <= Date.now()) {
      this.clearSession()
      return null
    }
    return session
  },

  isLoggedIn() {
    return !!this.getSession()
  },

  requireSession() {
    const session = this.getSession()
    if (!session) this.redirectToLogin()
    return session
  },

  setSession(token, user, expiresIn) {
    this.clearSession()
    const duration = Number(expiresIn)
    this.session = { token, expiresAt: Number.isFinite(duration) && duration > 0 ? Date.now() + duration * 1000 : 0 }
    this.globalData.user = user
    careMode.bind(user.id)
    this.globalData.profileId = user.currentProfileId || ''
    this.persistSession()
  },

  clearSession() {
    this.session = null
    this.backgroundAt = null
    try {
      wx.removeStorageSync(SESSION_KEY)
    } catch (error) {
      // 本次运行的会话已清除。
    }
    this.globalData.user = null
    careMode.bind('')
    this.globalData.reminderProfileId = ''
    this.globalData.planPublication = null
    this.globalData.profileId = ''
    this.globalData.activeReminder = null
    this.globalData.carePlanTarget = ''
    this.globalData.aiEntryMode = ''
    this.globalData.pendingDraftId = ''
  },

  redirectToLogin(remember = true, launch) {
    this.clearSession()
    const pages = getCurrentPages()
    if (this.loginRedirectPending || (pages.length && pages[pages.length - 1].route === LOGIN_PATH)) return
    const page = pages[pages.length - 1]
    const route = page ? page.route : launch && launch.path
    const params = (page ? page.options : launch && launch.query) || {}
    this.loginTarget = ''
    if (remember && route && /^pages\/[a-zA-Z0-9_/-]+$/.test(route) && route !== LOGIN_PATH) {
      const query = Object.keys(params).map(k => encodeURIComponent(k) + '=' + encodeURIComponent(params[k])).join('&')
      this.loginTarget = '/' + route + (query ? '?' + query : '')
    }
    this.loginRedirectPending = true
    wx.reLaunch({
      url: '/' + LOGIN_PATH,
      complete: () => { this.loginRedirectPending = false }
    })
  },

  /**
   * 退出登录。
   */
  logout() {
    // deviceId 是"这台设备"的匿名标识，baseUrl 是本机网络配置：两者都不是用户数据。
    // 演示版已隐藏微信登录入口，但保留 deviceId 给历史微信身份识别使用，也不清掉手工配置的后端地址。
    const keep = {
      deviceId: wx.getStorageSync('deviceId'),
      baseUrl: wx.getStorageSync('baseUrl'),
      rememberedPhone: wx.getStorageSync('rememberedPhone')
    }
    try {
      const prefs = careMode.preferences()
      if (Object.keys(prefs).length) keep[careMode.KEY] = prefs
    } catch (_) { /* 不因读取偏好失败而阻止退出 */ }
    wx.clearStorageSync()
    Object.keys(keep).forEach((key) => {
      if (keep[key]) wx.setStorageSync(key, keep[key])
    })
    this.redirectToLogin(false)
  }
})
