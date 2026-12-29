const api = require('../../utils/api')
const planConflict = require('../../utils/plan-conflict')

function parseTimes(text) {
  const parts = String(text || '').split(/[,，、\s]+/).filter(Boolean)
  const times = []
  for (let i = 0; i < parts.length; i++) {
    const m = parts[i].match(/^(\d{1,2}):(\d{2})$/)
    if (!m || Number(m[1]) > 23 || Number(m[2]) > 59) return null
    const value = (m[1].length === 1 ? '0' + m[1] : m[1]) + ':' + m[2]
    if (times.includes(value)) return null
    times.push(value)
  }
  return times.length ? times.sort() : null
}

function parsePositiveInt(text, min, max) {
  const m = String(text || '').trim().match(/^\d+$/)
  if (!m) return null
  const value = Number(m[0])
  return value >= min && value <= max ? value : null
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  onFloatLayout: require('../../utils/ai-float').onFloatLayout,
  data: { loading: true, revisionForm: null, managing: false, stockError: '' },

  // 按计划原始排期预填。暂停、未开启或已延后的任务都不能用来反推编辑内容。
  onLoad(options) {
    this.profileId = options.profileId || ''
    this.planId = options.planId || ''
    if (!this.planId) return this.toList()
    return this.load()
  },

  toList() {
    wx.redirectTo({ url: '/pages/plan-list/plan-list' +
      (this.profileId ? '?profileId=' + encodeURIComponent(this.profileId) : '') })
  },

  async load() {
    if (this.data.revisionForm) return
    this.setData({ loading: true, stockError: '' })
    try {
      const d = await api.getPlanHistory(this.planId)
      if (!d || d.id !== this.planId || !d.profileId || (this.profileId && this.profileId !== d.profileId) ||
          !d.canManage || !['ACTIVE', 'PAUSED', 'DISABLED'].includes(d.historyStatus)) throw new Error('计划已变化或没有编辑权限')
      if (d.pendingChanges) throw new Error('已有新版本等待接收人确认')
      this.profileId = d.profileId
      this.setData({ profileId: d.profileId, profileName: d.profileName || '', detail: {
        id: d.id, revision: d.revision, medicineId: d.medicineId, medicineName: d.medicineName, shared: d.shared,
        times: d.times, dosageText: d.dosageText, doseAmount: d.doseAmount, doseUnit: d.doseUnit,
        startDate: d.startDate, durationDays: d.durationDays, intervalDays: d.intervalDays, canEdit: true
      } })
      this.openRevision()
    } catch (err) {
      this.setData({ stockError: err.message || '取不到计划，请重试' })
    } finally { this.setData({ loading: false }) }
  },

  onPullDownRefresh() {
    this.load().finally(() => wx.stopPullDownRefresh())
  },

  openRevision() {
    const d = this.data.detail
    if (!d || !d.canEdit || d.pendingChanges || this.data.managing) return
    this.setData({ stockError: '', changingMedicine: false, revisionForm: {
      medicineName: d.medicineName, dosageText: d.dosageText || '', doseAmount: d.doseAmount || '',
      doseUnit: d.doseUnit || '', times: (d.times || []).join('、'), startDate: d.startDate,
      durationDays: d.durationDays, intervalDays: d.intervalDays || 1
    } })
  },

  changeRevision(e) {
    if (this.data.managing) return
    const field = e.currentTarget.dataset.field
    const form = { ...this.data.revisionForm, [field]: e.detail.value }
    if (field === 'medicineName') form.customOtcConfirmed = false
    this.setData({ revisionForm: form, changingMedicine: form.medicineName.trim() !== this.data.detail.medicineName, stockError: '' })
  },

  cancelRevision() {
    if (!this.data.managing) wx.navigateBack()
  },

  async saveRevision() {
    const { revisionForm: f, detail: d, managing, changingMedicine } = this.data
    if (managing || !f || !d) return
    const times = parseTimes(f.times)
    const error = msg => this.setData({ stockError: msg })
    if (!f.medicineName.trim() || !f.dosageText.trim()) return error('请填写药品名称和用法用量')
    if (!times || times.length > 8) {
      return error('请填写 1 至 8 个不重复的时间，如 08:00、18:00')
    }
    if (!f.startDate || !parsePositiveInt(f.durationDays, 1, 365) || !parsePositiveInt(f.intervalDays, 1, 30)) return error('请选择开始日期，持续 1 至 365 天，间隔 1 至 30 天')
    if ((d.doseAmount || f.doseAmount || f.doseUnit.trim()) &&
        (!(+f.doseAmount > 0) || !f.doseUnit.trim() || !/^\d+(\.\d{1,2})?$/.test(f.doseAmount))) return error('请核对单次剂量和单位，最多两位小数')
    const plan = {
      medicineName: f.medicineName.trim(), medicineId: changingMedicine ? null : d.medicineId,
      dosageText: f.dosageText.trim(), doseAmount: f.doseAmount ? +f.doseAmount : null, doseUnit: f.doseUnit.trim() || null,
      times, startDate: f.startDate, durationDays: +f.durationDays, intervalDays: +f.intervalDays
    }
    if (changingMedicine) {
      if (!f.customOtcConfirmed || !f.expiryDate || !f.quantityUnit || !f.quantityUnit.trim() || !(+f.packageSize > 0) ||
          !/^[1-9]\d*$/.test(f.packageCount)) return error('请核对新药品并补全规格、单位、盒数和有效期')
      Object.assign(plan, { customOtcConfirmed: true, packageSize: +f.packageSize, packageCount: +f.packageCount,
        quantityUnit: f.quantityUnit.trim(), expiryDate: f.expiryDate })
    }
    this.setData({ managing: true, stockError: '' })
    try {
      let check = { conflicts: [], warnings: [] }
      if (typeof api.checkPlanConflicts === 'function') {
        check = await api.checkPlanConflicts({ profileId: this.profileId, excludePlanId: d.id, plans: [plan] })
      }
      const summary = planConflict.summarize(check)
      if (summary.blocked) {
        this.setData({ managing: false, stockError: summary.content })
        return
      }
      if (!summary.empty) {
        const proceed = await new Promise((resolve) => wx.showModal({
          title: summary.title, content: summary.content, confirmText: summary.confirmText, cancelText: '返回修改',
          success: res => resolve(!!res.confirm), fail: () => resolve(false)
        }))
        if (!proceed) {
          this.setData({ managing: false })
          return
        }
      }
      const result = await api.planAction(d.id, 'revision', { profileId: this.profileId, revision: d.revision, plan })
      if (!result || result.id !== d.id || typeof result.pending !== 'boolean') throw new Error('未确认保存结果，请刷新核对')
      this.setData({ revisionForm: null, managing: false })
      wx.showToast({ title: result.pending ? '已提交，等待接收人确认' : '已保存计划', icon: 'none' })
      const channel = this.getOpenerEventChannel && this.getOpenerEventChannel()
      if (channel && channel.emit) channel.emit('saved', { id: result.planIds && result.planIds[0] || d.id })
      wx.navigateBack({ fail: () => this.toList() })
    } catch (err) {
      this.setData({ managing: false, stockError: err.message || '保存失败，请核对后重试' })
    }
  }
})
