const api = require('../../utils/api')
const fmt = require('../../utils/format')

Page({
  data: {
    item: null,
    planText: '',
    loading: true,
    busy: false
  },

  onLoad(query) {
    const cached = wx.getStorageSync('activeReminder')
    if (cached && String(cached.id) === String(query.id)) {
      this.fill(cached)
    }
    this.refresh(query.id)
  },

  refresh(id) {
    return api
      .listReminders('')
      .then((rows) => {
        const item = (rows || []).find((row) => String(row.id) === String(id))
        if (item) {
          this.fill(item)
          wx.setStorageSync('activeReminder', item)
        }
        this.setData({ loading: false })
      })
      .catch(() => this.setData({ loading: false }))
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
        postponedText: item.postponedUntil ? fmt.timeText(item.postponedUntil) : ''
      }),
      planText,
      loading: false
    })
  },

  act(e) {
    const action = e.currentTarget.dataset.action
    const item = this.data.item
    if (!item || this.data.busy) return

    const copy = {
      TAKEN: { title: '确认服药', content: '确认这一剂已按时服用？确认后写入不可覆盖的服药记录。', ok: '已服用' },
      POSTPONED: { title: '延后提醒', content: '延后 30 分钟。延后不会改变计划剂量，也不会自动补服。', ok: '延后' },
      MISSED: { title: '标记漏服', content: '确认这一剂漏服？系统不会自动建议补服，请按用药计划处理，或咨询医师、药师。', ok: '确认漏服' }
    }[action]

    wx.showModal({
      title: copy.title,
      content: copy.content,
      confirmText: copy.ok,
      success: (res) => {
        if (!res.confirm) return
        this.setData({ busy: true })
        const extra = action === 'POSTPONED' ? { missedMinutes: 120 } : {}
        api.reminderAction(item.id, action, extra)
          .then(() => {
            wx.showToast({ title: '已记录', icon: 'success' })
            setTimeout(() => wx.navigateBack(), 600)
          })
          .catch(() => this.setData({ busy: false }))
      }
    })
  }
})
