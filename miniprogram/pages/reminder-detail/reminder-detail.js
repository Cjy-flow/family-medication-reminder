const api = require('../../utils/api')
const fmt = require('../../utils/format')
const subscribe = require('../../utils/subscribe')
const app = getApp()

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  onFloatLayout: require('../../utils/ai-float').onFloatLayout,
  data: {
    item: null,
    planText: '',
    loading: true,
    busy: false,
    // missing：任务不存在或授权已变更；network：请求失败。空态据此给不同说明
    actualQuantity: '',
    actualUnit: '',
    emptyReason: ''
  },

  onLoad(query) {
    if (!app.requireSession()) return
    this.taskId = (query && query.id) || ''
    this._loaded = false
    this.refresh(this.taskId)
    // 订阅状态只用于确认服药时判断要不要顺带补一次授权，读取失败静默忽略
    if (typeof api.getChannels === 'function') {
      api.getChannels().then((settings) => { this.channels = settings }).catch(() => {})
    }
  },

  onShow() {
    if (require('../../utils/ai-media').returning(this)) return
    // 首次进入由 onLoad 拉取；从记录页等返回时刷新，避免补记后还停在旧状态
    if (this._loaded && this.taskId) this.refresh(this.taskId)
  },

  /**
   * 按 id 直达单条详情，不再借「今日待办」列表查找：
   * 被自动记为漏服的剂次时间已过去，列表 SQL 根本不会返回它。
   */
  refresh(id) {
    if (!id) {
      this.setData({ item: null, loading: false, emptyReason: 'missing' })
      return Promise.resolve()
    }
    const seq = this.fetchSeq = (this.fetchSeq || 0) + 1
    this.setData({ loading: true, item: null })
    return api.getReminder(id, true)
      .then((item) => {
        if (seq !== this.fetchSeq) return
        if (!item) {
          this.setData({ item: null, loading: false, emptyReason: 'missing' })
          return
        }
        this._loaded = true
        this.fill(item)
        app.globalData.activeReminder = item
      })
      .catch((err) => {
        if (seq !== this.fetchSeq) return
        const missing = !!(err && err.status === 404)
        if (missing) {
          const cached = app.globalData.activeReminder
          if (cached && String(cached.id) === String(id)) app.globalData.activeReminder = null
        }
        this.setData({
          item: null,
          loading: false,
          emptyReason: missing ? 'missing' : 'network'
        })
      })
  },

  fill(item) {
    const status = fmt.statusMeta(item.status)
    let planText = ''
    if (item.startDate) {
      planText = item.startDate + ' 起'
      if (item.durationDays) planText += '，共 ' + item.durationDays + ' 天'
      if (item.intervalDays) planText += '，每 ' + item.intervalDays + ' 天'
    }
    this.setData({
      item: Object.assign({}, item, {
        time: fmt.timeText(item.scheduledAt),
        date: fmt.dateText(item.scheduledAt),
        weekday: fmt.weekdayText(item.scheduledAt),
        statusText: status.text,
        statusCls: status.cls,
        postponedText: item.postponedUntil ? fmt.timeText(item.postponedUntil) : '',
        canPostpone: this.canPostpone(item),
        canConfirm: item.canRecord === true && (item.status === 'MISSED' ||
          item.status === 'PENDING' && (this.isPast(item) || fmt.canConfirmMedication(item.scheduledAt)))
      }),
      planText,
      loading: false,
      emptyReason: ''
    })
  },

  canPostpone(item) {
    if (!item.canRecord || item.status !== 'PENDING' || !(item.postponeRemaining > 0) || !item.warningAt) return false
    const time = value => new Date(String(value).replace(/-/g, '/').replace('T', ' ')).getTime()
    return Math.max(Date.now(), time(item.scheduledAt)) + 30 * 60000 <= time(item.warningAt)
  },

  isPast(item) {
    return !!item.scheduledAt && new Date(String(item.scheduledAt).replace(' ', 'T')).getTime() <= Date.now()
  },

  intakeInput(e) { this.setData({ [e.currentTarget.dataset.field]: e.detail.value }) },

  intakeFields() {
    const { actualQuantity, actualUnit } = this.data
    if (!/^[0-9]+(?:\.[0-9]{1,2})?$/.test(actualQuantity) || !(Number(actualQuantity) > 0) || !actualUnit.trim()) {
      wx.showToast({ title: '请填写实际服用量和单位', icon: 'none' })
      return null
    }
    return { actualQuantity: Number(actualQuantity), actualUnit: actualUnit.trim() }
  },

  correctIntake() {
    if (this.data.busy) return
    const intake = this.intakeFields()
    if (intake) this.saveIntakeCorrection(intake)
  },

  undoIntake() {
    if (this.data.busy) return
    wx.showModal({ title: '撤销本次服用记录', content: '将撤销这条记录并返还本次实际扣除的库存。',
      confirmText: '确认撤销', success: result => { if (result.confirm) this.saveIntakeCorrection({ undo: true }) } })
  },

  async saveIntakeCorrection(data) {
    if (this.data.busy || !this.data.item || !this.data.item.canCorrect) return
    this.setData({ busy: true })
    try {
      await api.correctIntake(this.data.item.id, data)
      this.setData({ actualQuantity: '', actualUnit: '' })
      await this.refresh(this.data.item.id)
      wx.showToast({ title: '记录已更新', icon: 'success' })
    } catch (error) {
      // 通用请求层显示业务错误。
    } finally {
      this.setData({ busy: false })
    }
  },

  act(e) {
    const action = e.currentTarget.dataset.action
    const item = this.data.item
    if (!item || !item.canRecord || this.data.busy) return
    if (action === 'POSTPONED' && !this.canPostpone(item)) {
      return wx.showToast({ title: '已达次数上限或超过预警时间', icon: 'none' })
    }
    if (action === 'TAKEN' && !item.canConfirm) return

    const isMakeup = action === 'TAKEN' && (item.status === 'MISSED' || this.isPast(item))
    const copy = {
      TAKEN: {
        title: isMakeup ? '补记已服药' : '确认服药',
        content: this.data.actualQuantity ? '确认按填写的实际服用量记录？' : '确认这一剂已按计划剂量服用？若剂量不同，请先填写实际服用量和单位。',
        ok: '已服用'
      },
      POSTPONED: { title: '延后提醒', content: '延后 30 分钟。延后不会改变计划剂量，也不会自动补服。', ok: '延后' },
      SKIPPED: { title: '跳过本次', content: '将本次标记为跳过，不扣库存。', ok: '确认跳过' },
      MISSED: { title: '标记漏服', content: '确认这一剂漏服？系统不会自动建议补服，请按用药计划处理，或咨询医师、药师。', ok: '确认漏服' }
    }[action]

    wx.showModal({
      title: copy.title,
      content: [item.profileName, item.medicineName, copy.content].filter(Boolean).join(' · '),
      confirmText: copy.ok,
      success: (res) => {
        if (!res.confirm || this.data.busy || this.data.item !== item) return
        const extra = isMakeup ? { note: '补录服用记录' } : {}
        if (action === 'TAKEN' && (this.data.actualQuantity || this.data.actualUnit)) {
          const intake = this.intakeFields()
          if (!intake) return
          Object.assign(extra, intake)
        }
        // 确认/补记服药时，额度不足则在这一点击里顺带补一次微信订阅授权；不阻断记录提交
        if (action === 'TAKEN') subscribe.topUpIfLow(this.channels)
        this.setData({ busy: true })
        api.reminderAction(item.id, action, extra)
          .then(() => {
            wx.showToast({ title: '已记录', icon: 'success' })
            // 导航与播放器解耦。切页、停止播报或打开设置本身都不能触发返回。
            const reading = action === 'TAKEN' && require('../../utils/care-speech').feedback(this, 'saved')
            setTimeout(() => {
              if (this.careVisible && this.data.item === item) wx.navigateBack()
            }, reading ? 3500 : 600)
          })
          .catch(() => { this.setData({ busy: false }); this.refresh(item.id) })
      }
    })
  },

  /**
   * 微信不允许小程序直接创建系统闹钟，但官方提供「添加到手机日历」能力。
   * 这里把当前这一剂写成带 0 分钟提醒的日程；低版本微信降级为手动添加提示。
   */
  addToCalendar() {
    const item = this.data.item
    if (!item || !item.scheduledAt) return
    const start = new Date(String(item.scheduledAt).replace(/-/g, '/').replace('T', ' '))
    const seconds = Math.floor(start.getTime() / 1000)
    if (!seconds || Number.isNaN(seconds)) {
      wx.showToast({ title: '时间格式不支持', icon: 'none' })
      return
    }
    if (typeof wx.addPhoneCalendar !== 'function') {
      wx.showModal({
        title: '当前微信版本不支持',
        content: '请打开手机日历，按本次提醒的日期和时间手动添加。',
        showCancel: false
      })
      return
    }
    wx.addPhoneCalendar({
      title: '用药提醒：' + (item.medicineName || ''),
      description: (item.dosageText || '') + '（来自家庭用药提醒系统）',
      startTime: seconds,
      endTime: seconds + 300,
      alarm: true,
      alarmOffset: 0,
      success: () => wx.showToast({ title: '已添加到手机日历', icon: 'success' }),
      fail: () => wx.showModal({
        title: '未能添加到日历',
        content: '可以打开手机日历手动添加；请在系统设置里允许微信访问日历后重试。',
        showCancel: false
      })
    })
  },

  /** 空态出口：消息中心不是 tabBar 页，导航栈为空时用 reLaunch 兜底 */
  backToNotifications() {
    wx.navigateBack({
      fail: () => wx.reLaunch({ url: '/pages/notifications/notifications' })
    })
  },

  goRecords() {
    wx.navigateTo({ url: '/pages/records/records' })
  }
})
