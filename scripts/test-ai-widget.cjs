// scripts/test-ai-widget.cjs
// 纯前端组件逻辑测试：mock wx / getApp 后直接加载 Component 定义。
const test = require('node:test')
const assert = require('node:assert/strict')

const root = __dirname + '/../miniprogram/'
let def
global.Component = d => { def = d }
const storage = {}
const info = {
  windowWidth: 375,
  windowHeight: 812,
  safeArea: { top: 44, left: 0, right: 375, bottom: 778, width: 375, height: 734 }
}
global.wx = {
  getWindowInfo: () => info,
  getStorageSync: k => storage[k],
  setStorageSync: (k, v) => { storage[k] = v },
  showToast: () => {}
}
const globalData = {}
global.getApp = () => ({ globalData })
require(root + 'components/ai-widget/ai-widget.js')

function mount() {
  const c = {
    data: JSON.parse(JSON.stringify(def.data)),
    setData(o, cb) { Object.assign(this.data, o); if (cb) cb() }
  }
  Object.assign(c, def.methods)
  c.attached = def.lifetimes.attached
  c.detached = def.lifetimes.detached
  c.attached()
  return c
}
function setup() {
  for (const k of Object.keys(storage)) delete storage[k]
  globalData.profiles = [
    { id: 'p1', name: '父亲', plan: '降压药计划', remind: '每日 08:00' },
    { id: 'p2', name: '母亲', plan: '降糖药计划', remind: '餐前 30 分钟' }
  ]
  globalData.convList = []
  delete globalData.activeConvId
  return mount()
}
const touch = (x, y) => ({ touches: [{ clientX: x, clientY: y }] })
const sleep = ms => new Promise(r => setTimeout(r, ms))

test('初始化按 safeArea 计算球位置与窗口尺寸，球右下角不进 tabBar', () => {
  const c = setup()
  assert.equal(c.data.safeTop, 44)
  assert.equal(c.data.safeH, 734)
  assert.equal(c.data.ballX, 375 - 52 - 12)
  assert.equal(c.data.ballY, 734 - 52 - 12)
  assert.equal(c.data.winW, 300)
  assert.equal(c.data.winH, 420)
  assert.equal(c.data.open, false)
})

test('6px 阈值：拖动不误开，纯点击才打开；松手吸附左右边缘并写入 storage', () => {
  const c = setup()
  c.onBallChange({ detail: { x: 300, y: 400, source: 'touch' } })
  c.onBallTouchEnd()
  assert.equal(c.data.ballX, 375 - 52) // 吸附右侧
  assert.equal(c.data.ballY, 400)
  assert.deepEqual(storage.ai_widget_ball_pos, { x: 323, y: 400 })
  c.onBallTap() // 拖动过，不能打开
  assert.equal(c.data.open, false)

  const d = setup()
  d.onBallChange({ detail: { x: 20, y: 300, source: 'touch' } })
  d.onBallTouchEnd()
  assert.equal(d.data.ballX, 0) // 吸附左侧
  d.onBallTap()
  assert.equal(d.data.open, false)
})

test('纯点击打开小窗，球节点由 wx:if 互斥切换且保留最后位置', () => {
  const c = setup()
  const kept = { x: c.data.ballX, y: c.data.ballY }
  c.onBallTap()
  assert.equal(c.data.open, true)
  assert.equal(c.data.winX, 63)
  assert.equal(c.data.winY, 302)
  c.closeWindow()
  assert.equal(c.data.open, false)
  assert.deepEqual({ x: c.data.ballX, y: c.data.ballY }, kept)
})

test('标题栏拖动把窗口 clamp 在 safeArea 内，内容区不受影响', () => {
  const c = setup()
  c.openWindow()
  c.onTitleStart(touch(100, 100))
  c.onTitleMove(touch(5000, 5000))
  assert.equal(c.data.winX, 375 - 300)
  assert.equal(c.data.winY, 734 - 420)
  c.onTitleMove(touch(-5000, -5000))
  assert.equal(c.data.winX, 0)
  assert.equal(c.data.winY, 0)
  c.onTitleEnd()
  assert.equal(storage.ai_widget_win_geom.w, 300)
})

test('缩放 clamp 在 260×320 与右下边界内', () => {
  const c = setup()
  c.setData({ winX: 0, winY: 0 })
  c.onResizeStart(touch(0, 0))
  c.onResizeMove(touch(-500, -500))
  assert.equal(c.data.winW, 260)
  assert.equal(c.data.winH, 320)
  c.onResizeMove(touch(5000, 5000))
  assert.equal(c.data.winW, 375)
  assert.equal(c.data.winH, 734)
  c.onResizeEnd()
  assert.equal(storage.ai_widget_win_geom.w, 375)
})

test('＋号选档案后写入 selected 与 storage，作为上下文并可更换', () => {
  const c = setup()
  c.openProfiles()
  assert.equal(c.data.showProfiles, true)
  assert.equal(c.data.profiles.length, 2)
  c.pickProfile({ currentTarget: { dataset: { id: 'p2' } } })
  assert.equal(c.data.selected.name, '母亲')
  assert.equal(c.data.showProfiles, false)
  assert.equal(storage.ai_widget_selected_profile.id, 'p2')
  const d = mount()
  assert.equal(d.data.selected.id, 'p2') // 跨页恢复
})

test('历史会话与新建：切换恢复消息，记录存 globalData+storage', () => {
  const c = setup()
  // attached 时会自动建一个默认会话，再新建一个是第二个
  c.newConversation()
  const id = c.data.convList[c.data.convList.length - 1].id
  assert.equal(c.data.convTitle, '新会话')
  assert.equal(globalData.activeConvId, id)
  c.setData({ draft: '降压药怎么吃' })
  c.send()
  assert.equal(c.data.messages[0].role, 'user')
  assert.equal(c.data.convTitle, '降压药怎么吃')
  assert.equal(globalData.convList.find(x => x.id === id).messages.length, 1)
  c.newConversation()
  const id2 = c.data.convList.find(x => x.id !== id).id
  assert.equal(c.data.messages.length, 0)
  c.openHistory()
  c.switchConversation({ currentTarget: { dataset: { id } } })
  assert.equal(c.data.messages[0].content, '降压药怎么吃')
  assert.equal(c.data.showHistory, false)
})

test('send 把选中档案带入桩回复，思考中占位与消息落库', async () => {
  const c = setup()
  c.pickProfile({ currentTarget: { dataset: { id: 'p1' } } })
  c.setData({ draft: '我能吃这个药吗' })
  c.send()
  assert.equal(c.data.thinking, true)
  assert.equal(c.data.draft, '')
  await sleep(800)
  assert.equal(c.data.thinking, false)
  assert.equal(c.data.messages.length, 2)
  assert.match(c.data.messages[1].content, /父亲/)
  assert.match(c.data.messages[1].content, /待接入真实 AI 接口/)
  const d = mount()
  assert.equal(d.data.messages.length, 2) // 切页后仍在
})

test('键盘 focus 上移窗口避让，blur 复原且不越 safeArea', () => {
  const c = setup()
  const orig = c.data.winY
  c.onFocus({ detail: { height: 300 } })
  assert.equal(c.data.winY, 48) // (812-300-44) - 420
  c.onBlur()
  assert.equal(c.data.winY, orig)
})
