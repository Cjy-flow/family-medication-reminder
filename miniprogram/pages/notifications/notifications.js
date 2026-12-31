const { important } = require('../../utils/care-notices')
const announcementRead = require('../../utils/announcement-read')
const badges = require('../../utils/inbox-badges')
const api = require('../../utils/api')

// 这些路径是 tabBar 页，必须用 switchTab 跳转；其它页面走 navigateTo
const TAB_PAGES = ['/pages/home/home', '/pages/reminders/reminders', '/pages/ai/ai', '/pages/profile/profile']

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    navTop: 80,
    list: [],
    unreadCount: 0,
    announcementUnread: 0,
    loading: true,
    loadError: false,
    busy: false,
    managing: false,
    selected: {},
    selectedCount: 0,
    selectableCount: 0,
    allSelected: false,
    hasSelectedRead: false,
    showScrollTop: false,
    scrollTopMode: 'top'
  },

  updateNavTop() {
    let info = {}
    let capsule
    try { info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync() } catch (_) {}
    try { capsule = wx.getMenuButtonBoundingClientRect() } catch (_) {}
    // 自定义导航预留状态栏和微信胶囊，操作行放在胶囊下方。
    const status = Math.max(info.statusBarHeight || 0, (info.safeArea || {}).top || 0)
    const navTop = capsule && capsule.bottom > status ? capsule.bottom + 4 : status + 48
    if (navTop !== this.data.navTop) this.setData({ navTop })
  },

  onResize() { this.updateNavTop() },

  goBack() {
    if (getCurrentPages().length > 1) wx.navigateBack()
    else wx.switchTab({ url: '/pages/home/home' })
  },

  onShow() {
    this.updateNavTop()
    this.openingAnnouncement = false
    const owner = announcementRead.accountId()
    if (this.owner && owner !== this.owner) {
      this.setData({ list: [], managing: false, busy: false, unreadCount: 0, announcementUnread: 0, ...selectionState({}, []) })
    }
    this.owner = owner
    // 每次进入都重新取一次列表：从提醒详情返回后已读状态要跟服务端一致
    this.load()
    this.loadAnnouncements()
  },

  onHide() {
    this.scrollAnimating = false
  },

  onUnload() {
    this.disposed = true
    this.loadSeq++
    this.noticeSeq++
    this.scrollAnimating = false
    this.currentScrollTop = 0
  },

  onPageScroll(e) {
    // 非顶部时持久显示「顶部」；点回顶部后保留「刚在看」，直到用户点它或再次手动滚动
    const scrollTop = Math.max(0, Number(e && e.scrollTop) || 0)
    this.currentScrollTop = scrollTop
    if (this.scrollAnimating) return
    this.syncScrollTopButton(scrollTop)
  },

  syncScrollTopButton(scrollTop) {
    const total = this.data.list.length
    if (this.data.managing || total < 5) {
      if (this.data.showScrollTop) this.setData({ showScrollTop: false })
      return
    }
    if (scrollTop > 0) {
      if (!this.data.showScrollTop || this.data.scrollTopMode !== 'top') {
        this.setData({ showScrollTop: true, scrollTopMode: 'top' })
      }
      return
    }
    // 已在顶部：只有「刚在看」状态才继续显示，方便回到刚才浏览的位置
    if (this.data.scrollTopMode === 'seen') {
      if (!this.data.showScrollTop) this.setData({ showScrollTop: true })
    } else if (this.data.showScrollTop) {
      this.setData({ showScrollTop: false })
    }
  },

  scrollTopTap() {
    if (this.scrollAnimating) return
    if (this.data.scrollTopMode === 'seen') this.backToSeen()
    else this.scrollToTop()
  },

  scrollToTop() {
    if (this.data.managing) return
    const total = this.data.list.length
    if (total < 5) return
    const from = Math.max(0, Number(this.currentScrollTop) || 0)
    if (from <= 0) return
    this.lastSeenScrollTop = from
    this.currentScrollTop = 0
    this.scrollAnimating = true
    this.setData({ showScrollTop: true, scrollTopMode: 'seen' })
    if (typeof wx.pageScrollTo === 'function') {
      wx.pageScrollTo({ scrollTop: 0, duration: 280 })
    }
    // 平滑滚动期间忽略 onPageScroll，滚完再锁定「刚在看」状态；不依赖回调触发时机
    setTimeout(() => {
      if (!this.scrollAnimating) return
      this.scrollAnimating = false
      if (this.data.managing) {
        if (this.data.showScrollTop) this.setData({ showScrollTop: false })
        return
      }
      if (!this.data.showScrollTop || this.data.scrollTopMode !== 'seen') {
        this.setData({ showScrollTop: true, scrollTopMode: 'seen' })
      }
    }, 320)
  },

  backToSeen() {
    if (this.data.managing) return
    const target = Math.max(0, Number(this.lastSeenScrollTop) || 0)
    if (target <= 0) {
      this.setData({ showScrollTop: false, scrollTopMode: 'top' })
      return
    }
    this.currentScrollTop = target
    this.scrollAnimating = true
    if (typeof wx.pageScrollTo === 'function') {
      wx.pageScrollTo({ scrollTop: target, duration: 280 })
    }
    // 滚回原位置期间保持「刚在看」，滚动完成后恢复为「顶部」
    setTimeout(() => {
      if (!this.scrollAnimating) return
      this.scrollAnimating = false
      if (this.data.managing) return
      if (!this.data.showScrollTop || this.data.scrollTopMode !== 'top') {
        this.setData({ showScrollTop: true, scrollTopMode: 'top' })
      }
    }, 320)
  },

  onPullDownRefresh() {
    Promise.all([this.load(), this.loadAnnouncements()]).then(() => wx.stopPullDownRefresh())
  },

  applyList(list, unreadCount, selected) {
    const originalOrder = list.map((_, i) => i)
    const priorityOrder = originalOrder.slice().sort((a, b) => Number(list[b].priority) - Number(list[a].priority) || a - b)
    this.setData({
      originalOrder, priorityOrder, list, unreadCount, loading: false, loadError: false,
      ...selectionState(this.data.managing ? selected : {}, list)
    })
    badges.publish(unreadCount, list.filter(item => item.priority).length)
    this.syncScrollTopButton(this.currentScrollTop || 0)
  },

  async load(refreshAfterWrite = false) {
    if (this.data.busy && refreshAfterWrite !== true) return
    const seq = this.loadSeq = (this.loadSeq || 0) + 1
    const owner = announcementRead.accountId()
    if (!this.data.list.length && !refreshAfterWrite) this.setData({ loading: true, loadError: false })
    try {
      const page = await api.getNotifications()
      if (seq !== this.loadSeq || owner !== announcementRead.accountId()) return
      const rows = Array.isArray(page) ? page : page.items
      const list = rows.map(item => ({
        ...item, selKey: 'm:' + item.id, priority: important(item),
        timeText: formatTime(item.createdAt), unread: !item.read,
        actionText: /^\/pages\/(family|plan-code)\//.test(item.link || '') ? '去处理 ›' : ''
      }))
      this.applyList(list, Number.isInteger(page.unreadCount) ? page.unreadCount : list.filter(n => n.unread).length,
        this.data.selected)
    } catch {
      if (seq === this.loadSeq) this.setData({ loading: false, loadError: true })
    }
  },

  retry() {
    this.load()
    this.loadAnnouncements()
  },

  async loadAnnouncements() {
    const seq = this.noticeSeq = (this.noticeSeq || 0) + 1
    try {
      const rows = await api.getAnnouncements()
      if (seq === this.noticeSeq) this.setData({ announcementUnread: announcementRead.unreadCount(rows) })
    } catch {
      // 公告服务暂不可用时仍可管理个人消息，公告中心内提供重试。
      if (seq === this.noticeSeq) this.setData({ announcementUnread: 0 })
    }
  },

  openAnnouncements() {
    if (this.openingAnnouncement || this.data.managing) return
    this.openingAnnouncement = true
    wx.navigateTo({
      url: '/pages/announcements/announcements',
      fail: () => {
        this.openingAnnouncement = false
        wx.showToast({ title: '公告中心打开失败，请重试', icon: 'none' })
      }
    })
  },

  enterManage() {
    if (this.data.busy || this.data.managing) return
    this.scrollAnimating = false
    this.setData({ managing: true, showScrollTop: false, scrollTopMode: 'top', ...selectionState({}, this.data.list) })
  },

  exitManage() {
    if (this.data.busy) return
    this.setData({ managing: false, ...selectionState({}, this.data.list) })
    this.syncScrollTopButton(this.currentScrollTop || 0)
  },

  toggleKey(key) {
    if (!this.data.managing || this.data.busy || !key) return
    const selected = { ...this.data.selected, [key]: !this.data.selected[key] }
    this.setData(selectionState(selected, this.data.list))
  },

  toggleSelectAll() {
    if (!this.data.managing || this.data.busy) return
    const selected = {}
    if (!this.data.allSelected) this.data.list.forEach(n => { selected[n.selKey] = true })
    this.setData(selectionState(selected, this.data.list))
  },

  markSelectedUnread() {
    if (!this.data.managing || !this.data.hasSelectedRead) return
    const ids = this.data.list.filter(n => this.data.selected[n.selKey]).map(n => n.id)
    return this.mutate('unread', ids, '已标记未读')
  },

  deleteSelected() {
    if (this.data.busy || !this.data.managing || !this.data.selectedCount) return
    const ids = this.data.list.filter(n => this.data.selected[n.selKey]).map(n => n.id)
    this.loadSeq = (this.loadSeq || 0) + 1
    const owner = announcementRead.accountId()
    this.setData({ busy: true })
    wx.showModal({
      title: '确定删除选中的' + ids.length + '条消息？',
      content: '仅移除这些消息。待处理的申请和计划仍可在「家庭照护」中查看，业务预警不受影响。',
      confirmText: '删除', confirmColor: '#be303b',
      success: result => {
        if (this.disposed || owner !== announcementRead.accountId()) return
        this.setData({ busy: false })
        if (result.confirm) return this.mutate('delete', ids, '消息已删除')
      },
      fail: () => {
        if (this.disposed || owner !== announcementRead.accountId()) return
        this.setData({ busy: false })
        wx.showToast({ title: '操作失败，请重试', icon: 'none' })
      }
    })
  },

  /* ---------- 长按单条：弹出已读/未读切换 ---------- */

  longpressMessage(e) {
    if (this.data.busy || this.data.managing) return
    const id = e && e.currentTarget && e.currentTarget.dataset && e.currentTarget.dataset.id
    const item = this.data.list.find((n) => n.id === id)
    if (!id || !item) return
    // 长按松手后微信有时仍会触发 tap，短时间屏蔽一次点击，避免弹出菜单后又跳详情
    this.suppressTapUntil = Date.now() + 800
    const wasUnread = !!item.unread
    wx.showActionSheet({
      itemList: [wasUnread ? '标为已读' : '标为未读'],
      itemColor: '#2B7DE9',
      success: (res) => {
        if (!res || res.tapIndex !== 0) return
        if (wasUnread) this.markOne(id, true)
        else this.markOneUnread(id, true)
      },
      fail: () => {}
    })
  },

  /** 点整条：管理模式下勾选，否则先标已读，再按 body/link 决定跳详情、弹正文还是什么都不做 */
  openDetail(e) {
    if (this.data.busy) return
    const id = e.currentTarget.dataset.id
    if (this.data.managing) {
      this.toggleKey(e.currentTarget.dataset.key || ('m:' + id))
      return
    }
    if (this.suppressTapUntil && Date.now() < this.suppressTapUntil) {
      this.suppressTapUntil = 0
      return
    }
    const item = this.data.list.find((n) => n.id === id)
    if (!item) return
    if (item.unread) this.markOne(id)
    if (item.link && this.navigateByLink(item.link)) return
    // 链接缺失或指向未知位置时不吞掉消息：至少把正文弹出来
    if (item.body) wx.showModal({ title: item.title, content: item.body, showCancel: false })
  },

  /** 单条"标为已读"，catchtap 阻止冒泡到 openDetail 再跳页 */
  markReadTap(e) {
    if (this.data.managing) return
    const id = e.currentTarget.dataset.id
    const item = this.data.list.find((n) => n.id === id)
    if (!id || !item || !item.unread) return
    this.markOne(id)
  },

  markOne(id, notify) {
    return this.mutate('read', [id], notify ? '已标为已读' : '')
  },

  markOneUnread(id, notify) {
    return this.mutate('unread', [id], notify ? '已标记未读' : '')
  },

  markAllRead() {
    if (this.data.loading) return
    if (!this.data.managing) return this.mutate('all', [], '全部消息已读')
  },

  async mutate(action, ids, title) {
    if (this.data.busy || this.disposed || (action !== 'all' && !ids.length)) return
    const owner = announcementRead.accountId()
    if (this.owner && owner !== this.owner) return
    this.loadSeq = (this.loadSeq || 0) + 1
    this.setData({ busy: true })
    try {
      const operations = {
        read: () => api.markNotificationRead(ids[0]),
        all: () => api.markAllNotificationsRead(),
        unread: () => api.markNotificationsUnread(ids),
        delete: () => api.deleteNotifications(ids)
      }
      const response = await operations[action]()
      if (this.disposed || owner !== announcementRead.accountId()) return
      if (!response || !Number.isInteger(response.unreadCount)) throw new Error('缺少未读数')
      const changed = new Set(ids)
      const list = this.data.list.filter(n => action !== 'delete' || !changed.has(n.id)).map(n => {
        if (action !== 'all' && !changed.has(n.id)) return n
        const next = { ...n, read: action !== 'unread', unread: action === 'unread' }
        next.priority = important(next)
        return next
      })
      // 写成功后立即同步角标。全读及删除再刷新，补齐服务端最新一页。
      this.applyList(list, response.unreadCount, {})
      if (title) wx.showToast({ title, icon: 'success' })
      if (action === 'all' || action === 'delete') await this.load(true)
    } catch {
      if (!this.disposed && owner === announcementRead.accountId()) wx.showToast({ title: '操作失败，请重试', icon: 'none' })
    } finally {
      if (!this.disposed && owner === announcementRead.accountId()) this.setData({ busy: false, loading: false })
    }
  },

  /** 返回 true 表示已导航，false 交给调用方兜底（弹正文），避免点了没反应 */
  navigateByLink(link) {
    const path = String(link || '').trim()
    if (path === '/guardian-consents') {
      wx.navigateTo({ url: '/pages/age-protection/age-protection' })
      return true
    }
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

function selectionState(selected, list) {
  const clean = {}
  const rows = list.filter(item => selected[item.selKey])
  rows.forEach(item => { clean[item.selKey] = true })
  return {
    selected: clean, selectedCount: rows.length, selectableCount: list.length,
    allSelected: list.length > 0 && rows.length === list.length,
    hasSelectedRead: rows.some(item => !item.unread)
  }
}

function formatTime(value) {
  if (!value) return ''
  const text = String(value).replace('T', ' ').replace(/\.\d+Z?$/, '')
  return text.length >= 16 ? text.slice(5, 16) : text
}