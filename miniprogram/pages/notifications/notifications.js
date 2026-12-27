const api = require('../../utils/api')

// 这些路径是 tabBar 页，必须用 switchTab 跳转；其它页面走 navigateTo
const TAB_PAGES = ['/pages/home/home', '/pages/reminders/reminders', '/pages/ai/ai', '/pages/profile/profile']

Page({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    list: [],
    unreadCount: 0,
    loading: true,
    loadError: false,
    busy: false
  },

  onShow() {
    // 每次进入都重新取一次列表：从提醒详情返回后已读状态要跟服务端一致
    this.load()
  },

  onPullDownRefresh() {
    this.load().then(() => wx.stopPullDownRefresh())
  },

  load() {
    this.setData({ loading: true, loadError: false })
    return api.getNotifications()
      .then((page) => {
        const raw = page && Array.isArray(page.items)
          ? page.items
          : (Array.isArray(page) ? page : [])
        const list = raw.map((item) => Object.assign({}, item, {
          timeText: formatTime(item.createdAt),
          unread: !item.read,
          // 照护申请这类消息点开就能办，给出可操作的提示，避免用户以为只是通知
          actionText: item.link && String(item.link).indexOf('/pages/family/family') === 0 ? '去处理 ›' : ''
        }))
        const unreadCount = page && typeof page.unreadCount === 'number'
          ? page.unreadCount
          : list.filter((item) => item.unread).length
        this.setData({ list, unreadCount, loading: false, loadError: false })
      })
      .catch((err) => {
        console.error('[消息中心] 加载失败', err)
        this.setData({ loading: false, loadError: true })
      })
  },

  retry() {
    this.load()
  },

  /** 点整条：先标已读，再按 body/link 决定跳详情、弹正文还是什么都不做 */
  openDetail(e) {
    const id = e.currentTarget.dataset.id
    const item = this.data.list.find((n) => n.id === id)
    if (!item) return
    if (item.unread) this.markOne(id)
    if (item.link && this.navigateByLink(item.link)) return
    // 链接缺失或指向未知位置时不吞掉消息：至少把正文弹出来
    if (item.body) wx.showModal({ title: item.title, content: item.body, showCancel: false })
  },

  /** 单条"标为已读"，catchtap 阻止冒泡到 openDetail 再跳页 */
  markReadTap(e) {
    const id = e.currentTarget.dataset.id
    const item = this.data.list.find((n) => n.id === id)
    if (!id || !item || !item.unread) return
    this.markOne(id)
  },

  markOne(id) {
    if (this.data.busy) return Promise.resolve()
    this.setData({ busy: true })
    return api.markNotificationRead(id)
      .then((res) => {
        const list = this.data.list.map((n) => n.id === id
          ? Object.assign({}, n, { read: true, unread: false })
          : n)
        const unreadCount = res && typeof res.unreadCount === 'number'
          ? res.unreadCount
          : Math.max(0, this.data.unreadCount - 1)
        this.setData({ list, unreadCount, busy: false })
      })
      .catch((err) => {
        console.error('[消息中心] 标记已读失败', err)
        this.setData({ busy: false })
      })
  },

  markAllRead() {
    if (this.data.busy || !this.data.unreadCount) return
    this.setData({ busy: true })
    api.markAllNotificationsRead()
      .then((res) => {
        const list = this.data.list.map((n) => Object.assign({}, n, { read: true, unread: false }))
        const unreadCount = res && typeof res.unreadCount === 'number' ? res.unreadCount : 0
        this.setData({ list, unreadCount, busy: false })
        wx.showToast({ title: '已全部标为已读', icon: 'success' })
      })
      .catch((err) => {
        console.error('[消息中心] 全部已读失败', err)
        this.setData({ busy: false })
      })
  },

  /** 返回 true 表示已导航，false 交给调用方兜底（弹正文），避免点了没反应 */
  navigateByLink(link) {
    const path = String(link || '').trim()
    if (path.indexOf('/pages/') === 0) {
      const target = path.split('?')[0]
      const url = TAB_PAGES.indexOf(target) >= 0 ? 'switchTab' : 'navigateTo'
      wx[url]({ url: path })
      return true
    }
    // 家庭与照护：照护申请、审批结果都落在这一页
    if (path === '/family' || path.indexOf('/family') === 0) {
      wx.navigateTo({ url: '/pages/family/family' })
      return true
    }
    // 后端消息里的 link 形如 /reminders/{taskId}；映射到小程序的提醒详情页
    const match = path.match(/^\/reminders\/([^/?]+)$/)
    if (match && match[1] !== 'plans') {
      wx.navigateTo({ url: '/pages/reminder-detail/reminder-detail?id=' + encodeURIComponent(match[1]) })
      return true
    }
    if (path.indexOf('/reminders') === 0 || path.indexOf('/records') === 0) {
      wx.navigateTo({ url: '/pages/records/records' })
      return true
    }
    return false
  }
})

function formatTime(value) {
  if (!value) return ''
  const text = String(value).replace('T', ' ').replace(/\.\d+Z?$/, '')
  return text.length >= 16 ? text.slice(5, 16) : text
}
