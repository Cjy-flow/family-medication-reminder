const api = require('../../utils/api')
const announcementRead = require('../../utils/announcement-read')

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: { state: 'loading', notice: null },

  onLoad(options) {
    this.noticeId = options.id
    this.loadSeq = 0
  },

  onShow() {
    this.load()
  },

  onPullDownRefresh() {
    this.load().finally(() => wx.stopPullDownRefresh())
  },

  onUnload() {
    this.loadSeq++
  },

  async load() {
    const seq = ++this.loadSeq
    if (!getApp().requireSession()) return
    if (!this.noticeId) {
      this.setData({ state: 'missing', notice: null })
      return
    }
    this.setData({ state: 'loading', notice: null })
    try {
      // 复用登录用户的已发布列表，按 ID 核对，避免打开下架公告的旧正文。
      const rows = await api.getAnnouncements()
      if (seq !== this.loadSeq) return
      if (!Array.isArray(rows)) throw new Error('公告数据格式错误')
      const item = rows.find(row => row.id === this.noticeId)
      if (!item) {
        this.setData({ state: 'missing' })
        return
      }
      announcementRead.markRead(item.id)
      this.setData({
        state: 'ready',
        notice: {
          title: item.title,
          timeText: (item.publishedAt || '').replace('T', ' ').slice(0, 16),
          salutation: item.salutation || '',
          signature: item.signature || '',
          signDate: item.signDate || '',
          content: item.content
        }
      })
    } catch {
      if (seq === this.loadSeq) this.setData({ state: 'error' })
    }
  }
})
