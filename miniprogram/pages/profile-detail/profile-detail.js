const api = require('../../utils/api')
const app = getApp()

const PROFILE_TYPE_LABELS = { SELF: '本人型', DEPENDENT: '被照护型', MIXED: '混合型' }

const pad = (n) => (n < 10 ? '0' + n : '' + n)

const today = () => {
  const d = new Date()
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

const ageOf = (birthDate) => {
  if (!birthDate) return ''
  const birth = new Date(String(birthDate).slice(0, 10).replace(/-/g, '/'))
  if (isNaN(birth.getTime())) return ''
  const now = new Date()
  let age = now.getFullYear() - birth.getFullYear()
  const monthDiff = now.getMonth() - birth.getMonth()
  if (monthDiff < 0 || (monthDiff === 0 && now.getDate() < birth.getDate())) age -= 1
  if (age < 0 || age > 150) return ''
  return age + ' 岁'
}

Page({
  data: {
    loading: true,
    missing: false,
    profile: null,
    isCurrent: false,
    canEdit: false,
    can: {},
    ageText: '',
    editHint: '',
    editOpen: false,
    saving: false,
    today: today(),
    form: {
      displayName: '',
      birthDate: '',
      medicalHistory: '',
      allergyHistory: '',
      emergencyContactName: '',
      emergencyContactPhoneMasked: ''
    }
  },

  onLoad(options) {
    this.profileId = (options && options.id) || ''
    this.switching = false
  },

  onShow() {
    this.load()
  },

  /**
   * 没有 GET /medication-profiles/{id} 这个接口，列表接口本来就返回全部可见档案，
   * 因此详情从列表里取。顺带保证"能不能看到这条档案"与列表用的是同一次鉴权结果。
   */
  load() {
    if (!this.profileId) {
      this.setData({ loading: false, missing: true })
      return Promise.resolve()
    }
    this.setData({ loading: true })
    return Promise.all([api.listProfiles(), api.getMe()])
      .then(([rows, me]) => {
        const raw = (rows || []).find((p) => p.id === this.profileId)
        if (!raw) {
          this.setData({ loading: false, missing: true, profile: null })
          return
        }
        // editableFields 由服务端计算，前端只照单渲染；提交时后端会再校验一次
        const editable = raw.editableFields || []
        const can = {}
        editable.forEach((field) => { can[field] = true })
        const age = ageOf(raw.birthDate)
        const profile = Object.assign({}, raw, {
          typeText: PROFILE_TYPE_LABELS[raw.profileType] || raw.profileType || '未知类型',
          relationText: raw.relationLabel || (raw.isOwner ? '本人档案' : '被授权档案'),
          statusText: raw.status === 'ACTIVE' ? '可用' : '已归档',
          birthText: raw.birthDate || '未填写',
          medicalHistoryText: raw.medicalHistory || '未填写',
          allergyHistoryText: raw.allergyHistory || '未填写',
          contactText: raw.emergencyContactName || '未填写',
          phoneText: raw.emergencyContactPhoneMasked || '未填写',
          reasonText: raw.creationReason || '未填写'
        })
        this.setData({
          loading: false,
          missing: false,
          profile,
          isCurrent: raw.id === ((me && me.currentProfileId) || ''),
          canEdit: editable.length > 0,
          can,
          ageText: age,
          editHint: editable.length
            ? (can.displayName
              ? '修改会写入审计日志。出生日期只用于提醒时的年龄提示；病史与过敏史用于用药风险提示，不参与用量判断。'
              : (can.birthDate
                ? '当前账号只能补充出生日期；档案名称、病史、过敏史与紧急联系人仍由患者本人或监护人维护。'
                : '当前账号只能维护紧急联系人；档案名称、出生日期、病史与过敏史仍由患者本人或监护人维护。'))
            : ''
        })
      })
      .catch(() => this.setData({ loading: false }))
  },

  switchTo() {
    const profile = this.data.profile
    if (!profile || this.data.isCurrent || this.switching) return
    this.switching = true
    return api.switchProfile(profile.id)
      .then(() => {
        app.globalData.profileId = profile.id
        this.setData({ isCurrent: true })
        wx.showToast({ title: '已设为当前档案', icon: 'none' })
      })
      .catch(() => {})
      .then(() => { this.switching = false })
  },

  addReminder() {
    wx.navigateTo({ url: '/pages/reminder-create/reminder-create' })
  },

  /* ---------------- 用药入口 ---------------- */

  goReminders() {
    wx.switchTab({ url: '/pages/reminders/reminders' })
  },

  goRecords() {
    wx.navigateTo({ url: '/pages/records/records' })
  },

  /** 计划录入助手是 AI 页里的一个模式，tabBar 页不能带参数，用一次性标记交接 */
  goPlanAssistant() {
    app.globalData.aiEntryMode = 'assistant'
    wx.switchTab({ url: '/pages/ai/ai' })
  },

  /* ---------------- 编辑 ---------------- */

  openEdit() {
    const p = this.data.profile
    if (!p || !this.data.canEdit) return
    this.setData({
      editOpen: true,
      form: {
        displayName: p.displayName || '',
        birthDate: p.birthDate || '',
        medicalHistory: p.medicalHistory || '',
        allergyHistory: p.allergyHistory || '',
        emergencyContactName: p.emergencyContactName || '',
        emergencyContactPhoneMasked: p.emergencyContactPhoneMasked || ''
      }
    })
  },

  closeEdit() {
    if (this.data.saving) return
    this.setData({ editOpen: false })
  },

  onInput(e) {
    const key = e.currentTarget.dataset.key
    this.setData({ ['form.' + key]: e.detail.value })
  },

  onBirthDate(e) {
    this.setData({ 'form.birthDate': e.detail.value })
  },

  submitEdit() {
    if (this.data.saving) return
    const profile = this.data.profile
    const can = this.data.can
    const form = this.data.form
    if (!profile) return

    if (can.displayName && !(form.displayName || '').trim()) {
      wx.showToast({ title: '请填写档案名称', icon: 'none' })
      return
    }

    // 只提交有权限的字段：把无权字段塞进请求，等于让后端替前端兜底
    const payload = {}
    Object.keys(can).forEach((field) => {
      if (!can[field]) return
      const value = form[field]
      // 空值必须传空串而不是 null：后端把 null 解释为「本次不改这一项」，
      // 传 null 会让「清空病史/过敏史」变成静默失败（返回 changed=false）。
      payload[field] = typeof value === 'string' ? value.trim() : (value == null ? '' : value)
    })

    this.setData({ saving: true })
    return api.updateProfile(profile.id, payload)
      .then((result) => {
        this.setData({ saving: false, editOpen: false })
        wx.showToast({
          title: result && result.changed === false ? '内容没有变化' : '档案已更新',
          icon: result && result.changed === false ? 'none' : 'success'
        })
        this.load()
      })
      .catch(() => this.setData({ saving: false }))
  }
})
