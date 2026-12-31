// 只持久化本机当前账号的开关和屏幕坐标。聊天、录音留在当前页。
const careMode = require('./care-mode')
const subscribers = new Set()
const settingKey = id => 'aiFloat.enabled.' + id
const positionKey = id => 'aiFloat.position.' + id
const titles = {
  HOME: '首页',
  REMINDERS: '用药提醒',
  REMINDER_DETAIL: '提醒详情',
  RECORDS: '服药记录',
  STATISTICS: '用药统计',
  CALENDAR: '服药周期',
  CHANNELS: '提醒方式',
  PLANS: '调整计划',
  PLAN_LIST: '用药计划',
  PLAN_HISTORY: '过往计划',
  PLAN_CODE: '核对用药计划',
  AI: '智能问答',
  ACCOUNT: '我的',
  NOTIFICATIONS: '消息中心',
  SETTINGS: '设置',
  PROFILES: '用药档案',
  PROFILE_CREATE: '新建用药档案',
  PROFILE: '用药档案详情',
  MEDICINE: '药品资料',
  FAMILY: '家庭与照护',
  IDENTITY: '实名认证',
  PLAN: '计划录入助手'
}

function account() {
  const data = getApp().globalData
  return (data && data.user && data.user.id) || ''
}

function enabled() {
  const id = account()
  try { return !!id && wx.getStorageSync(settingKey(id)) === true }
  catch (_) { return false }
}

function setEnabled(value) {
  const id = account()
  if (!id) throw new Error('请先登录')
  wx.setStorageSync(settingKey(id), value === true)
  subscribers.forEach(refresh => refresh())
}

function subscribe(refresh) {
  subscribers.add(refresh)
  return () => subscribers.delete(refresh)
}

// 坐标、尺寸全用逻辑 px。存储的 y 为屏幕坐标，组件的 y 为当前内容视口坐标。
const geo = require('./ai-float-geometry')
const EDGE = 8
const POSITION = 'float_ball_pos'
const OWNER = 'float_ball_owner'
const speechListeners = new Set()
const barListeners = new Set()
const measurements = new WeakMap()
const tabRoutes = ['pages/home/home', 'pages/reminders/reminders', 'pages/ai/ai', 'pages/profile/profile']

// 沿用设置页的布尔值。历史用户显式关闭时不能被默认值覆盖。
function autoSpeak() {
  if (careMode.account()) return careMode.current().speech !== false
  try { return wx.getStorageSync('autoSpeakAi') !== false }
  catch (_) { return false }
}

function setAutoSpeak(value) {
  if (careMode.account()) careMode.update({ speech: value })
  else wx.setStorageSync('autoSpeakAi', value)
  if (!value) require('./speech-focus').stop()
  speechListeners.forEach(sync => sync(value))
  const stop = getApp().stopAiSpeech
  if (!value && typeof stop === 'function') stop()
}

function subscribeSpeech(sync) {
  speechListeners.add(sync)
  return () => speechListeners.delete(sync)
}

function subscribeBar(sync) {
  barListeners.add(sync)
  return () => barListeners.delete(sync)
}

function reportBar(bar, measurement) {
  measurements.set(bar, measurement)
  barListeners.forEach(sync => sync(bar))
}

const valid = p => p && Number.isFinite(p.x) && Number.isFinite(p.y)

function savedPosition() {
  const id = account()
  if (!id) return null
  try {
    const owner = wx.getStorageSync(OWNER)
    const p = wx.getStorageSync(POSITION)
    if ((!owner || owner === id) && valid(p)) return p
    const previous = wx.getStorageSync(positionKey(id))
    return valid(previous) ? previous : null
  } catch (_) { return null }
}

function rememberPosition(id, point) {
  if (!id || id !== account() || !valid(point)) return
  try {
    const value = { x: point.x, y: point.y }
    wx.setStorageSync(positionKey(id), value)
    wx.setStorageSync(OWNER, id)
    wx.setStorageSync(POSITION, value)
  } catch (_) { wx.showToast({ title: '位置未保存，请重新拖动', icon: 'none' }) }
}

// 只使用当前页面、当前视口下的测量结果，避免详情页继承前一页的导航栏。
function currentBar() {
  const stack = typeof getCurrentPages === 'function' ? getCurrentPages() : []
  const page = stack[stack.length - 1]
  return page && typeof page.getTabBar === 'function' ? page.getTabBar() : null
}

function tabBarTop(scene, width, height, inset) {
  const stack = typeof getCurrentPages === 'function' ? getCurrentPages() : []
  const page = stack[stack.length - 1]
  const hasBar = page && page.route ? tabRoutes.includes(page.route)
    : ['HOME', 'REMINDERS', 'AI', 'ACCOUNT', 'PLAN'].includes(scene)
  if (careMode.current().enabled || !hasBar) return height - inset
  const bar = currentBar()
  if (bar && bar.data && bar.data.hidden) return height - inset
  const measured = measurements.get(bar)
  if (measured && measured.width === width && measured.height === height && measured.top > 0) {
    return Math.min(measured.top, height - inset)
  }
  return Math.max(0, height - geo.tabBarReserve(width, inset))
}

function geometry(scene) {
  let info
  try { if (wx.getWindowInfo) info = wx.getWindowInfo() } catch (_) {}
  if (!info) try { info = wx.getSystemInfoSync() } catch (_) { info = {} }
  const width = info.windowWidth || 375
  const height = info.windowHeight || 667
  const screen = info.screenHeight || height
  const safe = info.safeArea || {}
  const status = Math.max(safe.top || 0, info.statusBarHeight || 0)
  let menu
  try { menu = wx.getMenuButtonBoundingClientRect && wx.getMenuButtonBoundingClientRect() } catch (_) {}
  const controls = menu && menu.bottom > 0 ? Math.max(status, menu.bottom) : status + 44
  // 公告页也使用 NOTIFICATIONS 场景，仅消息列表有自定义导航。
  const pages = scene === 'NOTIFICATIONS' && typeof getCurrentPages === 'function' ? getCurrentPages() : []
  const page = pages[pages.length - 1]
  const inbox = page && page.route === 'pages/notifications/notifications'
  // 首页和消息列表的 fixed 从屏幕顶端起算。原生导航在模拟器中也可能报告
  // screenTop=0，优先用实际高度差，不能把软键盘占用的高度算进导航栏。
  const diff = screen - height
  const nav = Math.max(status + 44, controls + Math.max(0, (menu && menu.top || status) - status))
  const fallback = diff > 0 && diff <= nav + 24 ? diff : (status || menu ? nav : 0)
  const origin = scene === 'HOME' || inbox ? 0 : (info.screenTop > 0 ? info.screenTop : fallback)
  // safeArea.bottom 是屏幕坐标。视口底部已经在安全区内时不能再扣一次。
  const inset = Number.isFinite(safe.bottom) ? Math.max(0, origin + height - safe.bottom) : 0
  const size = geo.ballSize(width)
  const top = tabBarTop(scene, width, height, inset)
  const minX = Math.max(0, safe.left || 0)
  const maxX = Math.max(minX, Math.min(width, safe.right || width) - size)
  const headerBottom = inbox ? ((page.data && page.data.navTop) || controls + 4) + (careMode.current().enabled ? 142 : 52) : controls
  const minY = Math.max(0, headerBottom - origin) + EDGE
  const maxY = Math.max(minY, top - size - EDGE)
  const bounds = { care: careMode.current().enabled, width, height, minX, maxX, minY, maxY, tabBarTop: top, ballSize: size, gap: EDGE }
  // 未拖放时各页也共用相同的默认屏幕位置，底部留出操作按钮空间。
  const start = { x: maxX - 12, y: screen - Math.max(0, screen - (safe.bottom || screen))
    - geo.tabBarReserve(width, 0) - size - EDGE - 86 }
  const fit = p => geo.fitBall(p, bounds)
  const restore = p => fit({ x: p.x, y: p.y - origin })
  const needsSpace = p => p.x >= maxX - 24 && p.y >= maxY - 145
  return { ...bounds, screen, inset, origin, start, restore, fit, needsSpace }
}

function onAssistantOpen() {
  const assistant = this.selectComponent('#floatingAI')
  if (assistant) assistant.openPanel()
}

// 宿主页只接收是否应给底部按钮留空，不读取开关和坐标。
function onFloatLayout(e) {
  this.setData({ reserveOrb: e.detail.reserve })
}

module.exports = { account, enabled, setEnabled, subscribe, titles, geometry, onAssistantOpen, savedPosition, rememberPosition, onFloatLayout,
  autoSpeak, setAutoSpeak, subscribeSpeech, currentBar, subscribeBar, reportBar }
