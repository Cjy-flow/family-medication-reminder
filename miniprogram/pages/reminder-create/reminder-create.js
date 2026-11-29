const api = require('../../utils/api')
const app = getApp()

const today = () => {
  const d = new Date()
  const pad = (n) => (n < 10 ? '0' + n : '' + n)
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

Page({
  data: {
    profileName: '',
    profileId: '',
    keyword: '',
    medicines: [],
    picked: null,
    showPicker: false,
    searching: false,
    dosageText: '',
    presets: [
      { time: '08:00', label: '早', on: true },
      { time: '12:00', label: '中', on: false },
      { time: '18:00', label: '晚', on: false },
      { time: '21:00', label: '睡前', on: false }
    ],
    extraTimes: [],
    startDate: today(),
    today: today(),
    durationDays: 7,
    intervalDays: 1,
    // 库存与有效期：不填则不做剩余量与到期预警，填了才参与统计
    doseAmount: '',
    doseUnit: '',
    totalQuantity: '',
    quantityUnit: '',
    expiryDate: '',
    scanBusy: false,
    interactionHits: [],
    allergyHits: [],
    busy: false
  },

  onLoad() {
    const profileId = app.globalData.profileId || ''
    api.listProfiles()
      .then((list) => {
        const current = (list || []).find((p) => p.id === profileId) || (list || [])[0]
        this.setData({
          profileId: current ? current.id : profileId,
          profileName: current ? current.displayName : '未选择档案'
        })
      })
      .catch(() => {})
    this.loadInteractions()
  },

  openPicker() {
    if (!this.data.medicines.length) this.search('')
    this.setData({ showPicker: true })
  },

  closePicker() {
    this.setData({ showPicker: false })
  },

  onKeyword(e) {
    this.setData({ keyword: e.detail.value })
  },

  search() {
    const keyword = (this.data.keyword || '').trim()
    this.setData({ searching: true })
    api.listMedicines(keyword)
      .then((list) => {
        this.setData({
          medicines: (list || []).slice(0, 30),
          searching: false
        })
      })
      .catch(() => this.setData({ searching: false }))
  },

  pick(e) {
    const item = e.currentTarget.dataset.item
    this.setData({ picked: item, showPicker: false })
  },

  /**
   * 扫码辅助录入：只把条码当作"查目录的快捷键"，不自动创建计划。
   * 扫到后仍由用户核对药名、用量和时间再提交；没收录则提示手动选择。
   */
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
          wx.showToast({ title: '没有读到条码，请手动选择', icon: 'none' })
          return
        }
        api.lookupBarcode(code)
          .then((result) => {
            if (result && result.found && result.medicine) {
              this.setData({ picked: result.medicine, showPicker: false })
              wx.showToast({ title: '已匹配：' + result.medicine.displayName, icon: 'none' })
            } else {
              wx.showToast({ title: '目录未收录该条码，请手动选择药品', icon: 'none' })
            }
          })
          .catch(() => {})
          .then(() => this.setData({ scanBusy: false }))
      },
      fail: () => this.setData({ scanBusy: false })
    })
  },

  onDoseAmount(e) { this.setData({ doseAmount: e.detail.value }) },
  onDoseUnit(e) { this.setData({ doseUnit: e.detail.value }) },
  onTotalQuantity(e) { this.setData({ totalQuantity: e.detail.value }) },
  onQuantityUnit(e) { this.setData({ quantityUnit: e.detail.value }) },
  onExpiryDate(e) { this.setData({ expiryDate: e.detail.value }) },

  /** 核对在服药品的两两相互作用与过敏史冲突；失败时静默，不打断录入 */
  loadInteractions() {
    api.checkInteractions()
      .then((result) => {
        this.setData({
          interactionHits: (result && result.interactions) || [],
          allergyHits: (result && result.allergies) || []
        })
      })
      .catch(() => {})
  },

  onDosage(e) {
    this.setData({ dosageText: e.detail.value })
  },

  togglePreset(e) {
    const index = Number(e.currentTarget.dataset.index)
    const presets = this.data.presets.slice()
    presets[index] = Object.assign({}, presets[index], { on: !presets[index].on })
    this.setData({ presets })
  },

  addTime(e) {
    const time = e.detail.value
    if (!time) return
    const all = this.selectedTimes()
    if (all.indexOf(time) >= 0) return
    this.setData({ extraTimes: this.data.extraTimes.concat(time) })
  },

  removeTime(e) {
    const time = e.currentTarget.dataset.time
    this.setData({ extraTimes: this.data.extraTimes.filter((t) => t !== time) })
  },

  selectedTimes() {
    const picked = this.data.presets.filter((p) => p.on).map((p) => p.time)
    return picked.concat(this.data.extraTimes).sort()
  },

  onStartDate(e) {
    this.setData({ startDate: e.detail.value })
  },

  pickDuration(e) {
    this.setData({ durationDays: Number(e.currentTarget.dataset.value) })
  },

  pickInterval(e) {
    this.setData({ intervalDays: Number(e.currentTarget.dataset.value) })
  },

  submit() {
    if (this.data.busy) return
    if (!this.data.profileId) {
      wx.showToast({ title: '请先新建用药档案', icon: 'none' })
      return
    }
    if (!this.data.picked) {
      wx.showToast({ title: '请选择药品', icon: 'none' })
      return
    }
    const times = this.selectedTimes()
    if (!times.length) {
      wx.showToast({ title: '请至少选择一个服药时间', icon: 'none' })
      return
    }
    // 库存字段都选填，但填了就必须合法：非法小数直接交给后端会变成 400，
    // 用户却看不出是哪一个框写错了，所以先在本机校验一遍。
    const decimal = (value, label) => {
      const raw = (value || '').trim()
      if (!raw) return null
      if (!/^\d+(\.\d{1,2})?$/.test(raw) || Number(raw) <= 0 || Number(raw) > 100000) {
        wx.showToast({ title: label + '请填 0 以上的数字', icon: 'none' })
        return undefined
      }
      return Number(raw)
    }
    const doseAmount = decimal(this.data.doseAmount, '每次剂量')
    if (doseAmount === undefined) return
    const totalQuantity = decimal(this.data.totalQuantity, '药盒数量')
    if (totalQuantity === undefined) return

    this.setData({ busy: true })
    api.createOtcReminder({
      profileId: this.data.profileId,
      medicineId: this.data.picked.id,
      dosageText: (this.data.dosageText || '').trim(),
      doseAmount,
      doseUnit: (this.data.doseUnit || '').trim() || null,
      totalQuantity,
      quantityUnit: (this.data.quantityUnit || '').trim() || null,
      expiryDate: this.data.expiryDate || null,
      times,
      startDate: this.data.startDate,
      durationDays: this.data.durationDays,
      intervalDays: this.data.intervalDays
    })
      .then(() => {
        this.setData({ busy: false })
        wx.showToast({ title: '提醒已创建', icon: 'success' })
        setTimeout(() => wx.navigateBack(), 700)
      })
      .catch(() => this.setData({ busy: false }))
  }
})
