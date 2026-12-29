const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')

const root = '../miniprogram/'
const store = new Map()
const toasts = []
global.wx = {
  getStorageSync: key => store.get(key),
  setStorageSync: (key, value) => store.set(key, structuredClone(value)),
  removeStorageSync: key => store.delete(key),
  showToast: options => toasts.push(options.title),
  navigateTo: () => { throw new Error('管理模式下不应跳转') },
  showModal: () => { throw new Error('管理模式下不应弹正文') },
  stopPullDownRefresh: () => {},
  pageScrollTo: () => {}
}
global.getApp = () => ({ globalData: {} })

const api = require(root + 'utils/api')
const announcementRead = require(root + 'utils/announcement-read')

function loadPage() {
  let def
  global.Page = config => { def = config }
  delete require.cache[require.resolve(root + 'pages/notifications/notifications')]
  require(root + 'pages/notifications/notifications')
  return {
    ...def,
    data: structuredClone(def.data),
    setData(patch, cb) { Object.assign(this.data, patch); if (cb) cb() }
  }
}

const event = (id, key) => ({ currentTarget: { dataset: { id, key } } })
const tick = () => new Promise(resolve => setImmediate(resolve))
const wait = ms => new Promise(resolve => setTimeout(resolve, ms))

test('消息中心管理：多选、全选、批量标为已读与已读改未读', async () => {
  store.clear()
  toasts.length = 0
  announcementRead.markRead('n2')

  const calls = { read: [], unread: [] }
  api.getNotifications = async () => ({
    items: [
      { id: 'm1', title: '待服药提醒', body: '请按时服药', read: false, createdAt: '2026-12-28T15:04:00' },
      { id: 'm2', title: '旧提醒', body: '已读消息', read: true, createdAt: '2026-12-28T08:35:00' },
      { id: 'm3', title: '系统标记漏服', body: '连续两次漏服', read: false, createdAt: '2026-12-27T20:32:00', link: '/pages/reminders/t1' }
    ],
    unreadCount: 2
  })
  api.getAnnouncements = async () => [
    { id: 'n1', title: '关怀模式上线', content: '正文一', publishedAt: '2026-12-28T15:59:09' },
    { id: 'n2', title: '版本更新公告', content: '正文二', publishedAt: '2026-12-28T02:28:26' }
  ]
  api.markNotificationsRead = async ids => { calls.read.push(ids); return { unreadCount: 2 } }
  api.markNotificationsUnread = async ids => { calls.unread.push(ids); return { unreadCount: 3 } }

  const page = loadPage()
  await Promise.all([page.load(), page.loadAnnouncements()])
  assert.equal(page.data.selectableCount, 5)
  assert.equal(page.data.totalUnread, 3)

  // 进入管理：显示勾选框，点整条消息只切换勾选，不跳转也不弹正文
  page.enterManage()
  assert.equal(page.data.managing, true)
  assert.equal(page.data.selectedCount, 0)
  assert.equal(page.data.hasSelectedRead, false)
  assert.equal(page.data.hasSelectedUnread, false)
  page.openDetail(event('m1', 'm:m1'))
  page.openAnnouncement(event('n1', 'a:n1'))
  assert.equal(page.data.selectedCount, 2)
  assert.equal(page.data.hasSelectedUnread, true)
  assert.equal(page.data.hasSelectedRead, false)

  // 全选 / 取消全选
  page.toggleSelectAll()
  assert.equal(page.data.allSelected, true)
  assert.equal(page.data.selectedCount, 5)
  assert.equal(page.data.hasSelectedRead, true)
  page.toggleSelectAll()
  assert.equal(page.data.allSelected, false)
  assert.equal(page.data.selectedCount, 0)

  // 勾选已读消息与已读公告，标为未读：后端只收到消息 id，公告写本地已读缓存
  page.toggleSelect(event('m2', 'm:m2'))
  page.toggleSelect(event('n2', 'a:n2'))
  assert.equal(page.data.hasSelectedRead, true)
  assert.equal(page.data.hasSelectedUnread, false)
  await page.markSelectedUnread()
  assert.deepEqual(calls.unread, [['m2']])
  assert.equal(page.data.list.find(item => item.id === 'm2').unread, true)
  assert.equal(page.data.announcements.find(item => item.id === 'n2').unread, true)
  assert.equal(page.data.unreadCount, 3)
  assert.equal(page.data.announcementUnread, 2)
  assert.equal(page.data.totalUnread, 5)
  assert.equal(page.data.selectedCount, 0)
  assert.equal(page.data.hasSelectedRead, false)
  assert.ok(announcementRead.withState([{ id: 'n1' }, { id: 'n2' }]).find(item => item.id === 'n2').unread)
  assert.equal(toasts.at(-1), '已标为未读')

  // 勾选未读消息与未读公告，标为已读：清空勾选并同步未读数
  page.toggleSelect(event('m2', 'm:m2'))
  page.toggleSelect(event('n2', 'a:n2'))
  assert.equal(page.data.hasSelectedUnread, true)
  await page.markSelectedRead()
  assert.deepEqual(calls.read, [['m2']])
  assert.equal(page.data.list.find(item => item.id === 'm2').unread, false)
  assert.equal(page.data.announcements.find(item => item.id === 'n2').unread, false)
  assert.equal(page.data.unreadCount, 2)
  assert.equal(page.data.announcementUnread, 1)
  assert.equal(page.data.totalUnread, 3)
  assert.equal(page.data.selectedCount, 0)
  assert.equal(toasts.at(-1), '已标为已读')

  // 管理模式下「全部已读」仍然有效
  api.markAllNotificationsRead = async () => ({ unreadCount: 0 })
  await page.markAllRead()
  assert.equal(page.data.totalUnread, 0)
  assert.equal(page.data.list.every(item => !item.unread), true)
  assert.equal(page.data.announcements.every(item => !item.unread), true)

  page.exitManage()
  assert.equal(page.data.managing, false)
})

test('批量标为未读失败时保留原状态并解除忙碌锁', async () => {
  store.clear()
  toasts.length = 0
  const page = loadPage()
  api.getNotifications = async () => ({
    items: [{ id: 'm1', title: '已读提醒', body: '正文', read: true, createdAt: '2026-12-28T08:35:00' }],
    unreadCount: 0
  })
  api.getAnnouncements = async () => []
  api.markNotificationsUnread = async () => { throw new Error('offline') }
  await Promise.all([page.load(), page.loadAnnouncements()])
  page.enterManage()
  page.toggleSelect(event('m1', 'm:m1'))
  await page.markSelectedUnread()
  assert.equal(page.data.busy, false)
  assert.equal(page.data.list[0].unread, false)
  assert.equal(page.data.unreadCount, 0)
  assert.equal(page.data.selectedCount, 1)
  assert.equal(toasts.at(-1), '操作失败，请重试')
})

test('长按单条消息或公告弹出标为已读/未读，并屏蔽长按后的误触点击', async () => {
  store.clear()
  toasts.length = 0
  announcementRead.markRead('n2')

  const readCalls = []
  const unreadCalls = []
  const sheets = []
  global.wx.showActionSheet = options => {
    sheets.push(options)
    options.success({ tapIndex: 0 })
  }
  api.getNotifications = async () => ({
    items: [
      { id: 'm1', title: '待服药提醒', body: '请按时服药', read: false, createdAt: '2026-12-28T15:04:00' },
      { id: 'm2', title: '旧提醒', body: '已读消息', read: true, createdAt: '2026-12-28T08:35:00' }
    ],
    unreadCount: 1
  })
  api.getAnnouncements = async () => [
    { id: 'n1', title: '关怀模式上线', content: '正文一', publishedAt: '2026-12-28T15:59:09' },
    { id: 'n2', title: '版本更新公告', content: '正文二', publishedAt: '2026-12-28T02:28:26' }
  ]
  api.markNotificationRead = async id => { readCalls.push(id); return { unreadCount: 0 } }
  api.markNotificationsUnread = async ids => { unreadCalls.push(ids); return { unreadCount: 1 } }

  const page = loadPage()
  await Promise.all([page.load(), page.loadAnnouncements()])
  assert.equal(page.data.totalUnread, 2)

  // 未读消息长按：只给「标为已读」
  page.longpressMessage(event('m1'))
  assert.deepEqual(sheets.at(-1).itemList, ['标为已读'])
  assert.equal(sheets.at(-1).itemColor, '#2f7bf6')
  await tick()
  assert.deepEqual(readCalls, ['m1'])
  assert.equal(page.data.list.find(item => item.id === 'm1').unread, false)
  assert.equal(page.data.unreadCount, 0)
  assert.equal(page.data.totalUnread, 1)
  assert.equal(toasts.at(-1), '已标为已读')
  // 长按松手后紧接的 tap 不应再弹正文或跳转
  page.openDetail(event('m1'))

  // 已读消息长按：只给「标为未读」
  page.suppressTapUntil = 0
  page.longpressMessage(event('m2'))
  assert.deepEqual(sheets.at(-1).itemList, ['标为未读'])
  await tick()
  assert.deepEqual(unreadCalls, [['m2']])
  assert.equal(page.data.list.find(item => item.id === 'm2').unread, true)
  assert.equal(page.data.unreadCount, 1)
  assert.equal(page.data.totalUnread, 2)
  assert.equal(toasts.at(-1), '已标为未读')

  // 公告同样支持长按切换：本地已读缓存跟着更新
  page.suppressTapUntil = 0
  page.longpressAnnouncement(event('n1'))
  assert.deepEqual(sheets.at(-1).itemList, ['标为已读'])
  assert.equal(page.data.announcements.find(item => item.id === 'n1').unread, false)
  assert.equal(page.data.totalUnread, 1)
  assert.equal(toasts.at(-1), '已标为已读')
  page.openAnnouncement(event('n1'))

  page.suppressTapUntil = 0
  page.longpressAnnouncement(event('n2'))
  assert.deepEqual(sheets.at(-1).itemList, ['标为未读'])
  assert.equal(page.data.announcements.find(item => item.id === 'n2').unread, true)
  assert.equal(page.data.totalUnread, 2)
  assert.equal(toasts.at(-1), '已标为未读')
  assert.equal(announcementRead.withState([{ id: 'n1' }, { id: 'n2' }]).find(item => item.id === 'n2').unread, true)

  // 管理模式下勾选优先，不弹长按菜单
  const sheetCount = sheets.length
  page.enterManage()
  page.longpressMessage(event('m1'))
  assert.equal(sheets.length, sheetCount)
})

test('消息较多时非顶部持久显示「顶部」，回顶后切为「刚在看」并可滚回原位置', async () => {
  store.clear()
  const scrolls = []
  global.wx.pageScrollTo = options => { scrolls.push(options) }
  api.getNotifications = async () => ({
    items: Array.from({ length: 5 }, (_, index) => ({
      id: 'm' + index, title: '消息' + index, body: '正文', read: true,
      createdAt: '2026-12-28T08:0' + index + ':00'
    })),
    unreadCount: 0
  })
  api.getAnnouncements = async () => []
  const page = loadPage()
  await Promise.all([page.load(), page.loadAnnouncements()])
  assert.equal(page.data.showScrollTop, false)
  assert.equal(page.data.scrollTopMode, 'top')

  // 非顶部：持久显示「顶部」，不再自动隐藏
  page.onPageScroll({ scrollTop: 80 })
  assert.equal(page.data.showScrollTop, true)
  assert.equal(page.data.scrollTopMode, 'top')
  page.onPageScroll({ scrollTop: 120 })
  await wait(1300)
  assert.equal(page.data.showScrollTop, true)
  assert.equal(page.data.scrollTopMode, 'top')

  // 点「顶部」：平滑回顶，按钮变为「刚在看」并保持显示
  page.scrollTopTap()
  assert.equal(scrolls.length, 1)
  assert.equal(scrolls[0].scrollTop, 0)
  assert.equal(scrolls[0].duration, 280)
  assert.equal(page.data.showScrollTop, true)
  assert.equal(page.data.scrollTopMode, 'seen')
  await wait(360)
  page.onPageScroll({ scrollTop: 0 })
  assert.equal(page.data.showScrollTop, true)
  assert.equal(page.data.scrollTopMode, 'seen')

  // 点「刚在看」：自动滚回刚才浏览的 120 位置，滚完后恢复为「顶部」
  page.scrollTopTap()
  assert.equal(scrolls.length, 2)
  assert.equal(scrolls[1].scrollTop, 120)
  assert.equal(scrolls[1].duration, 280)
  assert.equal(page.data.scrollTopMode, 'seen')
  await wait(360)
  assert.equal(page.data.showScrollTop, true)
  assert.equal(page.data.scrollTopMode, 'top')

  // 手动滚动：离开顶部显示「顶部」，回到最顶部隐藏
  page.onPageScroll({ scrollTop: 60 })
  assert.equal(page.data.showScrollTop, true)
  assert.equal(page.data.scrollTopMode, 'top')
  page.onPageScroll({ scrollTop: 0 })
  assert.equal(page.data.showScrollTop, false)

  // 「刚在看」状态下用户自己往下滑，切回「顶部」；再滑回顶部则隐藏
  page.onPageScroll({ scrollTop: 80 })
  page.scrollTopTap()
  await wait(360)
  page.onPageScroll({ scrollTop: 0 })
  assert.equal(page.data.scrollTopMode, 'seen')
  page.onPageScroll({ scrollTop: 40 })
  assert.equal(page.data.scrollTopMode, 'top')
  assert.equal(page.data.showScrollTop, true)
  page.onPageScroll({ scrollTop: 0 })
  assert.equal(page.data.showScrollTop, false)

  // 进入管理模式时隐藏且滑动不再出现；退出后按当前位置恢复
  page.onPageScroll({ scrollTop: 90 })
  assert.equal(page.data.showScrollTop, true)
  page.enterManage()
  assert.equal(page.data.showScrollTop, false)
  page.onPageScroll({ scrollTop: 110 })
  assert.equal(page.data.showScrollTop, false)
  page.exitManage()
  assert.equal(page.data.showScrollTop, true)
  assert.equal(page.data.scrollTopMode, 'top')

  // 消息不够多时即使触发滚动也不显示
  page.onPageScroll({ scrollTop: 0 })
  page.setData({ list: page.data.list.slice(0, 2) })
  page.onPageScroll({ scrollTop: 60 })
  assert.equal(page.data.showScrollTop, false)
})

test('页面提供管理入口与全选、标为已读、标为未读按钮，接口与后端路由齐全', () => {
  const wxml = fs.readFileSync(require.resolve(root + 'pages/notifications/notifications.wxml'), 'utf8')
  const css = fs.readFileSync(require.resolve(root + 'pages/notifications/notifications.wxss'), 'utf8')
  assert.match(wxml, /bindtap="enterManage">管理</)
  assert.match(wxml, /bindtap="exitManage">完成</)
  assert.match(wxml, /bindtap="toggleSelectAll"/)
  assert.match(wxml, /全选/)
  assert.match(wxml, /bindtap="markSelectedRead">标为已读</)
  assert.match(wxml, /bindtap="markSelectedUnread">标为未读</)
  assert.match(wxml, /care\.enabled && !managing/)
  assert.match(wxml, /bindlongpress="longpressAnnouncement"/)
  assert.match(wxml, /bindlongpress="longpressMessage"/)
  assert.match(wxml, /class="scroll-top-btn"/)
  assert.match(wxml, /bindtap="scrollTopTap"/)
  assert.match(wxml, /scroll-top-label">\{\{scrollTopMode === 'seen' \? '刚在看' : '顶部'\}\}</)
  assert.match(wxml, /\/assets\/care\/scroll-top\.svg/)
  assert.match(wxml, /\/assets\/care\/scroll-seen\.svg/)
  assert.match(wxml, /刚在看/)
  assert.match(wxml, /showScrollTop && !managing/)
  assert.match(css, /\.scroll-top-btn\s*\{/)
  assert.match(css, /\.scroll-top-icon\s*\{/)
  assert.doesNotMatch(css, /\.scroll-top-arrow/)
  const pageJs = fs.readFileSync(require.resolve(root + 'pages/notifications/notifications.js'), 'utf8')
  assert.match(pageJs, /onPageScroll\(e\)/)
  assert.match(pageJs, /scrollTopMode: 'top'/)
  assert.match(pageJs, /backToSeen\(\)/)
  assert.doesNotMatch(pageJs, /scrollTopTimer/)
  assert.ok(fs.existsSync(require.resolve(root + 'assets/care/scroll-top.svg')))
  assert.ok(fs.existsSync(require.resolve(root + 'assets/care/scroll-seen.svg')))
  assert.match(css, /\.manage-dock\s*\{/)
  assert.match(css, /\.check--on\s*\{/)
  assert.match(css, /\.card--selected\s*\{/)

  const apiSrc = fs.readFileSync(require.resolve(root + 'utils/api.js'), 'utf8')
  assert.ok(apiSrc.includes("url: '/notifications/read'"))
  assert.ok(apiSrc.includes("url: '/notifications/unread'"))

  const backend = path.join(__dirname, '..', 'backend', 'src', 'main', 'java', 'com', 'example', 'medremind')
  const controller = fs.readFileSync(path.join(backend, 'controller', 'NotificationController.java'), 'utf8')
  const repository = fs.readFileSync(path.join(backend, 'repository', 'NotificationRepository.java'), 'utf8')
  assert.ok(controller.includes('@PostMapping("/read")'))
  assert.ok(controller.includes('@PostMapping("/unread")'))
  assert.ok(repository.includes('markReadBatch'))
  assert.ok(repository.includes('markUnreadBatch'))
})