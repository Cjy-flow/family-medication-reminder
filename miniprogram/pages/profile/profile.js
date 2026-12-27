const api = require('../../utils/api')
const fmt = require('../../utils/format')
const { deviceId } = require('../../utils/wechat-identity')
const app = getApp()

const REAL_NAME_TEXT = {
  UNVERIFIED: '未认证',
  PENDING: '认证中',
  VERIFIED: '已认证',
  FAILED: '认证失败'
}

Page({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  onFloatLayout: require('../../utils/ai-float').onFloatLayout,
  data: {
    // 用空对象而不是 null：某些基础库对 {{user.xxx}} 取 null 属性会中断整棵渲染树
    user: {},
    initial: '我',
    roleText: '',
    accountLine: '',
    realNameText: '未认证',
    wechatBound: false,
    wechatStatusReady: false,
    wechatBusy: false,
    showWechatVerify: false,
    wechatSms: '',
    wechatSmsLeft: 0,
    wechatError: '',
    wechatDemo: false,
    // 解绑微信：二次确认 + 短信验证码，字段与绑定分开避免串码
    showUnbindVerify: false,
    unbindSms: '',
    unbindSmsLeft: 0,
    unbindError: '',
    unbindDemo: false,
    profileName: '尚未创建档案',
    profileCount: 0,
    familyCount: 0,
    unreadCount: 0,
    loading: true,
    loadError: false,
    showPassword: false,
    showAccount: false,
    accountBusy: false,
    // 昵称展示在「我的」与家庭关系里；用户名是登录/添加家人用的标识。
    // 两者都由 PUT /me/profile 提交，打开弹层时用当前值填充。
    account: {
      displayName: '',
      username: ''
    },
    accountNameTip: '',
    // change：已有密码，验旧密码后改；set：手机号账号还没有密码，先验短信验证码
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
    if (app.globalData.user) this.applyUser(app.globalData.user)
    this.syncTabBar()
  },

  onReady() {
    this.syncTabBar()
  },

  onShow() {
    if (!app.requireSession()) return
    if (require('../../utils/ai-media').returning(this)) return
    this.syncTabBar()
    this.load()
  },

  syncTabBar() {
    if (typeof this.getTabBar !== 'function' || !this.getTabBar()) return
    const tab = this.getTabBar()
    // 从 AI 页的弹层状态切回来时，保证底部标签栏重新出现
    tab.setData({ selected: 3, hidden: !!(this.data.user.mustChangePassword || this.data.showPassword || this.data.showAccount || this.data.showWechatVerify || this.data.showUnbindVerify) })
    if (typeof tab.syncSelected === 'function') tab.syncSelected()
  },

  onHide() {
    if (this.data.user.mustChangePassword) return
    // 切走前恢复导航，避免弹层期间离开导致底部栏一直不出现
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      this.getTabBar().setData({ hidden: false })
    }
  },

  applyUser(user) {
    const roleText = (user.roles || []).includes('ADMIN') ? '管理员' : '普通用户'
    const account = user.phoneMasked || '@' + (user.username || '—')
    const patch = {
      user,
      initial: String(user.displayName || '我').slice(0, 1),
      roleText,
      accountLine: account + ' · ' + roleText,
      realNameText: REAL_NAME_TEXT[user.realNameStatus] || '未认证',
      wechatBound: !!user.wechatBound,
      wechatStatusReady: typeof user.wechatBound === 'boolean'
    }
    if (user.mustChangePassword) {
      Object.assign(patch, { pwdMode: 'change', showAccount: false, showPassword: false })
    }
    this.setData(patch)
  },

  async load() {
    try {
      // 临时密码期间只读取账号，避免受限业务请求的 403 覆盖已经加载的昵称和改密入口。
      const user = await api.getMe()
      app.globalData.user = user
      this.applyUser(user)
      this.syncTabBar()
      if (user.mustChangePassword) {
        this.setData({ loading: false, loadError: false })
        return
      }
      const [profiles, relations, notices] = await Promise.all([
        api.listProfiles(), api.listFamilyRelations(), api.getNotifications().catch(() => null)
      ])
      const list = Array.isArray(profiles) ? profiles : []
      const current = list.find((p) => p.id === user.currentProfileId && p.isOwner)
      this.setData({
        profileId: current ? current.id : '',
        profileRole: current && current.relationLabel,
        profileName: current ? current.displayName : '尚未创建档案',
        profileCount: list.length,
        familyCount: (Array.isArray(relations) ? relations : []).filter((r) => r.status === 'ACTIVE').length,
        unreadCount: notices && typeof notices.unreadCount === 'number' ? notices.unreadCount : 0,
        loading: false,
        loadError: false
      })
      app.globalData.profileId = current ? current.id : ''
    } catch (err) {
      console.error('[我的] 资料加载失败', err)
      this.setData({ loading: false, loadError: true })
    }
  },

  retry() {
    this.setData({ loading: true, loadError: false })
    this.load()
  },

  goProfiles() {
    wx.navigateTo({ url: '/pages/profiles/profiles' })
  },

  goFamily() {
    wx.navigateTo({ url: '/pages/family/family' })
  },

  goRecords() {
    wx.navigateTo({ url: '/pages/records/records' })
  },

  goNotifications() {
    wx.navigateTo({ url: '/pages/notifications/notifications' })
  },

  goReminderSettings() {
    wx.navigateTo({ url: '/pages/reminder-settings/reminder-settings' })
  },

  about() {
    wx.showModal({
      title: '关于系统',
      content: '基于 Spring Boot 的家庭用药智能问答提醒系统（毕业设计原型）。\n\n小程序是用户与家属的客户端；Web 端仅提供管理员后台。所有演示数据均为虚构，系统不提供诊断、处方或剂量建议。',
      showCancel: false
    })
  },

  /* ---------------- 编辑个人资料：昵称 + 登录用户名 ---------------- */

  /**
   * 打开资料编辑弹层。
   *
   * 手机号注册时后端生成的昵称是「家庭用户 + 尾号」、用户名是 uXXXX 随机串，
   * 用户看到的「家庭用户0001」就是昵称，所以两者都放在这里改。
   */
  openAccount() {
    if (this.data.user.mustChangePassword || this.data.busy || this.data.accountBusy) return
    const user = this.data.user || {}
    this.setData({
      showAccount: true,
      showPassword: false,
      account: {
        displayName: user.displayName || '',
        username: user.username || ''
      },
      accountNameTip: '用于添加家人，不能与他人重复。修改后当前登录状态不受影响。'
    })
    this.setTabBarHidden(true)
  },

  closeAccount() {
    if (this.data.accountBusy) return
    this.setData({ showAccount: false })
    this.setTabBarHidden(false)
  },

  onAccountInput(e) {
    const key = e.currentTarget.dataset.key
    this.setData({ ['account.' + key]: e.detail.value })
  },

  submitAccount() {
    if (this.data.accountBusy) return
    const form = this.data.account || {}
    const displayName = String(form.displayName || '').trim()
    const username = String(form.username || '').trim()

    if (!displayName) {
      wx.showToast({ title: '请填写昵称', icon: 'none' })
      return
    }
    if (displayName.length > 100) {
      wx.showToast({ title: '昵称最多 100 个字符', icon: 'none' })
      return
    }
    // 与后端 UpdateProfileRequest 的 @Pattern 保持一致：改用户名不能绕过注册时的格式约束
    if (!/^[A-Za-z0-9_]{4,64}$/.test(username)) {
      wx.showToast({ title: '用户名须为4-64位字母、数字或下划线', icon: 'none' })
      return
    }

    this.setData({ accountBusy: true })
    api.updateMe({ displayName: displayName, username: username })
      .then((me) => {
        const user = Object.assign({}, this.data.user, me || {})
        this.setData({
          user,
          initial: String(user.displayName || '我').slice(0, 1),
          accountBusy: false,
          showAccount: false
        })
        this.setTabBarHidden(false)
        app.globalData.user = user
        wx.showToast({ title: '资料已更新', icon: 'success' })
        this.load()
      })
      .catch(() => this.setData({ accountBusy: false }))
  },

  /** 自定义 tabBar 浮在页面之上，弹层期间先收起，关闭后放回 */
  setTabBarHidden(hidden) {
    if (typeof this.getTabBar !== 'function') return
    const tab = this.getTabBar()
    if (tab) tab.setData({ hidden: hidden || !!this.data.user.mustChangePassword })
  },

  openPassword() {
    const user = this.data.user || {}
    if (user.mustChangePassword) return
    // 有没有密码决定这是「改密」还是「首次设密」：手机号开户的账号库里只有随机占位哈希，
    // 直接走修改密码必然失败，所以据 hasPassword 分流。
    this.setData({
      showPassword: true,
      showAccount: false,
      pwdMode: user.hasPassword ? 'change' : 'set',
      smsCode: '',
      demoCode: '',
      pwd: { currentPassword: '', newPassword: '', confirmPassword: '' }
    })
    this.setTabBarHidden(true)
  },

  closePassword() {
    if (this.data.busy) return
    this.clearSmsTimer()
    this.setData({ showPassword: false })
    this.setTabBarHidden(false)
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
      .catch(() => this.setData({ smsSending: false }))
  },

  startSmsTimer() {
    this.clearSmsTimer()
    this.smsTimer = setInterval(() => {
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

  onUnload() {
    this.unloaded = true
    clearInterval(this.wechatTimer)
    clearInterval(this.unbindTimer)
    this.clearSmsTimer()
  },

  submitPassword() {
    if (this.data.busy) return
    const pwd = this.data.pwd
    const required = this.data.user.mustChangePassword
    const isSet = !required && this.data.pwdMode === 'set'

    if (isSet && !/^\d{6}$/.test(this.data.smsCode)) {
      wx.showToast({ title: '请输入 6 位验证码', icon: 'none' })
      return
    }
    if (!isSet && !pwd.currentPassword) {
      wx.showToast({ title: required ? '请输入管理员提供的临时密码' : '请输入当前密码', icon: 'none' })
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
        this.clearSmsTimer()
        this.setData({
          busy: false, showPassword: false, pwdMode: 'change',
          pwd: { currentPassword: '', newPassword: '', confirmPassword: '' }
        })
        this.setTabBarHidden(false)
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
      .catch(() => this.setData({ busy: false }))
  },

  goRealName() {
    wx.navigateTo({ url: '/pages/real-name/real-name' })
  },

  manageWechat() {
    if (this.data.wechatBusy || this.wechatConfirming || this.data.showWechatVerify || this.data.showUnbindVerify) return
    if (!this.data.wechatStatusReady) {
      this.refreshWechatStatus().catch(error => wx.showToast({ title: this.wechatMessage(error), icon: 'none' }))
      return
    }
    // 已绑定：进入解绑流程（二次确认 + 短信验证码）；未绑定：走原有绑定流程
    if (this.data.wechatBound) {
      this.wechatConfirming = true
      wx.showModal({
        title: '解除微信绑定',
        content: '解绑后当前微信不再关联本账号，微信登录将无法进入。仍可用手机号验证码或密码登录，档案与提醒不变。解绑需验证绑定手机号。',
        cancelText: '取消',
        confirmText: '继续解绑',
        confirmColor: '#d64450',
        success: result => { if (result.confirm) this.openUnbindVerify() },
        complete: () => { this.wechatConfirming = false }
      })
      return
    }

    this.wechatConfirming = true
    wx.showModal({
      title: '绑定当前微信',
      content: '绑定后，可使用当前微信登录本账号，原有档案和提醒不变',
      cancelText: '取消',
      confirmText: '确认绑定',
      success: result => { if (result.confirm) this.submitWechat(false) },
      complete: () => { this.wechatConfirming = false }
    })
  },

  async refreshWechatStatus() {
    const session = app.getSession()
    const user = await api.getMe({ silent: true, keepPageOnUnauthorized: true })
    if (!this.unloaded && session && app.getSession() === session && typeof user.wechatBound === 'boolean') {
      app.globalData.user = user
      this.applyUser(user)
    }
  },

  wechatMessage(error) {
    if (error && (error.code === 'UNAUTHORIZED' || error.message === '登录已过期')) {
      return '登录已过期，请重新登录后再操作'
    }
    if (error && (error.code === 'WECHAT_CODE_INVALID' || error.code === 'WECHAT_CODE_USED')) {
      return '微信授权已失效，请重试'
    }
    if (error && error.code === 'WECHAT_NOT_BOUND') {
      return '当前账号未绑定微信，无需解绑'
    }
    if (error && error.code === 'PHONE_REQUIRED_BEFORE_UNBIND') {
      return '请先绑定手机号，再解绑微信'
    }
    if (error && error.code === 'WECHAT_UNBIND_CONFLICT') {
      return '绑定状态已变化，请刷新后重试'
    }
    return error && (error.status || error.code) ? error.message : '网络请求失败，请重试'
  },

  async submitWechat(withSms) {
    if (this.wechatPending || this.unloaded) return
    const smsCode = withSms ? this.data.wechatSms.trim() : undefined
    if (withSms && !/^[0-9]{6}$/.test(smsCode)) {
      this.setData({ wechatError: '请输入 6 位短信验证码' })
      return
    }
    const session = app.getSession()
    if (!session) {
      this.showWechatError('登录已过期，请重新登录后再绑定')
      return
    }
    this.wechatPending = true
    this.setData({ wechatBusy: true, wechatError: '' })
    try {
      const code = await new Promise((resolve, reject) => wx.login({
        success: result => result.code ? resolve(result.code) : reject(new Error('微信授权未成功')),
        fail: () => reject(new Error('微信授权未成功'))
      })).catch(() => { throw Object.assign(new Error('微信授权未成功，请重试'), { code: 'WX_LOGIN_FAILED' }) })
      if (this.unloaded) return
      if (app.getSession() !== session) throw new Error('登录已过期')
      const payload = { code, deviceId: deviceId() }
      if (withSms) payload.smsCode = smsCode
      const result = await api.linkCurrentWechat(payload)
      if (this.unloaded) return
      if (app.getSession() !== session) throw new Error('登录已过期')
      if (!result || result.bound !== true) throw new Error('Invalid wechat binding response')

      // 绑定接口已确认成功，随后用 /me 同步最新账号快照。
      this.applyUser({ ...this.data.user, wechatBound: true })
      if (app.globalData.user) app.globalData.user = { ...app.globalData.user, wechatBound: true }
      this.resetWechatSheet()
      wx.showToast({ title: '微信已绑定', icon: 'success' })
      await this.refreshWechatStatus().catch(() => {})
    } catch (error) {
      if (this.unloaded) return
      if (error.code === 'WECHAT_PHONE_VERIFICATION_REQUIRED' && app.getSession() === session) {
        this.setData({ showWechatVerify: true, wechatSms: '', wechatError: '' })
        this.syncTabBar()
      } else {
        this.showWechatError(this.wechatMessage(error))
      }
    } finally {
      this.wechatPending = false
      if (!this.unloaded) this.setData({ wechatBusy: false })
    }
  },

  submitWechatCode() {
    this.submitWechat(true)
  },

  showWechatError(message) {
    if (this.data.showWechatVerify) this.setData({ wechatError: message })
    else wx.showModal({ title: '微信绑定未完成', content: message, showCancel: false, confirmText: '知道了' })
  },

  onWechatSmsInput(e) {
    const raw = e.detail.value
    const value = raw.replace(/[^0-9]/g, '').slice(0, 6)
    this.setData({ wechatSms: value, wechatError: '', wechatDemo: false })
    if (value !== raw) return value
  },

  async sendWechatCode() {
    if (this.wechatPending || !this.data.showWechatVerify || this.data.wechatSmsLeft > 0) return
    this.wechatPending = true
    this.setData({ wechatBusy: true, wechatError: '', wechatDemo: false, wechatSms: '' })
    try {
      const response = await api.sendWechatAccountCode()
      if (this.unloaded) return
      if (!response || !Number.isFinite(response.cooldownSeconds)) throw new Error('Invalid SMS response')
      const demo = response.demo && /^[0-9]{6}$/.test(response.demoCode)
      this.setData({ wechatSms: demo ? response.demoCode : '', wechatDemo: !!demo })
      this.startWechatTimer(response.cooldownSeconds)
      if (!demo) wx.showToast({ title: '验证码已发送', icon: 'none' })
    } catch (error) {
      if (!this.unloaded) this.showWechatError(this.wechatMessage(error))
    } finally {
      this.wechatPending = false
      if (!this.unloaded) this.setData({ wechatBusy: false })
    }
  },

  startWechatTimer(seconds) {
    clearInterval(this.wechatTimer)
    const end = Date.now() + seconds * 1000
    const tick = () => {
      const left = Math.max(0, Math.ceil((end - Date.now()) / 1000))
      this.setData({ wechatSmsLeft: left })
      if (!left) clearInterval(this.wechatTimer)
    }
    tick()
    if (this.data.wechatSmsLeft) this.wechatTimer = setInterval(tick, 1000)
  },

  closeWechatVerify() {
    if (!this.wechatPending) this.resetWechatSheet()
  },

  resetWechatSheet() {
    this.setData({ showWechatVerify: false, wechatSms: '', wechatError: '', wechatDemo: false })
    this.syncTabBar()
  },

  /* ---------------- 解绑微信：二次确认 + 短信验证码 ---------------- */

  /** 打开解绑验证弹层，并立即发送验证码（与绑定邮件确认同样的即时反馈） */
  openUnbindVerify() {
    if (this.unloaded) return
    this.setData({ showUnbindVerify: true, unbindSms: '', unbindError: '', unbindDemo: false })
    this.syncTabBar()
    this.sendUnbindCode()
  },

  closeUnbindVerify() {
    if (this.unbindPending) return
    this.resetUnbindSheet()
  },

  resetUnbindSheet() {
    clearInterval(this.unbindTimer)
    this.setData({ showUnbindVerify: false, unbindSms: '', unbindSmsLeft: 0, unbindError: '', unbindDemo: false })
    this.syncTabBar()
  },

  async sendUnbindCode() {
    if (this.unbindPending || this.data.unbindSmsLeft > 0) return
    const session = app.getSession()
    if (!session) {
      this.setUnbindError('登录已过期，请重新登录后再解绑')
      return
    }
    this.unbindPending = true
    this.setData({ unbindBusy: true, unbindError: '', unbindDemo: false, unbindSms: '' })
    try {
      const res = await api.sendWechatUnbindCode()
      if (this.unloaded || app.getSession() !== session) return
      if (!res || !Number.isFinite(res.cooldownSeconds)) throw new Error('Invalid SMS response')
      const demo = res.demo && /^[0-9]{6}$/.test(res.demoCode)
      this.setData({ unbindSms: demo ? res.demoCode : '', unbindDemo: !!demo })
      this.startUnbindTimer(res.cooldownSeconds)
      if (!demo) wx.showToast({ title: '验证码已发送', icon: 'none' })
    } catch (error) {
      if (!this.unloaded) this.setUnbindError(this.wechatMessage(error))
    } finally {
      this.unbindPending = false
      if (!this.unloaded) this.setData({ unbindBusy: false })
    }
  },

  startUnbindTimer(seconds) {
    clearInterval(this.unbindTimer)
    const end = Date.now() + seconds * 1000
    const tick = () => {
      const left = Math.max(0, Math.ceil((end - Date.now()) / 1000))
      if (this.unloaded) { clearInterval(this.unbindTimer); return }
      this.setData({ unbindSmsLeft: left })
      if (!left) clearInterval(this.unbindTimer)
    }
    tick()
    if (this.data.unbindSmsLeft) this.unbindTimer = setInterval(tick, 1000)
  },

  onUnbindSmsInput(e) {
    const raw = e.detail.value
    const value = raw.replace(/[^0-9]/g, '').slice(0, 6)
    this.setData({ unbindSms: value, unbindError: '', unbindDemo: false })
    if (value !== raw) return value
  },

  setUnbindError(message) {
    if (this.data.showUnbindVerify) this.setData({ unbindError: message })
    else wx.showModal({ title: '解除微信绑定失败', content: message, showCancel: false, confirmText: '知道了' })
  },

  async submitUnbind() {
    if (this.unbindPending || this.unloaded) return
    const smsCode = String(this.data.unbindSms || '').trim()
    if (!/^[0-9]{6}$/.test(smsCode)) {
      this.setUnbindError('请输入 6 位短信验证码')
      return
    }
    const session = app.getSession()
    if (!session) {
      this.setUnbindError('登录已过期，请重新登录后再解绑')
      return
    }
    this.unbindPending = true
    this.setData({ unbindBusy: true, unbindError: '' })
    try {
      await api.unbindWechat({ smsCode })
      if (this.unloaded) return
      if (app.getSession() !== session) throw new Error('登录已过期')

      // 解绑成功：立即同步页面与全局快照，再拉取权威状态复核
      this.applyUser({ ...this.data.user, wechatBound: false })
      if (app.globalData.user) app.globalData.user = { ...app.globalData.user, wechatBound: false }
      this.resetUnbindSheet()
      wx.showToast({ title: '微信已解绑', icon: 'success' })
      await this.refreshWechatStatus().catch(() => {})
    } catch (error) {
      if (this.unloaded) return
      this.setUnbindError(this.wechatMessage(error))
      // 未绑定/状态冲突时刷新权威状态，避免页面停留在「已绑定」的旧快照
      if (error && (error.code === 'WECHAT_NOT_BOUND' || error.code === 'WECHAT_UNBIND_CONFLICT')) {
        await this.refreshWechatStatus().catch(() => {})
      }
    } finally {
      this.unbindPending = false
      if (!this.unloaded) this.setData({ unbindBusy: false })
    }
  },

  logout() {
    wx.showModal({
      title: '退出登录',
      content: '退出后将清除本机的登录状态与缓存，需要重新登录才能继续使用。',
      success: (res) => {
        if (!res.confirm) return
        // md 要求的做法：clearStorageSync 清空本地缓存，再 reLaunch 回登录页
        app.logout()
      }
    })
  }
})
