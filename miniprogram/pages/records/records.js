const api = require('../../utils/api')
const fmt = require('../../utils/format')

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    list: [],
    total: 0,
    loading: true
  },

  onLoad(options) {
    this.profileId = (options && options.profileId) || ''
  },

  onShow() {
    if (!getApp().requireSession()) return
    this.load()
  },

  load() {
    return api
      .listRecords(this.profileId)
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
            actionText: action === 'MISSED' && item.actorRole === 'SYSTEM' ? '系统标记漏服' : fmt.recordActionText(action),
            actionCls: cls
          })
        })
        const first = list[0] || {}
        this.setData({
          list, total: list.length, loading: false,
          profileId: this.profileId || first.profileId || '', profileName: first.profileName || ''
        })
      })
      .catch(() => this.setData({ loading: false }))
  }
})
