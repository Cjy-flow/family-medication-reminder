const api = require('../../utils/api')
const app = getApp()
const fmt = require('../../utils/format')
const fields = require('../../utils/profile-fields')

/**
 * 档案类型与人口学字段的标签、码值统一来自 utils/format，与后端 V39 / ProfileDtos 一致。
 * 档案类型只保留本人型与照护型。
 */
const TYPE_OPTIONS = [
  { key: 'SELF', label: '本人型', description: '账号本人使用的用药档案' },
  { key: 'DEPENDENT', label: '照护型', description: '为家人或老人建立的照护档案' }
]

const LEN_FIELDS = { medicalHistory: 'historyLen', allergyHistory: 'allergyLen', creationReason: 'reasonLen' }
const MEDICAL_OPTIONS = ['高血压', '高血糖', '高血脂', '糖尿病', '其他']
const ALLERGY_OPTIONS = ['青霉素', '头孢类', '花生', '海鲜', '其他']
const options = (items, selected) => items.map(label => ({ label, selected: selected.includes(label) }))

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    draftId: '',
    loadingDraft: false,
    draftError: false,
    medicalTags: [],
    medicalFocus: false,
    allergyFocus: false,
    allergyTags: [],
    medicalOptions: options(MEDICAL_OPTIONS, []),
    allergyOptions: options(ALLERGY_OPTIONS, []),
    typeOptions: TYPE_OPTIONS,
    typeLabel: TYPE_OPTIONS[0].label,
    typeSheetOpen: false,
    genderOptions: fmt.GENDER_OPTIONS,
    relationOptions: fmt.DEPENDENT_RELATION_OPTIONS,
    relationLabel: '',
    relationSheetOpen: false,
    busy: false,
    reasonLen: 0,
    historyLen: 0,
    allergyLen: 0,
    form: {
      profileType: 'SELF',
      personName: '',
      birthYear: '',
      birthMonth: '',
      birthDay: '',
      gender: '',
      heightCm: '',
      weightKg: '',
      dependentRelation: '',
      medicalHistory: '',
      allergyHistory: '',
      emergencyContactName: '',
      emergencyContactPhoneMasked: '',
      creationReason: ''
    }
  },

  onLoad(query = {}) {
    if (query.draftId) {
      this.setData({ draftId: query.draftId })
      return this.loadDraft()
    }
    // 已有本人型档案时默认按「为家人建档」处理：一个账号只能有一份本人型，
    // 再建档多半是老人/家属，避免用户漏看类型选择又建出一份"本人档案"。
    return api.listProfiles()
      .then((rows) => {
        const hasSelf = (rows || []).some((p) => p.isOwner && p.profileType === 'SELF')
        if (!hasSelf || this.typeChosen) return
        this.setData({
          'form.profileType': 'DEPENDENT',
          typeLabel: TYPE_OPTIONS[1].label
        })
      })
      .catch(() => {})
  },

  loadDraft() {
    this.setData({ loadingDraft: true, draftError: false })
    return api.getProfileDraft(this.data.draftId).then(({ data }) => {
      const form = { ...this.data.form }
      Object.keys(form).forEach(key => { if (typeof data.form[key] === 'string') form[key] = data.form[key] })
      const medicalTags = (data.medicalTags || []).filter(tag => MEDICAL_OPTIONS.includes(tag))
      const allergyTags = (data.allergyTags || []).filter(tag => ALLERGY_OPTIONS.includes(tag))
      this.setData({
        form, medicalTags, allergyTags,
        medicalOptions: options(MEDICAL_OPTIONS, medicalTags),
        allergyOptions: options(ALLERGY_OPTIONS, allergyTags),
        typeLabel: fmt.PROFILE_TYPE_LABELS[form.profileType] || TYPE_OPTIONS[0].label,
        relationLabel: fmt.DEPENDENT_RELATION_LABELS[form.dependentRelation] || '',
        historyLen: form.medicalHistory.length, allergyLen: form.allergyHistory.length,
        reasonLen: form.creationReason.length
      })
    }).catch(() => this.setData({ draftError: true }))
      .finally(() => this.setData({ loadingDraft: false }))
  },

  toggleTag(e) {
    if (this.data.busy) return
    const { group, label } = e.currentTarget.dataset
    const medical = group === 'medical'
    const key = medical ? 'medicalTags' : 'allergyTags'
    const available = medical ? MEDICAL_OPTIONS : ALLERGY_OPTIONS
    if (!available.includes(label)) return
    const previous = this.data[key]
    const next = previous.includes(label) ? previous.filter(tag => tag !== label) : [...previous, label]
    this.setData({
      [key]: next,
      [medical ? 'medicalOptions' : 'allergyOptions']: options(available, next),
      [medical ? 'medicalFocus' : 'allergyFocus']: label === '其他' && next.includes(label)
    })
  },

  blurHealth(e) {
    this.setData({ [e.currentTarget.dataset.focus]: false })
  },

  onInput(e) {
    const key = e.currentTarget.dataset.key
    const raw = e.detail.value
    const value = key.startsWith('birth') || key === 'emergencyContactPhoneMasked' ? raw.replace(/[^0-9]/g, '') : raw
    const patch = { ['form.' + key]: value }
    // 只有多行输入框带计数，单行字段不必触发额外渲染
    if (LEN_FIELDS[key]) patch[LEN_FIELDS[key]] = String(value || '').length
    this.setData(patch)
    if (value !== raw) return value
  },

  openTypeSheet() {
    if (this.data.busy) return
    this.setData({ typeSheetOpen: true })
  },

  closeTypeSheet() {
    this.setData({ typeSheetOpen: false })
  },

  pickType(e) {
    this.typeChosen = true
    const key = e.currentTarget.dataset.key
    const option = TYPE_OPTIONS.filter((item) => item.key === key)[0] || TYPE_OPTIONS[0]
    const patch = {
      'form.profileType': option.key,
      typeLabel: option.label,
      typeSheetOpen: false
    }
    // 切回本人型时清空关系状态，避免"选被照护填了关系→切本人→再切回"残留旧值
    if (option.key === 'SELF') {
      patch['form.dependentRelation'] = ''
      patch.relationLabel = ''
      patch.relationSheetOpen = false
    }
    this.setData(patch)
  },

  pickGender(e) {
    this.setData({ 'form.gender': e.currentTarget.dataset.key })
  },

  openRelationSheet() {
    if (this.data.busy) return
    this.setData({ relationSheetOpen: true, typeSheetOpen: false })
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

  async saveDraft() {
    if (this.pending || this.data.loadingDraft || this.data.draftError) return
    this.pending = true
    this.setData({ busy: 'draft' })
    try {
      const { draftId, form, medicalTags, allergyTags } = this.data
      const draft = await api.saveProfileDraft(draftId, { form, medicalTags, allergyTags })
      if (!draft || !draft.id) throw new Error('草稿保存响应异常')
      this.setData({ draftId: draft.id })
      wx.showToast({ title: '草稿已保存', icon: 'success' })
      wx.navigateBack()
    } catch (error) {
      if (!error.status) wx.showToast({ title: '草稿未保存，请重试', icon: 'none' })
    } finally {
      this.pending = false
      this.setData({ busy: false })
    }
  },

  async submit() {
    if (this.pending || this.data.loadingDraft || this.data.draftError) return
    const { form, medicalTags, allergyTags, draftId } = this.data
    let payload
    try {
      const personName = form.personName.trim()
      const dependent = form.profileType === 'DEPENDENT'
      if (!personName) throw new Error(dependent ? '请填写被照护家属姓名' : '请填写姓名')
      const birthDate = fields.birthDate(form)
      const heightCm = fields.measurement(form.heightCm, '身高')
      const weightKg = fields.measurement(form.weightKg, '体重')
      const emergencyContactName = form.emergencyContactName.trim()
      const phone = fields.contactPhone(form.emergencyContactPhoneMasked)
      if (dependent && (!emergencyContactName || !phone)) throw new Error('请填写紧急联系人姓名和手机号')
      if (!form.gender) throw new Error('请选择性别')
      if (dependent && !form.dependentRelation) throw new Error('请选择被照护家属关系')
      const creationReason = form.creationReason.trim()
      if (!creationReason) throw new Error('请填写创建原因')
      const medicalHistory = fields.healthText(medicalTags, form.medicalHistory)
      const allergyHistory = fields.healthText(allergyTags, form.allergyHistory)
      if (medicalHistory.length > 2000 || allergyHistory.length > 1000) throw new Error('健康信息过长，请缩短后再创建')
      payload = {
        personName, birthDate, heightCm, weightKg, creationReason, draftId: draftId || null,
        profileType: form.profileType, gender: form.gender,
        dependentRelation: dependent ? form.dependentRelation : null,
        medicalHistory: medicalHistory || null, allergyHistory: allergyHistory || null,
        emergencyContactName: emergencyContactName || null, emergencyContactPhoneMasked: phone
      }
    } catch (error) {
      wx.showToast({ title: error.message, icon: 'none' })
      return
    }

    this.pending = true
    this.setData({ busy: 'create' })
    try {
      const created = await api.createProfile(payload)
      if (!created || !created.id) throw new Error('档案创建响应异常')
      if (created.profileType === 'SELF' && created.isOwner) app.globalData.profileId = created.id
      const channel = this.getOpenerEventChannel && this.getOpenerEventChannel()
      if (channel && channel.emit) channel.emit('profileCreated', { id: created.id })
      wx.showToast({ title: '档案已创建', icon: 'success' })
      wx.navigateBack()
    } catch (error) {
      if (!error.status) wx.showToast({ title: '档案未创建，请重试', icon: 'none' })
    } finally {
      this.pending = false
      this.setData({ busy: false })
    }
  }
})
