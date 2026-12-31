const api = require('../../utils/api.js')

/**
 * 档案内药品资料编辑页。
 *
 * 扫码只是"查目录的快捷键"：扫到后把药名/规格/批号/有效期作为建议值回填，
 * 用户核对后手动保存；目录未收录则直接手动填写。绝不扫码即落库。
 */
require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    profileId: '',
    profileName: '',
    id: '',
    isEdit: false,
    form: {
      displayName: '',
      barcode: '',
      spec: '',
      batchNo: '', intendedPopulation: '', usageNote: '',
      expiryDate: '',
      medicineId: ''
    },
    today: '',
    scanBusy: false,
    saving: false,
    deleting: false,
    loaded: false
  },

  onLoad(options) {
    const profileId = options.profileId || ''
    const id = options.id || ''
    const today = new Date()
    const yyyy = today.getFullYear()
    const mm = String(today.getMonth() + 1).padStart(2, '0')
    const dd = String(today.getDate()).padStart(2, '0')
    this.setData({
      profileId,
      id,
      isEdit: !!id,
      today: yyyy + '-' + mm + '-' + dd
    })
    if (id) this.loadOne(profileId, id)
    else this.setData({ loaded: true })
  },

  loadOne(profileId, id) {
    api.listProfileMedicines(profileId)
      .then((rows) => {
        const found = (rows || []).find((item) => item.id === id)
        if (!found) {
          wx.showToast({ title: '药品资料不存在', icon: 'none' })
          return
        }
        this.setData({
          form: {
            displayName: found.displayName || '',
            barcode: found.barcode || '',
            spec: found.spec || '',
            batchNo: found.batchNo || '', intendedPopulation: found.intendedPopulation || '', usageNote: found.usageNote || '',
            expiryDate: found.expiryDate || '',
            medicineId: found.medicineId || ''
          },
          loaded: true
        })
      })
      .catch(() => this.setData({ loaded: true }))
  },

  onInput(e) {
    const key = e.currentTarget.dataset.key
    this.setData({ ['form.' + key]: e.detail.value })
  },

  onExpiry(e) {
    this.setData({ 'form.expiryDate': e.detail.value })
  },

  clearExpiry() {
    this.setData({ 'form.expiryDate': '' })
  },

  scanBarcode() {
    if (this.data.scanBusy || !wx.scanCode) return
    this.setData({ scanBusy: true })
    wx.scanCode({
      onlyFromCamera: false,
      scanType: ['barCode', 'qrCode'],
      success: (res) => {
        const code = (res.result || '').trim().replace(/\s/g, '').replace(/^\]C1/, '')
        if (!code) {
          this.setData({ scanBusy: false })
          wx.showToast({ title: '没有读到条码，请手动填写', icon: 'none' })
          return
        }
        api.lookupBarcode(code)
          .then((result) => {
            if (result && result.found && result.medicine) {
              const m = result.medicine
              // 只回填建议值：用户仍可修改每一项，保存前必须自己核对
              this.setData({
                'form.medicineId': m.id || '',
                'form.barcode': code,
                'form.displayName': m.displayName || this.data.form.displayName,
                'form.spec': m.spec || this.data.form.spec,
                'form.batchNo': m.batchNo || this.data.form.batchNo,
                'form.expiryDate': m.expiryDate || this.data.form.expiryDate
              })
              wx.showToast({ title: '已匹配，请核对后保存', icon: 'none' })
            } else {
              // 目录未收录：保留条码，提示手动填写其余字段
              this.setData({ 'form.barcode': code, 'form.medicineId': '' })
              wx.showToast({ title: '目录未收录，请手动填写', icon: 'none' })
            }
          })
          .catch(() => {})
          .then(() => this.setData({ scanBusy: false }))
      },
      fail: () => this.setData({ scanBusy: false })
    })
  },

  save() {
    if (this.data.saving) return
    const form = this.data.form
    const displayName = String(form.displayName || '').trim()
    if (!displayName) {
      wx.showToast({ title: '请填写药品名称', icon: 'none' })
      return
    }
    if (form.expiryDate && !/^\d{4}-\d{2}-\d{2}$/.test(form.expiryDate)) {
      wx.showToast({ title: '有效期格式不正确', icon: 'none' })
      return
    }
    const payload = {
      displayName,
      barcode: form.barcode || '',
      spec: form.spec || '',
      batchNo: form.batchNo || '', intendedPopulation: form.intendedPopulation || '', usageNote: form.usageNote || '',
      expiryDate: form.expiryDate || ''
    }
    if (this.data.isEdit) {
      // 修改接口不接收 medicineId，避免把扫码命中的目录 id 误写进去
      this.setData({ saving: true })
      api.updateProfileMedicine(this.data.profileId, this.data.id, payload)
        .then(() => this.finish())
        .catch(() => this.setData({ saving: false }))
    } else {
      payload.medicineId = form.medicineId || ''
      this.setData({ saving: true })
      api.createProfileMedicine(this.data.profileId, payload)
        .then(() => this.finish())
        .catch(() => this.setData({ saving: false }))
    }
  },

  finish() {
    wx.showToast({ title: '已保存', icon: 'success' })
    setTimeout(() => wx.navigateBack(), 500)
  },

  remove() {
    if (!this.data.isEdit || this.data.deleting) return
    wx.showModal({
      title: '删除药品资料',
      content: '删除后该药品将从档案中移除，确定继续吗？',
      confirmText: '删除',
      confirmColor: '#e54545',
      success: (res) => {
        if (!res.confirm) return
        this.setData({ deleting: true })
        api.deleteProfileMedicine(this.data.profileId, this.data.id)
          .then(() => {
            wx.showToast({ title: '已删除', icon: 'success' })
            setTimeout(() => wx.navigateBack(), 500)
          })
          .catch(() => this.setData({ deleting: false }))
      }
    })
  }
})
