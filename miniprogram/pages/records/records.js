const api = require('../../utils/api')
const fmt = require('../../utils/format')

Page({
  data: {
    list: [],
    total: 0,
    loading: true
  },

  onShow() {
    if (!wx.getStorageSync('token')) {
      wx.reLaunch({ url: '/pages/login/login' })
      return
    }
    this.load()
  },

  load() {
    return api
      .listRecords()
      .then((rows) => {
        let lastDate = ''
        const list = (rows || []).map((item) => {
          const date = fmt.dateText(item.actualAt)
          const showDate = date !== lastDate
          lastDate = date
          const action = item.action
          const cls = action === 'TAKEN' ? 'tag--green'
            : action === 'MISSED' ? 'tag--red'
              : action === 'SKIPPED' ? 'tag--gray' : 'tag--orange'
          return Object.assign({}, item, {
            date,
            showDate,
            time: fmt.timeText(item.actualAt),
            actionText: fmt.recordActionText(action),
            actionCls: cls
          })
        })
        this.setData({ list, total: list.length, loading: false })
      })
      .catch(() => this.setData({ loading: false }))
  }
})
