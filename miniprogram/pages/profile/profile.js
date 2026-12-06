const api = require('../../utils/api')
const fmt = require('../../utils/format')
const { getBaseUrl } = require('../../utils/config')
const app = getApp()

Page({
  data: {
    // 用空对象而不是 null：某些基础库对 {{user.xxx}} 取 null 属性会中断整棵渲染树
    user: {},
    initial: '我',
    roleText: '',
    profileName: '尚未创建档案',
    profileCount: 0,
    familyCount: 0,
    loading: true,
    loadError: false,
    baseUrlText: '',
    showPassword: false,
    busy: false,
    pwd: {
      currentPassword: '',
      newPassword: '',
      confirmPassword: ''
    }
  },

  onLoad() {
    this.setData({ baseUrlText: getBaseUrl() })
    this.syncTabBar()
  },

  onShow() {
    if (!wx.getStorageSync('token')) {
      wx.reLaunch({ url: '/pages/login/login' })
      return
    }
    this.syncTabBar()
    this.load()
  },

  syncTabBar() {
    if (typeof this.getTabBar !== 'function' || !this.getTabBar()) return
    const tab = this.getTabBar()
    // 从 AI 页的弹层状态切回来时，保证底部标签栏重新出现
    tab.setData({ selected: 3, hidden: false })
    if (typeof tab.syncSelected === 'function') tab.syncSelected()
  },

  onHide() {
    // 切走前恢复导航，避免弹层期间离开导致底部栏一直不出现
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      this.getTabBar().setData({ hidden: false })
    }
  },

  load() {
    return Promise.all([api.getMe(), api.listProfiles(), api.listFamilyRelations()])
      .then(([me, profiles, relations]) => {
        const user = me || {}
        const list = Array.isArray(profiles) ? profiles : []
        const current = list.find((p) => p.id === user.currentProfileId) || list[0]
        const roles = user.roles || []
        this.setData({
          user,
          initial: String(user.displayName || '我').slice(0, 1),
          roleText: roles.indexOf('ADMIN') >= 0 ? '管理员' : '普通用户',
          profileName: current ? current.displayName : '尚未创建档案',
          profileCount: list.length,
          familyCount: (Array.isArray(relations) ? relations : []).filter((r) => r.status === 'ACTIVE').length,
          loading: false,
          loadError: false
        })
        app.globalData.user = user
        app.globalData.profileId = user.currentProfileId || ''
      })
      .catch((err) => {
        // 接口全挂时也要留下可见内容与重试入口，不能让页面只剩一片空白
        console.error('[我的] 资料加载失败', err)
        this.setData({ loading: false, loadError: true })
      })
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

  goPlanCode() {
    wx.navigateTo({ url: '/pages/plan-code/plan-code' })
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

  openPassword() {
    this.setData({
      showPassword: true,
      pwd: { currentPassword: '', newPassword: '', confirmPassword: '' }
    })
    // 自定义 tabBar 在小程序里始终浮在页面之上，弹层无法用 z-index 盖住它，
    // 打开弹层时先把它收起来，关闭后再放回。
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      this.getTabBar().setData({ hidden: true })
    }
  },

  closePassword() {
    if (this.data.busy) return
    this.setData({ showPassword: false })
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      this.getTabBar().setData({ hidden: false })
    }
  },

  onPwdInput(e) {
    const key = e.currentTarget.dataset.key
    this.setData({ ['pwd.' + key]: e.detail.value })
  },

  submitPassword() {
    if (this.data.busy) return
    const pwd = this.data.pwd
    if (!pwd.currentPassword || !pwd.newPassword) {
      wx.showToast({ title: '请填写完整', icon: 'none' })
      return
    }
    if (pwd.newPassword.length < 8) {
      wx.showToast({ title: '新密码至少 8 位', icon: 'none' })
      return
    }
    if (pwd.newPassword !== pwd.confirmPassword) {
      wx.showToast({ title: '两次输入不一致', icon: 'none' })
      return
    }
    this.setData({ busy: true })
    api.changePassword({
      currentPassword: pwd.currentPassword,
      newPassword: pwd.newPassword
    })
      .then(() => {
        this.setData({ busy: false, showPassword: false })
        if (typeof this.getTabBar === 'function' && this.getTabBar()) {
          this.getTabBar().setData({ hidden: false })
        }
        wx.showToast({ title: '密码已修改', icon: 'success' })
        this.load()
      })
      .catch(() => this.setData({ busy: false }))
  },

  logout() {
    wx.showModal({
      title: '退出登录',
      content: '退出后需要重新输入账号密码。',
      success: (res) => {
        if (!res.confirm) return
        app.clearSession()
        wx.reLaunch({ url: '/pages/login/login' })
      }
    })
  }
})
