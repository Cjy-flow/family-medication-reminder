const api = require('../../utils/api')
const app = getApp()

const TIME_PATTERN = /^([01]\d|2[0-3]):[0-5]\d$/
/** 与计划录入助手保持同一套单位，避免两个入口出现不同选项 */
const QUANTITY_UNITS = ['片', '粒', '袋', '支', '毫升', '滴', '喷']

/** 8:00 这类写法补成 08:00，定长后才能直接按字符串排时间序 */
function normalizeTime(raw) {
  const text = String(raw == null ? '' : raw).trim()
  const match = text.match(/^(\d{1,2}):(\d{2})$/)
  if (!match) return text
  const hour = Number(match[1])
  const minute = Number(match[2])
  if (hour > 23 || minute > 59) return text
  return (hour < 10 ? '0' + hour : String(hour)) + ':' + match[2]
}

function sortTimes(list) {
  const seen = {}
  const times = []
  ;(list || []).forEach((item) => {
    const time = normalizeTime(item)
    if (!time || seen[time]) return
    seen[time] = true
    times.push(time)
  })
  return times.sort()
}

const today = () => {
  const d = new Date()
  const pad = (n) => (n < 10 ? '0' + n : '' + n)
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

/** 规格允许两位小数，盒/袋数只能是正整数：合计要换算成最小单位才能参与统计 */
function positiveNumber(value) {
  const raw = String(value == null ? '' : value).trim()
  if (!/^\d+(\.\d{1,2})?$/.test(raw)) return null
  const number = Number(raw)
  return number > 0 && number <= 100000 ? number : null
}

function positiveInteger(value) {
  const raw = String(value == null ? '' : value).trim()
  if (!/^\d+$/.test(raw)) return null
  const number = Number(raw)
  return number >= 1 && number <= 1000 ? number : null
}

function amountText(value) {
  return Number.isInteger(value) ? String(value) : String(value).replace(/0+$/, '').replace(/\.$/, '')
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
    // 服药时间不做预设，全部按用药资料自定义；每次增删后自动按时间升序
    times: [],
    startDate: today(),
    today: today(),
    durationDays: 7,
    intervalDays: 1,
    // 库存与有效期：不填则不做剩余量与到期预警，填了才参与统计
    doseAmount: '',
    doseUnit: '',
    // 库存按「每盒/袋规格 × 盒/袋数」换算成最小单位合计，统计只认合计
    packageSize: '',
    packageCount: '',
    totalQuantity: '',
    stockTotalText: '',
    quantityUnits: QUANTITY_UNITS,
    // 未单独选过时沿用剂量单位，展示与提交都按这个回退
    quantityUnit: '',
    quantityUnitIndex: 0,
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
  onDoseUnit(e) {
    this.setData({ doseUnit: e.detail.value })
    // 数量单位没单独选过时跟随剂量单位，合计文案也要同步换单位
    this.recalcStock()
  },
  onPackageSize(e) {
    this.setData({ packageSize: e.detail.value })
    this.recalcStock()
  },
  onPackageCount(e) {
    this.setData({ packageCount: e.detail.value })
    this.recalcStock()
  },
  onQuantityUnitPick(e) {
    const index = Number(e.detail.value) || 0
    this.setData({
      quantityUnit: this.data.quantityUnits[index] || '片',
      quantityUnitIndex: index
    })
    this.recalcStock()
  },
  /** 合计 = 规格 × 盒（袋）数，用户不用自己乘，也避免两处对不上 */
  recalcStock() {
    const size = positiveNumber(this.data.packageSize)
    const count = positiveInteger(this.data.packageCount)
    const total = size == null || count == null ? null : Math.round(size * count * 100) / 100
    this.setData({
      totalQuantity: total == null ? '' : String(total),
      stockTotalText: total == null ? '' : amountText(total) + ' ' + (this.data.quantityUnit || this.data.doseUnit || '片')
    })
  },
  onExpiryDate(e) { this.setData({ expiryDate: e.detail.value }) },
  /** 有效期是选填项：必须能清空，否则选错后只能改成另一个日期 */
  clearExpiryDate() { this.setData({ expiryDate: '' }) },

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

  /** 选择器只负责追加；排序、补零与去重交给 sortTimes */
  addTime(e) {
    const time = normalizeTime(e.detail.value)
    if (!TIME_PATTERN.test(time)) return
    if (this.data.times.indexOf(time) >= 0) {
      wx.showToast({ title: time + ' 已在列表里', icon: 'none' })
      return
    }
    if (this.data.times.length >= 8) {
      wx.showToast({ title: '每位药品最多 8 个服药时间', icon: 'none' })
      return
    }
    this.setData({ times: sortTimes(this.data.times.concat(time)) })
  },

  removeTime(e) {
    const time = e.currentTarget.dataset.time
    this.setData({ times: this.data.times.filter((t) => t !== time) })
  },

  selectedTimes() {
    return sortTimes(this.data.times)
  },

  onStartDate(e) {
    this.setData({ startDate: e.detail.value })
  },

  onDurationInput(e) {
    this.setData({ durationDays: e.detail.value })
  },

  onIntervalInput(e) {
    this.setData({ intervalDays: e.detail.value })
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
    // 疗程与间隔改为自由填写后，输入框给的是字符串，必须在本机先转成整数，
    // 否则 "" / "7.5" / "abc" 会以字符串形式发给后端并变成 400
    const durationDays = Number(this.data.durationDays)
    if (!Number.isInteger(durationDays) || durationDays < 1 || durationDays > 365) {
      wx.showToast({ title: '持续天数请填 1 至 365 的整数', icon: 'none' })
      return
    }
    // 间隔只在隔天或更久时才需要：留空代表每天，按 1 提交（后端 intervalDays 必填）
    const intervalRaw = String(this.data.intervalDays == null ? '' : this.data.intervalDays).trim()
    const intervalDays = intervalRaw === '' ? 1 : Number(intervalRaw)
    if (!Number.isInteger(intervalDays) || intervalDays < 1 || intervalDays > 30) {
      wx.showToast({ title: '间隔请填 1 至 30 的整数，不填按每天', icon: 'none' })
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

    // 库存按包装换算：规格与盒（袋）数要么都空，要么都填且能算出合计
    const hasSize = String(this.data.packageSize == null ? '' : this.data.packageSize).trim() !== ''
    const hasCount = String(this.data.packageCount == null ? '' : this.data.packageCount).trim() !== ''
    if (hasSize !== hasCount) {
      wx.showToast({ title: '库存请补齐每盒规格和盒（袋）数，或全部留空', icon: 'none', duration: 2800 })
      return
    }
    let totalQuantity = null
    if (hasSize && hasCount) {
      const packageSize = decimal(this.data.packageSize, '每盒规格')
      if (packageSize === undefined) return
      const countRaw = String(this.data.packageCount).trim()
      const packageCount = /^\d+$/.test(countRaw) ? Number(countRaw) : NaN
      if (!Number.isInteger(packageCount) || packageCount < 1 || packageCount > 1000) {
        wx.showToast({ title: '盒（袋）数请填 1 至 1000 的整数', icon: 'none', duration: 2600 })
        return
      }
      totalQuantity = Math.round(packageSize * packageCount * 100) / 100
      if (totalQuantity > 100000) {
        wx.showToast({ title: '合计数量超出合理范围，请核对规格与盒数', icon: 'none', duration: 2600 })
        return
      }
    }

    this.setData({ busy: true })
    api.createOtcReminder({
      profileId: this.data.profileId,
      medicineId: this.data.picked.id,
      dosageText: (this.data.dosageText || '').trim(),
      doseAmount,
      doseUnit: (this.data.doseUnit || '').trim() || null,
      totalQuantity,
      quantityUnit: (this.data.quantityUnit || this.data.doseUnit || '片').trim(),
      expiryDate: this.data.expiryDate || null,
      times,
      startDate: this.data.startDate,
      durationDays,
      intervalDays
    })
      .then(() => {
        this.setData({ busy: false })
        wx.showToast({ title: '提醒已创建', icon: 'success' })
        setTimeout(() => wx.navigateBack(), 700)
      })
      .catch(() => this.setData({ busy: false }))
  }
})
