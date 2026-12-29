const { important } = require('../../utils/care-notices')
const announcementRead = require('../../utils/announcement-read')
const api = require('../../utils/api')

// 这些路径是 tabBar 页，必须用 switchTab 跳转；其它页面走 navigateTo
const TAB_PAGES = ['/pages/home/home', '/pages/reminders/reminders', '/pages/ai/ai', '/pages/profile/profile']

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    list: [],
    announcements: [],
    unreadCount: 0,
    announcementUnread: 0,
    totalUnread: 0,
    noticeError: false,
    loading: true,
    loadError: false,
    busy: false,
    managing: false,
    selected: {},
    selectedCount: 0,
    selectableCount: 0,
    allSelected: false,
    hasSelectedRead: false,
    hasSelectedUnread: false,
    showScrollTop: false,
    scrollTopMode: 'top'
  },

  onShow() {
    this.openingAnnouncement = false
    // 每次进入都重新取一次列表：从提醒详情返回后已读状态要跟服务端一致
    this.load()
    this.loadAnnouncements()
  },

  onHide() {
    this.scrollAnimating = false
  },

  onUnload() {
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
    const total = (this.data.list || []).length + (this.data.announcements || []).length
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
    const total = (this.data.list || []).length + (this.data.announcements || []).length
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

  load() {
    this.setData({ loading: true, loadError: false })
    return api.getNotifications()
      .then((page) => {
        const raw = page && Array.isArray(page.items)
          ? page.items
          : (Array.isArray(page) ? page : [])
        const list = raw.map((item) => Object.assign({}, item, {
          selKey: 'm:' + item.id,
          priority: important(item),
          timeText: formatTime(item.createdAt),
          unread: !item.read,
          // 照护申请这类消息点开就能办，给出可操作的提示，避免用户以为只是通知
          actionText: item.link && String(item.link).indexOf('/pages/family/family') === 0 ? '去处理 ›' : ''
        }))
        const unreadCount = page && typeof page.unreadCount === 'number'
          ? page.unreadCount
          : list.filter((item) => item.unread).length
        const priorityOrder = list.map((_, i) => i).sort((a, b) => Number(list[b].priority) - Number(list[a].priority) || a - b)
        const next = {
          originalOrder: list.map((_, i) => i), priorityOrder, list, unreadCount, loading: false, loadError: false,
          totalUnread: unreadCount + (this.data.announcementUnread || 0),
          ...selectionState(this.data.managing ? this.data.selected : {}, list, this.data.announcements)
        }
        this.setData(next)
        this.syncScrollTopButton(this.currentScrollTop || 0)
      })
      .catch((err) => {
        console.error('[消息中心] 加载失败', err)
        this.setData({ loading: false, loadError: true })
      })
  },

  retry() {
    this.load()
    this.loadAnnouncements()
  },

  loadAnnouncements() {
    const seq = this.noticeSeq = (this.noticeSeq || 0) + 1
    this.setData({ noticeError: false })
    return api.getAnnouncements()
      .then((rows) => {
        if (seq !== this.noticeSeq) return
        const announcements = announcementRead.withState(rows).map(item => ({
          id: item.id,
          selKey: 'a:' + item.id,
          title: item.title,
          timeText: formatTime(item.publishedAt),
          unread: item.unread
        }))
        const announcementUnread = announcements.filter(item => item.unread).length
        this.setData({
          announcements, announcementUnread, noticeError: false,
          totalUnread: (this.data.unreadCount || 0) + announcementUnread,
          ...selectionState(this.data.managing ? this.data.selected : {}, this.data.list, announcements)
        })
        this.syncScrollTopButton(this.currentScrollTop || 0)
      })
      .catch((err) => {
        console.error('[消息中心] 公告加载失败', err)
        if (seq === this.noticeSeq) this.setData({
          announcements: [], announcementUnread: 0, noticeError: true,
          totalUnread: this.data.unreadCount || 0,
          ...selectionState(this.data.managing ? this.data.selected : {}, this.data.list, [])
        })
      })
  },

  /* ---------- 消息管理：多选、全选、批量已读/未读 ---------- */

  enterManage() {
    if (this.data.managing || (!this.data.list.length && !this.data.announcements.length)) return
    this.scrollAnimating = false
    this.setData({
      managing: true,
      showScrollTop: false,
      scrollTopMode: 'top',
      ...selectionState({}, this.data.list, this.data.announcements)
    })
  },

  exitManage() {
    if (this.data.busy || !this.data.managing) return
    this.setData({
      managing: false,
      ...selectionState({}, this.data.list, this.data.announcements)
    })
    this.syncScrollTopButton(this.currentScrollTop || 0)
  },

  toggleSelect(e) {
    const key = e && e.currentTarget && e.currentTarget.dataset && e.currentTarget.dataset.key
    this.toggleKey(key)
  },

  toggleKey(key) {
    if (!this.data.managing || !key) return
    const selected = Object.assign({}, this.data.selected)
    if (selected[key]) delete selected[key]
    else selected[key] = true
    this.setData(selectionState(selected, this.data.list, this.data.announcements))
  },

  toggleSelectAll() {
    if (!this.data.managing) return
    const selected = {}
    if (!this.data.allSelected) {
      this.data.announcements.forEach(item => { if (item.id) selected[item.selKey || ('a:' + item.id)] = true })
      this.data.list.forEach(item => { if (item.id) selected[item.selKey || ('m:' + item.id)] = true })
    }
    this.setData(selectionState(selected, this.data.list, this.data.announcements))
  },

  selectedByState(state) {
    const selected = this.data.selected || {}
    const announcementIds = []
    const messageIds = []
    const match = (item) => state === 'unread' ? !!item.unread : !item.unread
    this.data.announcements.forEach((item) => {
      if (item && item.id && selected[item.selKey || ('a:' + item.id)] && match(item)) announcementIds.push(item.id)
    })
    this.data.list.forEach((item) => {
      if (item && item.id && selected[item.selKey || ('m:' + item.id)] && match(item)) messageIds.push(item.id)
    })
    return { announcementIds, messageIds }
  },

  async markSelectedRead() {
    if (this.data.busy || !this.data.hasSelectedUnread) return
    const { announcementIds, messageIds } = this.selectedByState('unread')
    if (!announcementIds.length && !messageIds.length) return
    this.setData({ busy: true })
    try {
      let unreadCount = this.data.unreadCount
      if (messageIds.length) {
        const res = await api.markNotificationsRead(messageIds)
        const changed = messageIds.length
        unreadCount = res && typeof res.unreadCount === 'number'
          ? res.unreadCount
          : Math.max(0, this.data.unreadCount - changed)
      }
      if (announcementIds.length) announcementRead.markReadMany(announcementIds)
      const messageSet = new Set(messageIds)
      const announcementSet = new Set(announcementIds)
      const list = this.data.list.map(n => messageSet.has(n.id)
        ? Object.assign({}, n, { read: true, unread: false })
        : n)
      const announcements = this.data.announcements.map(n => announcementSet.has(n.id)
        ? Object.assign({}, n, { unread: false })
        : n)
      const announcementUnread = announcements.filter(n => n.unread).length
      this.setData({
        list, unreadCount, announcements, announcementUnread,
        totalUnread: unreadCount + announcementUnread, busy: false,
        ...selectionState({}, list, announcements)
      })
      wx.showToast({ title: '已标为已读', icon: 'success' })
    } catch (err) {
      console.error('[消息中心] 批量标为已读失败', err)
      this.setData({ busy: false })
      wx.showToast({ title: '操作失败，请重试', icon: 'none' })
    }
  },

  async markSelectedUnread() {
    if (this.data.busy || !this.data.hasSelectedRead) return
    const { announcementIds, messageIds } = this.selectedByState('read')
    if (!announcementIds.length && !messageIds.length) return
    this.setData({ busy: true })
    try {
      let unreadCount = this.data.unreadCount
      if (messageIds.length) {
        const res = await api.markNotificationsUnread(messageIds)
        unreadCount = res && typeof res.unreadCount === 'number'
          ? res.unreadCount
          : this.data.unreadCount + messageIds.length
      }
      if (announcementIds.length) announcementRead.markUnreadMany(announcementIds)
      const messageSet = new Set(messageIds)
      const announcementSet = new Set(announcementIds)
      const list = this.data.list.map(n => messageSet.has(n.id)
        ? Object.assign({}, n, { read: false, unread: true })
        : n)
      const announcements = this.data.announcements.map(n => announcementSet.has(n.id)
        ? Object.assign({}, n, { unread: true })
        : n)
      const announcementUnread = announcements.filter(n => n.unread).length
      this.setData({
        list, unreadCount, announcements, announcementUnread,
        totalUnread: unreadCount + announcementUnread, busy: false,
        ...selectionState({}, list, announcements)
      })
      wx.showToast({ title: '已标为未读', icon: 'success' })
    } catch (err) {
      console.error('[消息中心] 批量标为未读失败', err)
      this.setData({ busy: false })
      wx.showToast({ title: '操作失败，请重试', icon: 'none' })
    }
  },

  /* ---------- 长按单条：弹出已读/未读切换 ---------- */

  longpressMessage(e) {
    if (this.data.managing) return
    const id = e && e.currentTarget && e.currentTarget.dataset && e.currentTarget.dataset.id
    const item = this.data.list.find((n) => n.id === id)
    if (!id || !item) return
    // 长按松手后微信有时仍会触发 tap，短时间屏蔽一次点击，避免弹出菜单后又跳详情
    this.suppressTapUntil = Date.now() + 800
    const wasUnread = !!item.unread
    wx.showActionSheet({
      itemList: [wasUnread ? '标为已读' : '标为未读'],
      itemColor: '#2f7bf6',
      success: (res) => {
        if (!res || res.tapIndex !== 0) return
        if (wasUnread) this.markOne(id, true)
        else this.markOneUnread(id, true)
      },
      fail: () => {}
    })
  },

  longpressAnnouncement(e) {
    if (this.data.managing) return
    const id = e && e.currentTarget && e.currentTarget.dataset && e.currentTarget.dataset.id
    const item = this.data.announcements.find((n) => n.id === id)
    if (!id || !item) return
    this.suppressTapUntil = Date.now() + 800
    const wasUnread = !!item.unread
    wx.showActionSheet({
      itemList: [wasUnread ? '标为已读' : '标为未读'],
      itemColor: '#2f7bf6',
      success: (res) => {
        if (!res || res.tapIndex !== 0) return
        if (wasUnread) this.markAnnouncementRead(id, true)
        else this.markAnnouncementUnread(id, true)
      },
      fail: () => {}
    })
  },

  markAnnouncementRead(id, notify) {
    if (!id) return
    announcementRead.markRead(id)
    this.applyAnnouncementState(id, false, notify)
  },

  markAnnouncementUnread(id, notify) {
    if (!id) return
    announcementRead.markUnread(id)
    this.applyAnnouncementState(id, true, notify)
  },

  applyAnnouncementState(id, unread, notify) {
    const announcements = this.data.announcements.map(item => item.id === id
      ? Object.assign({}, item, { unread })
      : item)
    const announcementUnread = announcements.filter(item => item.unread).length
    this.setData({
      announcements, announcementUnread,
      totalUnread: (this.data.unreadCount || 0) + announcementUnread,
      ...selectionState(this.data.managing ? this.data.selected : {}, this.data.list, announcements)
    })
    if (notify) wx.showToast({ title: unread ? '已标为未读' : '已标为已读', icon: 'success' })
  },

  openAnnouncement(e) {
    const id = e.currentTarget.dataset.id
    if (this.data.managing) {
      this.toggleKey(e.currentTarget.dataset.key || ('a:' + id))
      return
    }
    if (this.suppressTapUntil && Date.now() < this.suppressTapUntil) {
      this.suppressTapUntil = 0
      return
    }
    if (!id || this.openingAnnouncement) return
    this.openingAnnouncement = true
    this.markAnnouncementRead(id, false)
    wx.navigateTo({
      url: '/pages/announcement-detail/announcement-detail?id=' + encodeURIComponent(id),
      fail: () => {
        this.openingAnnouncement = false
        wx.showToast({ title: '公告打开失败，请重试', icon: 'none' })
      }
    })
  },

  /** 点整条：管理模式下勾选，否则先标已读，再按 body/link 决定跳详情、弹正文还是什么都不做 */
  openDetail(e) {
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
    if (this.data.busy) return Promise.resolve()
    const target = this.data.list.find((n) => n.id === id)
    if (!target) return Promise.resolve()
    this.setData({ busy: true })
    return api.markNotificationRead(id)
      .then((res) => {
        const list = this.data.list.map((n) => n.id === id
          ? Object.assign({}, n, { read: true, unread: false })
          : n)
        const unreadCount = res && typeof res.unreadCount === 'number'
          ? res.unreadCount
          : Math.max(0, this.data.unreadCount - 1)
        this.setData({
          list, unreadCount, busy: false,
          totalUnread: unreadCount + (this.data.announcementUnread || 0),
          ...selectionState(this.data.managing ? this.data.selected : {}, list, this.data.announcements)
        })
        if (notify) wx.showToast({ title: '已标为已读', icon: 'success' })
      })
      .catch((err) => {
        console.error('[消息中心] 标记已读失败', err)
        this.setData({ busy: false })
        if (notify) wx.showToast({ title: '操作失败，请重试', icon: 'none' })
      })
  },

  markOneUnread(id, notify) {
    if (this.data.busy) return Promise.resolve()
    const target = this.data.list.find((n) => n.id === id)
    if (!target || target.unread) return Promise.resolve()
    this.setData({ busy: true })
    return api.markNotificationsUnread([id])
      .then((res) => {
        const list = this.data.list.map((n) => n.id === id
          ? Object.assign({}, n, { read: false, unread: true })
          : n)
        const unreadCount = res && typeof res.unreadCount === 'number'
          ? res.unreadCount
          : this.data.unreadCount + 1
        this.setData({
          list, unreadCount, busy: false,
          totalUnread: unreadCount + (this.data.announcementUnread || 0),
          ...selectionState(this.data.managing ? this.data.selected : {}, list, this.data.announcements)
        })
        if (notify) wx.showToast({ title: '已标为未读', icon: 'success' })
      })
      .catch((err) => {
        console.error('[消息中心] 标记未读失败', err)
        this.setData({ busy: false })
        if (notify) wx.showToast({ title: '操作失败，请重试', icon: 'none' })
      })
  },

  async markAllRead() {
    const hasMessages = this.data.unreadCount > 0
    const hasAnnouncements = this.data.announcementUnread > 0
    if (this.data.busy || (!hasMessages && !hasAnnouncements)) return
    this.setData({ busy: true })
    try {
      let list = this.data.list
      let unreadCount = this.data.unreadCount
      if (hasMessages) {
        const res = await api.markAllNotificationsRead()
        list = list.map((n) => Object.assign({}, n, { read: true, unread: false }))
        unreadCount = res && typeof res.unreadCount === 'number' ? res.unreadCount : 0
      }
      let announcements = this.data.announcements
      let announcementUnread = this.data.announcementUnread
      if (hasAnnouncements) {
        announcementRead.markAllRead(announcements)
        announcements = announcements.map((n) => Object.assign({}, n, { unread: false }))
        announcementUnread = 0
      }
      this.setData({
        list, unreadCount, announcements, announcementUnread,
        totalUnread: unreadCount + announcementUnread, busy: false,
        ...selectionState({}, list, announcements)
      })
      wx.showToast({ title: '已全部标为已读', icon: 'success' })
    } catch (err) {
      console.error('[消息中心] 全部已读失败', err)
      this.setData({ busy: false })
      wx.showToast({ title: '操作失败，请重试', icon: 'none' })
    }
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

function selectionState(selected, list, announcements) {
  const chosen = selected || {}
  const clean = {}
  let selectedCount = 0
  let hasSelectedRead = false
  let hasSelectedUnread = false
  const collect = (items, prefix) => {
    (Array.isArray(items) ? items : []).forEach((item) => {
      if (!item || !item.id) return
      const key = item.selKey || (prefix + item.id)
      if (!chosen[key]) return
      clean[key] = true
      selectedCount++
      if (item.unread) hasSelectedUnread = true
      else hasSelectedRead = true
    })
  }
  collect(announcements, 'a:')
  collect(list, 'm:')
  const selectableCount = (Array.isArray(announcements) ? announcements.length : 0)
    + (Array.isArray(list) ? list.length : 0)
  return {
    selected: clean,
    selectedCount,
    selectableCount,
    allSelected: selectableCount > 0 && selectedCount === selectableCount,
    hasSelectedRead,
    hasSelectedUnread
  }
}

function formatTime(value) {
  if (!value) return ''
  const text = String(value).replace('T', ' ').replace(/\.\d+Z?$/, '')
  return text.length >= 16 ? text.slice(5, 16) : text
}