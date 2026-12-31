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
  showActionSheet: () => {},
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

function inbox() {
  const rows = [
    { id: 'a', title: '照护申请', read: false, link: '/pages/family/family' },
    { id: 'b', title: '待接收计划', read: true, link: '/pages/plan-code/plan-code?code=example' },
    { id: 'c', title: '库存不足', read: true }
  ]
  const calls = []
  const count = () => ({ unreadCount: rows.filter(r => !r.read).length })
  api.getNotifications = async () => ({ items: structuredClone(rows), ...count() })
  api.getAnnouncements = async () => [{ id: 'a', title: '同 ID 的公告' }]
  api.markAllNotificationsRead = async () => {
    calls.push('all')
    rows.forEach(row => { row.read = true })
    return count()
  }
  api.markNotificationsUnread = async ids => {
    calls.push(['unread', ids])
    rows.filter(r => ids.includes(r.id)).forEach(r => { r.read = false })
    return count()
  }
  api.deleteNotifications = async ids => {
    calls.push(['delete', ids])
    rows.splice(0, rows.length, ...rows.filter(r => !ids.includes(r.id)))
    return count()
  }
  return calls
}

test('刷子仅标记个人消息，刷新服务端未读数，公告图标独立跳转并防连点', async t => {
  store.clear()
  const calls = inbox()
  const page = loadPage()
  const nav = []
  t.mock.method(wx, 'navigateTo', ({ url }) => nav.push(url))
  page.onShow()
  await tick()
  assert.equal(page.data.unreadCount, 1)
  assert.equal(page.data.announcementUnread, 1)
  await Promise.all([page.markAllRead(), page.markAllRead()])
  assert.deepEqual(calls, ['all'])
  assert.equal(page.data.unreadCount, 0)
  assert.ok(page.data.list.every(item => !item.unread))
  assert.equal(toasts.at(-1), '全部消息已读')
  assert.deepEqual(announcementRead.readIds(), [])
  assert.deepEqual(nav, [])
  page.openAnnouncements()
  page.openAnnouncements()
  assert.deepEqual(nav, ['/pages/announcements/announcements'])
})

test('编辑中点消息只勾选，支持多选、全选和取消全选，批量未读失败可按原选择重试', async () => {
  const calls = inbox()
  const page = loadPage()
  await page.load()
  page.enterManage()
  page.deleteSelected()
  page.markSelectedUnread()
  assert.equal(page.data.selectedCount, 0)
  page.openDetail(event('a'))
  assert.equal(page.data.selectedCount, 1)
  page.openDetail(event('b'))
  assert.equal(page.data.selectedCount, 2)
  page.toggleSelectAll()
  assert.equal(page.data.selectedCount, 3)
  assert.equal(page.data.allSelected, true)
  page.toggleSelectAll()
  assert.equal(page.data.selectedCount, 0)
  page.openDetail(event('b'))
  page.openDetail(event('c'))
  const mark = api.markNotificationsUnread
  api.markNotificationsUnread = async () => { throw new Error('offline') }
  await page.markSelectedUnread()
  assert.equal(page.data.selectedCount, 2)
  assert.equal(page.data.unreadCount, 1)
  assert.equal(page.data.busy, false)
  assert.match(toasts.at(-1), /重试/)
  api.markNotificationsUnread = mark
  await page.markSelectedUnread()
  assert.deepEqual(calls, [['unread', ['b', 'c']]])
  assert.equal(page.data.unreadCount, 3)
  assert.equal(page.data.selectedCount, 0)
  page.exitManage()
  assert.equal(page.data.managing, false)
})

test('取消删除和接口失败保留选择，确认只删所选，重新进入仍不可见，公告未被移除', async t => {
  const calls = inbox()
  const page = loadPage()
  await page.load()
  page.enterManage()
  page.openDetail(event('a'))
  page.openDetail(event('b'))
  const prompts = []
  t.mock.method(wx, 'showModal', m => prompts.push(m))
  page.deleteSelected()
  page.deleteSelected()
  assert.equal(prompts.length, 1)
  assert.match(prompts[0].title, /选中的2条消息/)
  prompts[0].success({ confirm: false })
  assert.deepEqual(calls, [])
  assert.equal(page.data.selectedCount, 2)
  const remove = api.deleteNotifications
  api.deleteNotifications = async () => { throw new Error('offline') }
  page.deleteSelected()
  await prompts[1].success({ confirm: true })
  assert.equal(page.data.selectedCount, 2)
  assert.equal(page.data.busy, false)
  assert.equal(page.data.list.length, 3)
  api.deleteNotifications = remove
  page.deleteSelected()
  await prompts[2].success({ confirm: true })
  assert.deepEqual(calls, [['delete', ['a', 'b']]])
  assert.deepEqual(page.data.list.map(n => n.id), ['c'])
  assert.equal(page.data.unreadCount, 0)
  const fresh = loadPage()
  fresh.onShow()
  await tick()
  assert.deepEqual(fresh.data.list.map(n => n.id), ['c'])
  assert.equal(fresh.data.announcementUnread, 1)
})

test('个人消息长按切换读状态，松手不误跳转', async t => {
  inbox()
  const page = loadPage()
  await page.load()
  api.markNotificationRead = async id => {
    assert.equal(id, 'a')
    return { unreadCount: 0 }
  }
  const actions = []
  t.mock.method(wx, 'showActionSheet', m => {
    actions.push(m.itemList[0])
    m.success({ tapIndex: 0 })
  })
  page.longpressMessage(event('a'))
  await tick()
  page.openDetail(event('a'))
  assert.equal(page.data.unreadCount, 0)
  page.longpressMessage(event('a'))
  await tick()
  assert.equal(page.data.unreadCount, 1)
  assert.deepEqual(actions, ['标为已读', '标为未读'])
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

test('消息标题行避开胶囊，旋转时重算。自定义返回在单页入口可回首页', t => {
  const page = loadPage()
  const calls = []
  const scope = ['getMenuButtonBoundingClientRect', 'getWindowInfo', 'navigateBack', 'switchTab']
  const saved = scope.map(key => wx[key])
  const stack = global.getCurrentPages
  t.after(() => {
    scope.forEach((key, i) => { wx[key] = saved[i] })
    global.getCurrentPages = stack
  })
  wx.getWindowInfo = () => ({ windowWidth: 320, windowHeight: 640, screenHeight: 640, statusBarHeight: 20, safeArea: { top: 24 } })
  wx.getMenuButtonBoundingClientRect = () => ({ bottom: 72 })
  page.updateNavTop()
  assert.equal(page.data.navTop, 76)
  global.getCurrentPages = () => [{}, {route: 'pages/notifications/notifications', data: page.data}]
  const bounds = require(root + 'utils/ai-float').geometry('NOTIFICATIONS')
  assert.equal(bounds.origin, 0)
  assert.ok(bounds.minY >= page.data.navTop + 52)
  wx.getMenuButtonBoundingClientRect = () => { throw new Error('unavailable') }
  page.onResize()
  assert.equal(page.data.navTop, 72)
  wx.navigateBack = () => calls.push('back')
  wx.switchTab = ({ url }) => calls.push(url)
  page.goBack()
  global.getCurrentPages = () => [{}]
  page.goBack()
  assert.deepEqual(calls, ['back', '/pages/home/home'])
})

test('工具栏顺序、独立公告、编辑操作及接口路由齐全', () => {
  const wxml = fs.readFileSync(require.resolve(root + 'pages/notifications/notifications.wxml'), 'utf8')
  const css = fs.readFileSync(require.resolve(root + 'pages/notifications/notifications.wxss'), 'utf8')
  assert.equal(require(root + 'pages/notifications/notifications.json').navigationStyle, 'custom')
  assert.match(wxml, /bindtap="goBack"[\s\S]*class="nav-title">消息</)
  assert.doesNotMatch(wxml, /<button[^>]*class="tool|>消息中心</)
  assert.match(css, /\.nav-title\s*\{[^}]*left: 50%;[^}]*white-space: nowrap;/)
  assert.match(wxml, /bindtap="markAllRead"[\s\S]*bindtap="openAnnouncements"[\s\S]*bindtap="enterManage"/)
  assert.doesNotMatch(wxml, />管理<|template is="announcements"|longpressAnnouncement/)
  assert.match(wxml, /bindtap="exitManage">完成</)
  assert.match(wxml, /bindtap="toggleSelectAll"/)
  assert.match(wxml, /取消全选/)
  assert.match(wxml, /!hasSelectedRead \|\| busy}}" bindtap="markSelectedUnread">标记未读</)
  assert.match(wxml, /!selectedCount \|\| busy}}" bindtap="deleteSelected">删除</)
  assert.match(wxml, /care\.enabled && !managing/)
  const center = fs.readFileSync(require.resolve(root + 'pages/announcements/announcements.wxml'), 'utf8')
  assert.match(center, /bindlongpress="longpressAnnouncement"/)
  assert.match(center, /item.summary/)
  assert.match(center, /scene="NOTIFICATIONS"/)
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
  assert.ok(apiSrc.includes("url: '/notifications/delete'"))
  assert.ok(controller.includes('@PostMapping("/delete")'))
  assert.ok(repository.includes('markReadBatch'))
  assert.ok(repository.includes('markUnreadBatch'))
})