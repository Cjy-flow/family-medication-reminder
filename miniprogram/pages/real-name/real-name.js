const api = require('../../utils/api')
const idcard = require('../../utils/idcard')
const app = getApp()

const STATUS_META = {
  UNVERIFIED: {
    title: '未认证',
    initial: '未',
    tone: 'gray',
    desc: '完成实名认证后，身份信息会与当前手机号账号绑定。'
  },
  PENDING: {
    title: '认证中',
    initial: '审',
    tone: 'orange',
    desc: '正在核验姓名与证件号，页面会自动刷新结果。'
  },
  VERIFIED: {
    title: '已认证',
    initial: '已',
    tone: 'green',
    desc: '身份信息已核验通过，证件号仅脱敏展示。'
  },
  FAILED: {
    title: '认证失败',
    initial: '败',
    tone: 'red',
    desc: '本次核验未通过，核对信息后可以重新提交。'
  }
}

/**
 * 演示测试数据。
 *
 * 只在后端 realNameStatus.demoMode=true 时展示；生产环境用真实核验通道，
 * 这些"按姓名约定返回不同状态"的规则不会生效。
 */
const DEMO_CASES = [
  { tag: '已认证', name: '张三', idCard: '11010519491231002X' },
  { tag: '认证中', name: '李审核', idCard: '110101200001010010' },
  { tag: '认证失败', name: '王失败', idCard: '110101199003077758' },
  { tag: '未满16周岁', name: '小明', idCard: '110101201501010011' }
]

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    loading: true,
    status: 'UNVERIFIED',
    statusTitle: STATUS_META.UNVERIFIED.title,
    statusInitial: STATUS_META.UNVERIFIED.initial,
    statusTone: STATUS_META.UNVERIFIED.tone,
    statusDesc: STATUS_META.UNVERIFIED.desc,
    realNameMasked: '',
    idCardMasked: '',
    verifiedAt: '',
    failReason: '',
    attemptsRemaining: 5,
    pendingSecondsLeft: 0,
    demoMode: false,
    demoCases: DEMO_CASES,
    form: { realName: '', idCardNo: '' },
    formError: '',
    submitting: false
  },

  onLoad() {
    if (!app.isLoggedIn()) {
      app.redirectToLogin()
      return
    }
    this.load()
  },

  onUnload() {
    this.stopPolling()
  },

  onPullDownRefresh() {
    this.load().then(() => wx.stopPullDownRefresh())
  },

  load() {
    return api.getRealName()
      .then((res) => {
        this.applyStatus(res)
        this.setData({ loading: false })
        if (res.status === 'PENDING') this.startPolling()
      })
      .catch(() => this.setData({ loading: false }))
  },

  applyStatus(res) {
    const status = res.status || 'UNVERIFIED'
    const meta = STATUS_META[status] || STATUS_META.UNVERIFIED
    this.setData({
      status,
      statusTitle: meta.title,
      statusInitial: meta.initial,
      statusTone: meta.tone,
      statusDesc: meta.desc,
      realNameMasked: res.realNameMasked || '',
      idCardMasked: res.idCardMasked || '',
      verifiedAt: res.verifiedAt || '',
      failReason: res.failReason || '',
      attemptsRemaining: typeof res.attemptsRemaining === 'number' ? res.attemptsRemaining : 5,
      pendingSecondsLeft: res.pendingSecondsLeft || 0,
      demoMode: !!res.demoMode
    })
  },

  /* ------------------------------ 认证中自动轮询 ------------------------------ */

  startPolling() {
    this.stopPolling()
    let times = 0
    this.pollTimer = setInterval(() => {
      times += 1
      if (times > 10) {
        this.stopPolling()
        return
      }
      api.getRealName(true)
        .then((res) => {
          this.applyStatus(res)
          if (res.status !== 'PENDING') {
            this.stopPolling()
            if (res.status === 'VERIFIED') {
              wx.showToast({ title: '实名认证已通过', icon: 'success' })
            }
          }
        })
        .catch(() => {})
    }, 1000)
  },

  stopPolling() {
    if (this.pollTimer) {
      clearInterval(this.pollTimer)
      this.pollTimer = null
    }
  },

  /* --------------------------------- 表单 --------------------------------- */

  onInput(e) {
    const key = e.currentTarget.dataset.key
    this.setData({ ['form.' + key]: e.detail.value, formError: '' })
  },

  fillDemo(e) {
    const item = e.currentTarget.dataset.item
    this.setData({
      form: { realName: item.name, idCardNo: item.idCard },
      formError: ''
    })
    wx.showToast({ title: '已填入：' + item.tag, icon: 'none' })
  },

  submit() {
    if (this.data.submitting) return
    const realName = String(this.data.form.realName || '').trim()
    const idCardNo = String(this.data.form.idCardNo || '').trim()

    if (realName.length < 2) {
      this.setData({ formError: '请填写真实姓名' })
      return
    }
    const check = idcard.validate(idCardNo)
    if (!check.valid) {
      this.setData({ formError: check.reason })
      return
    }
    if (check.age < 16) {
      this.setData({ formError: '未满 16 周岁，暂不能完成实名认证' })
      return
    }

    this.setData({ submitting: true, formError: '' })
    api.submitRealName({ realName, idCardNo: check.normalized })
      .then((res) => {
        this.applyStatus(res)
        if (res.status === 'PENDING') {
          wx.showToast({ title: '已提交，正在核验', icon: 'none' })
          this.startPolling()
        } else if (res.status === 'VERIFIED') {
          wx.showToast({ title: '实名认证已通过', icon: 'success' })
        } else if (res.status === 'FAILED') {
          wx.showToast({ title: '认证未通过，可重新提交', icon: 'none' })
        }
      })
      .catch((err) => {
        this.setData({ formError: (err && err.message) || '提交失败，请稍后重试' })
      })
      .then(() => this.setData({ submitting: false }))
  },

  retry() {
    this.setData({ form: { realName: '', idCardNo: '' }, formError: '' })
  },

  goHome() {
    wx.switchTab({ url: '/pages/home/home' })
  },

  openPrivacy() {
    wx.showModal({
      title: '信息如何使用',
      content: '姓名与身份证号只用于身份核验：传输走当前后端地址，入库前用 AES-256-GCM 加密，页面与接口只返回脱敏值（如 陈**、4****1234），日志不记录完整证件号。演示环境的核验由本地 Mock 完成，不会把信息发送给外部核验服务；库内仍按加密字段保存。',
      showCancel: false,
      confirmText: '知道了'
    })
  }
})
