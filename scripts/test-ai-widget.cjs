// 沿用原测试入口，验证当前全局悬浮球使用的定位、窗口和账号设置。
const test = require('node:test')
const assert = require('node:assert/strict')
const prefs = require('../miniprogram/utils/ai-float')
const geo = require('../miniprogram/utils/ai-float-geometry')
const info = { windowWidth: 375, windowHeight: 812, screenHeight: 812,
  safeArea: { top: 44, left: 0, right: 375, bottom: 778 } }
let app
test.beforeEach(() => {
  const storage = new Map()
  app = { globalData: { user: { id: 'A' } } }
  global.getApp = () => app
  global.wx = {
    getWindowInfo: () => info,
    getStorageSync: k => storage.get(k),
    setStorageSync: (k, v) => storage.set(k, v)
  }
})

test('首页初始位置避开系统控件、安全区和导航', () => {
  const g = prefs.geometry('HOME')
  const point = g.restore(g.start)
  assert.ok(point.y >= info.safeArea.top + 44)
  assert.ok(point.y + g.ballSize <= g.tabBarTop)
  assert.ok(g.tabBarTop < info.safeArea.bottom)
})

test('斜向移动按实际距离判断，达到 6px 即为拖动', () => {
  const origin = { x: 0, y: 0 }
  assert.equal(geo.isTap(origin, { x: 3, y: 4 }), true)
  assert.equal(geo.isTap(origin, { x: 4, y: 5 }), false)
  assert.equal(geo.isTap(origin, { x: 0, y: 6 }), false)
})

test('宿主页点击只打开当前页面的助手一次', () => {
  let count = 0
  prefs.onAssistantOpen.call({ selectComponent(id) {
    assert.equal(id, '#floatingAI')
    return { openPanel() { count++ } }
  } })
  assert.equal(count, 1)
})

test('标题拖出视口时小窗仍在可用区域内', () => {
  const g = prefs.geometry('HOME')
  const size = { w: 300, h: 320 }
  const fit = geo.fitWindow({ x: -120, y: 1000 }, size, g)
  assert.equal(fit.x, g.minX)
  assert.equal(fit.y + size.h, g.tabBarTop - g.gap)
})

test('四角缩放至最小仍固定对角', () => {
  const g = { ...prefs.geometry('HOME'), right: 375 }
  const rect = { x: 20, y: 170, w: 320, h: 360 }
  for (const edge of ['tl', 'tr', 'bl', 'br']) {
    const left = edge.endsWith('l')
    const top = edge.startsWith('t')
    const box = geo.resizeWindow(rect, edge, left ? 500 : -500, top ? 500 : -500, g)
    assert.deepEqual(box, { x: left ? 76 : 20, y: top ? 306 : 170, w: 264, h: 224 })
  }
})

test('账号切换时悬浮球位置隔离，迟到的旧账号拖动无效', () => {
  const p = { x: 111, y: 222 }
  prefs.rememberPosition('A', p)
  app.globalData.user.id = 'B'
  assert.equal(prefs.savedPosition(), null)
  prefs.rememberPosition('A', { x: 0, y: 100 })
  prefs.rememberPosition('B', { x: 80, y: 200 })
  app.globalData.user.id = 'A'
  assert.deepEqual(prefs.savedPosition(), p)
})

test('关闭入口同步通知已挂载页面，销毁后不再响应', () => {
  const seen = []
  const off = prefs.subscribe(() => seen.push(prefs.enabled()))
  prefs.setEnabled(true)
  prefs.setEnabled(false)
  off()
  prefs.setEnabled(true)
  assert.deepEqual(seen, [true, false])
})

test('静音停止当前播放，恢复开关不重播', () => {
  let stops = 0
  app.stopAiSpeech = () => { stops++ }
  assert.equal(prefs.autoSpeak(), true)
  prefs.setAutoSpeak(false)
  assert.equal(prefs.autoSpeak(), false)
  prefs.setAutoSpeak(true)
  assert.equal(stops, 1)
})

test('键盘压缩视口仅临时调整，恢复时回到保存位置', () => {
  const p = { x: 100, y: 630 }
  prefs.rememberPosition('A', p)
  wx.getWindowInfo = () => ({ ...info, windowHeight: 420 })
  const small = prefs.geometry('HOME')
  assert.equal(small.restore(prefs.savedPosition()).y, small.maxY)
  wx.getWindowInfo = () => info
  assert.deepEqual(prefs.geometry('HOME').restore(prefs.savedPosition()), p)
})
