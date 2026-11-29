const api = require('../../utils/api')
const app = getApp()

/**
 * 档案类型文案与说明照搬 Web 端 MedicationProfileCreateView 的 typeOptions：
 * 两个客户端的选项顺序、叫法、解释必须一致，否则同一份档案在两端看起来像两种东西。
 */
const TYPE_OPTIONS = [
  { key: 'SELF', label: '本人型', description: '账号本人使用的用药档案' },
  { key: 'DEPENDENT', label: '被照护型', description: '为家人或老人建立的照护档案' },
  { key: 'MIXED', label: '混合型', description: '本人与被照护者共用的档案' }
]

const pad = (n) => (n < 10 ? '0' + n : '' + n)

/** 多行输入字段 → 对应的字数计数器键名 */
const LEN_FIELDS = {
  medicalHistory: 'historyLen',
  allergyHistory: 'allergyLen',
  creationReason: 'reasonLen'
}

/** 出生日期不能晚于今天，交给 picker 的 end 限制 */
const today = () => {
  const d = new Date()
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

Page({
  data: {
    today: today(),
    typeOptions: TYPE_OPTIONS,
    typeLabel: TYPE_OPTIONS[0].label,
    typeSheetOpen: false,
    busy: false,
    reasonLen: 0,
    historyLen: 0,
    allergyLen: 0,
    form: {
      profileType: 'SELF',
      displayName: '',
      birthDate: '',
      medicalHistory: '',
      allergyHistory: '',
      emergencyContactName: '',
      emergencyContactPhoneMasked: '',
      creationReason: ''
    }
  },

  onInput(e) {
    const key = e.currentTarget.dataset.key
    const value = e.detail.value
    const patch = { ['form.' + key]: value }
    // 只有多行输入框带计数，单行字段不必触发额外渲染
    if (LEN_FIELDS[key]) patch[LEN_FIELDS[key]] = String(value || '').length
    this.setData(patch)
  },

  openTypeSheet() {
    if (this.data.busy) return
    this.setData({ typeSheetOpen: true })
  },

  closeTypeSheet() {
    this.setData({ typeSheetOpen: false })
  },

  pickType(e) {
    const key = e.currentTarget.dataset.key
    const option = TYPE_OPTIONS.filter((item) => item.key === key)[0] || TYPE_OPTIONS[0]
    this.setData({
      'form.profileType': option.key,
      typeLabel: option.label,
      typeSheetOpen: false
    })
  },

  onBirthDate(e) {
    this.setData({ 'form.birthDate': e.detail.value })
  },

  /**
   * 创建后立刻切换过去：Web 端也是「创建 → 切换到新档案 → 回列表」，
   * 否则用户建完档案却还在旧档案上，会以为没生效。
   */
  submit() {
    if (this.data.busy) return Promise.resolve(false)
    const form = this.data.form
    const name = (form.displayName || '').trim()
    if (!name) {
      wx.showToast({ title: '请填写档案名称', icon: 'none' })
      return Promise.resolve(false)
    }
    const reason = (form.creationReason || '').trim()
    // 创建原因后端为 @NotBlank：留空会直接 400，这里先拦一次并说清原因
    if (!reason) {
      wx.showToast({ title: '请填写创建原因', icon: 'none' })
      return Promise.resolve(false)
    }

    this.setData({ busy: true })
    return api.createProfile({
      displayName: name,
      profileType: form.profileType,
      birthDate: form.birthDate || null,
      // 病史与过敏史用于后端的相互作用/过敏冲突提示：新建时就带上，避免用户建完再补一遍
      medicalHistory: (form.medicalHistory || '').trim() || null,
      allergyHistory: (form.allergyHistory || '').trim() || null,
      emergencyContactName: (form.emergencyContactName || '').trim() || null,
      emergencyContactPhoneMasked: (form.emergencyContactPhoneMasked || '').trim() || null,
      creationReason: reason
    })
      .then((created) => {
        const id = created && created.id
        if (!id) {
          this.setData({ busy: false })
          wx.showToast({ title: '档案已创建', icon: 'success' })
          wx.navigateBack()
          return
        }
        return api.switchProfile(id).then(() => {
          app.globalData.profileId = id
          this.setData({ busy: false })
          wx.showToast({ title: '档案已创建', icon: 'success' })
          // 列表页 onShow 会重新拉取，返回后自然能看到新档案
          wx.navigateBack()
        })
      })
      .catch(() => this.setData({ busy: false }))
  }
})
