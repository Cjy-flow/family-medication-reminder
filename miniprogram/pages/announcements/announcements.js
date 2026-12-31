const api = require('../../utils/api')
const announcementRead = require('../../utils/announcement-read')

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: { announcements: [], state: 'loading' },

  onShow() {
    this.opening = false
    if (getApp().requireSession()) return this.loadAnnouncements()
  },

  onPullDownRefresh() {
    return this.loadAnnouncements().finally(() => wx.stopPullDownRefresh())
  },

  onUnload() {
    this.seq++
  },

  async loadAnnouncements() {
    const seq = this.seq = (this.seq || 0) + 1
    const owner = announcementRead.accountId()
    this.setData({ state: 'loading', announcements: [] })
    try {
      const rows = await api.getAnnouncements()
      if (seq !== this.seq || owner !== announcementRead.accountId()) return
      if (!Array.isArray(rows)) throw new Error('公告数据格式错误')
      const announcements = announcementRead.withState(rows).map(row => {
        const chars = Array.from(String(row.content || '').trim().replace(/\s+/g, ' '))
        return {
          id: row.id, title: row.title, unread: row.unread,
          summary: chars.slice(0, 72).join('') + (chars.length > 72 ? '…' : ''),
          timeText: String(row.publishedAt || '').replace('T', ' ').slice(0, 16)
        }
      })
      this.setData({ announcements, state: 'ready' })
    } catch {
      if (seq === this.seq) this.setData({ state: 'error', announcements: [] })
    }
  },

  openAnnouncement(e) {
    if (this.opening || Date.now() < this.suppressTapUntil) return
    const id = e.currentTarget.dataset.id
    if (!this.data.announcements.some(row => row.id === id)) return
    this.opening = true
    wx.navigateTo({
      url: '/pages/announcement-detail/announcement-detail?id=' + encodeURIComponent(id),
      fail: () => {
        this.opening = false
        wx.showToast({ title: '公告打开失败，请重试', icon: 'none' })
      }
    })
  },

  longpressAnnouncement(e) {
    const row = this.data.announcements.find(item => item.id === e.currentTarget.dataset.id)
    if (!row || this.opening) return
    const seq = this.seq
    const owner = announcementRead.accountId()
    this.suppressTapUntil = Date.now() + 800
    wx.showActionSheet({
      itemList: [row.unread ? '标为已读' : '标为未读'],
      success: ({ tapIndex }) => {
        if (tapIndex !== 0 || seq !== this.seq || owner !== announcementRead.accountId()) return
        if (row.unread) announcementRead.markRead(row.id)
        else announcementRead.markUnread(row.id)
        this.setData({ announcements: announcementRead.withState(this.data.announcements) })
      }
    })
  }
})
