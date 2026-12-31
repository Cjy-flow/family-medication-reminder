const api = require('../../utils/api')
const app = getApp()
const fmt = require('../../utils/format')
const profileRole = require('../../utils/profile-role')
const fields = require('../../utils/profile-fields')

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

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    loading: true,
    missing: false,
    profile: null,
    canEdit: false,
    canDelete: false,
    can: {},
    ageText: '',
    editHint: '',
    editOpen: false,
    saving: false,
    genderOptions: fmt.GENDER_OPTIONS,
    relationOptions: fmt.DEPENDENT_RELATION_OPTIONS,
    relationLabel: '',
    relationSheetOpen: false,
    form: {
      profileType: '',
      displayName: '',
      personName: '',
      birthYear: '', birthMonth: '', birthDay: '',
      medicalHistory: '',
      allergyHistory: '',
      emergencyContactName: '',
      emergencyContactPhoneMasked: '',
      gender: '',
      heightCm: '',
      weightKg: '',
      dependentRelation: ''
    }
  },

  onLoad(options) {
    this.profileId = (options && options.id) || ''
    this.switching = false
    // 从档案页「编辑资料 / 病史 / 过敏史」入口进来时直接展开编辑弹层，
    // 复用既有表单，不另建页面；onShow 的 load() 仍负责拉取最新数据。
    if (options && options.edit === '1') this.setData({ editOpen: true })
  },

  onShow() {
    if (require('../../utils/ai-media').returning(this)) return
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
        const role = profileRole.describe(raw, me)
        const profile = Object.assign({}, raw, {
          shortId: raw.id.slice(-6),
          typeText: role.typeLabel,
          roleKey: role.key,
          canViewReminders: profileRole.canView(raw, me),
          canAddPlan: profileRole.canAdd(raw, me),
          roleBadge: role.badge,
          roleDetail: role.detail,
          relationText: raw.relationLabel || role.badge,
          statusText: raw.status === 'ACTIVE' ? '可用' : '已归档',
          personNameText: raw.personName || '未填写',
          birthText: raw.birthDate || '未填写',
          genderText: fmt.GENDER_LABELS[raw.gender] || '未填写',
          heightText: raw.heightCm == null ? '未填写' : Number(raw.heightCm).toFixed(2) + ' cm',
          weightText: raw.weightKg == null ? '未填写' : Number(raw.weightKg).toFixed(2) + ' kg',
          // 注意：relationText 保留"本人档案/被授权档案"语义，家属关系单独放 dependentRelationText
          dependentRelationText: fmt.DEPENDENT_RELATION_LABELS[raw.dependentRelation] || '未填写',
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
          canEdit: editable.length > 0,
          // 删除只给所有者/主要联系人：被授权家属能改紧急联系人，但不能让整份档案消失
          canDelete: Boolean(raw.isOwner || (me && raw.primaryContactUserId === me.id)),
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

  /* ---------------- 用药入口 ---------------- */

  openSingleReminders() {
    require('../../utils/care-receipt').openReceipt({ profileId: this.profileId, startReminder: true })
  },

  goReminders() {
    const profile = this.data.profile
    if (!profile) return
    wx.navigateTo({ url: '/pages/plan-list/plan-list?profileId=' + encodeURIComponent(profile.id)
      + '&name=' + encodeURIComponent(profile.displayName) })
  },

  goRecords() {
    wx.navigateTo({ url: '/pages/records/records?profileId=' + encodeURIComponent(this.profileId) })
  },

  /** 计划录入助手是 AI 页里的一个模式，tabBar 页不能带参数，用一次性标记交接 */
  goPlanAssistant() {
    const profile = this.data.profile
    if (!profile) return
    app.globalData.carePlanTarget = profile.id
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
        profileType: p.profileType || 'SELF',
        displayName: p.displayName || '',
        personName: p.personName || '',
        ...fields.dateParts(p.birthDate),
        medicalHistory: p.medicalHistory || '',
        allergyHistory: p.allergyHistory || '',
        emergencyContactName: p.emergencyContactName || '',
        emergencyContactPhoneMasked: p.emergencyContactPhoneMasked || '',
        gender: p.gender || '',
        heightCm: p.heightCm == null ? '' : String(p.heightCm),
        weightKg: p.weightKg == null ? '' : String(p.weightKg),
        dependentRelation: p.dependentRelation || ''
      },
      relationLabel: fmt.DEPENDENT_RELATION_LABELS[p.dependentRelation] || ''
    })
  },

  closeEdit() {
    if (this.data.saving) return
    this.setData({ editOpen: false })
  },

  onInput(e) {
    const key = e.currentTarget.dataset.key
    const raw = e.detail.value
    const value = key.startsWith('birth') ? raw.replace(/[^0-9]/g, '') : raw
    this.setData({ ['form.' + key]: value })
    if (value !== raw) return value
  },

  pickGender(e) {
    this.setData({ 'form.gender': e.currentTarget.dataset.key })
  },

  openRelationSheet() {
    if (this.data.saving) return
    this.setData({ relationSheetOpen: true })
  },

  closeRelationSheet() {
    this.setData({ relationSheetOpen: false })
  },

  pickRelation(e) {
    const key = e.currentTarget.dataset.key
    const option = fmt.DEPENDENT_RELATION_OPTIONS.filter((item) => item.key === key)[0]
    if (!option) return
    this.setData({
      'form.dependentRelation': option.key,
      relationLabel: option.label,
      relationSheetOpen: false
    })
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
    if (can.personName && !(form.personName || '').trim()) {
      wx.showToast({ title: '请填写姓名', icon: 'none' })
      return
    }
    if (can.dependentRelation && form.profileType === 'DEPENDENT' && !form.dependentRelation) {
      wx.showToast({ title: '请选择被照护家属关系', icon: 'none' })
      return
    }
    const validated = {}
    try {
      if (can.birthDate) validated.birthDate = fields.birthDate(form) || ''
      if (can.heightCm) validated.heightCm = fields.measurement(form.heightCm, '身高') || ''
      if (can.weightKg) validated.weightKg = fields.measurement(form.weightKg, '体重') || ''
      if (can.emergencyContactPhoneMasked && form.emergencyContactPhoneMasked !== (profile.emergencyContactPhoneMasked || '')) {
        validated.emergencyContactPhoneMasked = fields.contactPhone(form.emergencyContactPhoneMasked) || ''
      }
    } catch (error) {
      wx.showToast({ title: error.message, icon: 'none' })
      return
    }

    // 只提交有权限的字段：把无权字段塞进请求，等于让后端替前端兜底
    const payload = {}
    Object.keys(can).forEach((field) => {
      if (!can[field]) return
      const value = Object.prototype.hasOwnProperty.call(validated, field) ? validated[field] : form[field]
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
  },

  /** 删除档案：软删除，提醒会停止，历史服药记录保留 */
  confirmDelete() {
    if (this.data.saving || !this.data.canDelete) return
    const profile = this.data.profile
    if (!profile) return
    wx.showModal({
      title: '删除档案',
      content: '删除后档案会从列表移除，该档案下的用药提醒将停止；历史服药记录仍保留。确定删除？',
      confirmText: '删除',
      confirmColor: '#e5484d',
      success: (res) => {
        if (!res.confirm) return
        this.setData({ saving: true })
        api.deleteProfile(profile.id)
          // 删的若是当前档案，服务端已回退到剩余第一份；同步全局缓存，避免其它页继续拿旧 id
          .then(() => api.getMe().catch(() => null))
          .then((me) => {
            app.globalData.profileId = (me && me.currentProfileId) || ''
            this.setData({ saving: false, editOpen: false })
            wx.showToast({ title: '档案已删除', icon: 'success' })
            setTimeout(() => {
              wx.navigateBack({
                fail: () => wx.redirectTo({ url: '/pages/profiles/profiles' })
              })
            }, 500)
          })
          .catch(() => this.setData({ saving: false }))
      }
    })
  }
})
