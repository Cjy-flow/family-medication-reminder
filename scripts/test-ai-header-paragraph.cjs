/**
 * AI 助手页改版回归：
 * 1. 顶部：最左两道横杠（打开左侧历史对话）、第二个新建对话图标（参考图样式）、
 *    正中「用药问答」、最右喇叭（自动朗读开关）
 * 2. 点击喇叭：已关闭自动朗读 / 已开启自动朗读；开启时 AI 生成回答后自动朗读
 * 3. AI 回复按段渲染；长按任意一段弹出悬浮菜单：朗读 / 复制 / 追问 / 选择文字；
 *    点「朗读」可反复重读该段
 */
const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')

const tick = () => new Promise((resolve) => setImmediate(resolve))
const wxml = fs.readFileSync(path.join(__dirname, '../miniprogram/pages/ai/ai.wxml'), 'utf8')
const wxss = fs.readFileSync(path.join(__dirname, '../miniprogram/pages/ai/ai.wxss'), 'utf8')

const session = { token: 'test' }
const storage = {}
const toasts = []
const clipboards = []
let vibrated = 0
const app = { globalData: {}, requireSession: () => session, getSession: () => session }
let definition
global.getApp = () => app
global.wx = {
  getStorageSync: (key) => storage[key],
  setStorageSync: (key, value) => { storage[key] = value },
  removeStorageSync: (key) => { delete storage[key] },
  getWindowInfo: () => ({ windowWidth: 375, windowHeight: 700 }),
  vibrateShort: () => { vibrated++ },
  showToast: (o) => { toasts.push(o.title) },
  setClipboardData: (o) => { clipboards.push(o.data); if (o.success) o.success() },
  showLoading() {}, hideLoading() {},
  showModal() {},
  request() {}
}
global.Page = (options) => { definition = options }
require('../miniprogram/pages/ai/ai.js')

const ANSWER = '第一段：按医嘱每天早饭后服用。\n\n第二段：服药期间避免饮酒。\n第三段：如出现不适请及时就医。'

const profile = { id: 'self', displayName: '我的档案', isOwner: true, status: 'ACTIVE', profileType: 'SELF' }

async function setup() {
  toasts.length = 0
  clipboards.length = 0
  vibrated = 0
  for (const key of Object.keys(storage)) delete storage[key]
  const responses = {
    '/me': { id: 'me', currentProfileId: 'self' },
    '/medication-profiles': [profile],
    '/ai/ask': { answer: ANSWER, conversationId: 'chat' },
    '/ai/conversations': []
  }
  global.wx.request = (options) => {
    const route = options.url.split('/api/v1')[1]
    const body = typeof responses[route] === 'function' ? responses[route](options) : responses[route]
    options.success({ statusCode: body ? 200 : 404, data: body || {} })
  }
  const page = {
    ...definition,
    data: structuredClone(definition.data),
    setData(patch) { Object.assign(this.data, patch) }
  }
  page.onLoad()
  page.onShow()
  await tick()
  // 用可观测的替身替换朗读器，避免真去请求语音接口
  page.replySpeech = {
    plays: [],
    stops: 0,
    play(id, text) { this.plays.push([id, text]) },
    stop() { this.stops++ }
  }
  page.stopReplySpeech = () => page.replySpeech.stop()
  app.stopAiSpeech = page.stopReplySpeech
  return { page, responses }
}

function press(page, index, x = 140, y = 320) {
  const message = page.data.messages.filter(m => m.role === 'assistant').at(-1)
  page.onParagraphLongPress({
    currentTarget: { dataset: { msgId: message.id, index } },
    touches: [{ clientX: x, clientY: y }]
  })
  return message
}

function act(page, action) {
  page.onParaMenuAction({ currentTarget: { dataset: { action } } })
}

test('模板：左侧两道横杠打开历史、第二个新建对话用参考图图标、标题居中、最右喇叭', () => {
  const history = wxml.indexOf('bindtap="openHistory"')
  const create = wxml.indexOf('bindtap="newChat"')
  const title = wxml.indexOf('>用药问答<')
  const speaker = wxml.indexOf('bindtap="toggleAutoSpeak"')
  assert.ok(history > 0 && history < create, '两条横杠应在最左边，且位于新建按钮之前')
  assert.ok(create < title && title < speaker, '用药问答在中间，喇叭在最右')
  assert.equal((wxml.match(/class="ic-menu-bar"/g) || []).length, 2, '历史按钮是两条横杠')
  assert.ok(wxml.includes('class="nav-btn" bindtap="newChat"'), '新建对话按钮仍是第二个')
  assert.ok(wxml.includes('class="ic ic-compose"'), '新建对话按钮改为参考图的方框+铅笔图标')
  assert.ok(!wxml.includes('ic-history'), '旧的三横杠历史图标已替换')
  assert.ok(wxml.includes('class="head-center"'), '标题区独立居中')
  assert.ok(/\.head-center\s*\{[^}]*position:\s*absolute[^}]*left:\s*50%[^}]*translate\(-50%,\s*-50%\)/.test(wxss), '标题应绝对居中')
  assert.ok(wxml.includes('class="nav-btn speaker-btn'), '最右是喇叭按钮')
  assert.ok(/\.ic-speaker--on\s*\{[^}]*background-image/.test(wxss) && wxss.includes('data:image/svg+xml;base64,'), '喇叭图标内联 SVG')
  const blue = wxss.match(/\.ic-speaker--on\s*\{[^}]*base64,([A-Za-z0-9+/=]+)/)
  assert.ok(blue && Buffer.from(blue[1], 'base64').toString('utf8').includes('#2f7bf6'), '开启时喇叭为系统主色蓝')
  const gray = wxss.match(/\.ic-speaker--off\s*\{[^}]*base64,([A-Za-z0-9+/=]+)/)
  assert.ok(gray && Buffer.from(gray[1], 'base64').toString('utf8').includes('#aab0bc'), '关闭时喇叭为灰色')
  assert.ok(/\.ic-speaker--off::after\s*\{[^}]*rotate\(-45deg\)/.test(wxss), '关闭时加斜杠表示静音')
})

test('模板：AI 回复按段渲染，带有选择文字模式；悬浮菜单含朗读 / 复制 / 追问 / 选择文字', () => {
  assert.ok(wxml.includes('wx:for="{{item.paragraphs}}"'), 'AI 回复按段落循环')
  assert.ok(wxml.includes('bindlongpress="onParagraphLongPress"'), '段落支持长按')
  assert.ok(wxml.includes('user-select="{{item.selectingKey === p.key}}"'), '仅选择文字模式的段落开启原生选择')
  const menu = wxml.match(/<view class="para-menu"[\s\S]*?<\/view>\s*<\/block>/)
  assert.ok(menu, '存在悬浮菜单')
  const actions = [...menu[0].matchAll(/data-action="(\w+)"/g)].map(m => m[1])
  assert.deepEqual(actions, ['speak', 'copy', 'followup', 'select'])
  for (const label of ['朗读', '复制', '追问', '选择文字']) assert.ok(menu[0].includes(`<text>${label}</text>`), '菜单含：' + label)
  assert.ok(/\.para-menu\s*\{[^}]*position:\s*fixed/.test(wxss), '菜单为悬浮定位')
  assert.ok(/\.bubble-para\s*\{[^}]*display:\s*block/.test(wxss), '每段独立成块')
})

test('右上角喇叭：点击依次提示「已关闭自动朗读」「已开启自动朗读」并记住设置', async () => {
  const { page } = await setup()
  assert.equal(page.data.autoSpeak, true, '默认开启自动朗读')
  page.toggleAutoSpeak()
  assert.equal(page.data.autoSpeak, false)
  assert.equal(storage.autoSpeakAi, false)
  assert.equal(toasts.at(-1), '已关闭自动朗读')
  page.toggleAutoSpeak()
  assert.equal(page.data.autoSpeak, true)
  assert.equal(storage.autoSpeakAi, true)
  assert.equal(toasts.at(-1), '已开启自动朗读')
})

test('AI 生成对话时自动朗读：开启时朗读整段回答，关闭后不再自动读', async () => {
  const { page } = await setup()
  page.submit('这个药怎么吃？')
  await tick()
  assert.equal(page.replySpeech.plays.length, 1, '开启时应自动朗读 AI 生成的回答')
  assert.equal(page.replySpeech.plays[0][1], ANSWER)

  page.toggleAutoSpeak()
  page.submit('再问一次')
  await tick()
  assert.equal(page.replySpeech.plays.length, 1, '关闭后新回答不应自动朗读')

  page.toggleAutoSpeak()
  page.submit('再问第三次')
  await tick()
  assert.equal(page.replySpeech.plays.length, 2, '重新开启后新回答恢复自动朗读')
})

test('长按某段弹出悬浮菜单：朗读可反复重读这一段，不影响其他段', async () => {
  const { page } = await setup()
  page.submit('这个药怎么吃？')
  await tick()
  const msg = press(page, 1) // 长按第二段
  assert.equal(msg.paragraphs.length, 3, '回答被拆成 3 段')
  assert.deepEqual(msg.paragraphs.map(p => p.text), ['第一段：按医嘱每天早饭后服用。', '第二段：服药期间避免饮酒。', '第三段：如出现不适请及时就医。'])
  assert.ok(page.data.paraMenu)
  assert.equal(page.data.paraMenu.text, '第二段：服药期间避免饮酒。')
  assert.equal(page.data.paraMenu.msgId, msg.id)
  assert.equal(vibrated, 1)
  assert.ok(page.data.paraMenu.left >= 10 && page.data.paraMenu.left <= 375 - 212 - 10, '菜单不超出屏幕')
  assert.ok(page.data.paraMenu.top >= 60 && page.data.paraMenu.top < 700, '菜单显示在可点区域内')

  page.replySpeech.plays.length = 0
  act(page, 'speak')
  assert.equal(page.data.paraMenu, null, '点击后收起菜单')
  assert.deepEqual(page.replySpeech.plays, [['p:' + msg.id + ':1', '第二段：服药期间避免饮酒。']])

  // 再次长按同一段并点朗读：重新从头读这一段
  press(page, 1)
  act(page, 'speak')
  assert.equal(page.replySpeech.plays.length, 2)
  assert.equal(page.replySpeech.plays[1][1], '第二段：服药期间避免饮酒。')
})

test('悬浮菜单：复制当前段、追问引用当前段、选择文字进入原生选择模式', async () => {
  const { page } = await setup()
  page.submit('这个药怎么吃？')
  await tick()

  press(page, 0)
  act(page, 'copy')
  assert.deepEqual(clipboards, ['第一段：按医嘱每天早饭后服用。'])
  assert.equal(page.data.paraMenu, null)

  press(page, 1)
  act(page, 'followup')
  assert.equal(page.data.paraMenu, null)
  assert.equal(page.data.question, '关于「第二段：服药期间避免饮酒。」，')
  assert.equal(page.data.voiceMode, false)
  assert.equal(toasts.at(-1), '已引用该段，请继续输入追问')

  const msg = press(page, 2)
  act(page, 'select')
  assert.equal(page.data.paraMenu, null)
  assert.equal(toasts.at(-1), '长按该段文字即可选择部分内容')
  let selected = page.data.messages.find(m => m.id === msg.id)
  assert.equal(selected.selectingKey, 'p2', '该段进入选择文字模式（开启 user-select）')

  // 选择模式下的再次长交由系统原生选择处理，不再弹自定义菜单
  const before = vibrated
  page.onParagraphLongPress({ currentTarget: { dataset: { msgId: msg.id, index: 2 } }, touches: [{ clientX: 100, clientY: 200 }] })
  assert.equal(page.data.paraMenu, null)
  assert.equal(vibrated, before)
  // 轻点该段退出选择模式
  page.onParagraphTap({ currentTarget: { dataset: { msgId: msg.id } } })
  selected = page.data.messages.find(m => m.id === msg.id)
  assert.equal(selected.selectingKey, '')

  // 页面滚动时收起菜单
  press(page, 0)
  assert.ok(page.data.paraMenu)
  page.onBodyScroll()
  assert.equal(page.data.paraMenu, null)
})

test('打开历史对话后，历史里的 AI 回复同样按段支持长按菜单', async () => {
  const { page, responses } = await setup()
  responses['/ai/conversations'] = [{ id: 'c1', profileId: 'self', title: '旧对话' }]
  responses['/ai/conversations/c1'] = {
    id: 'c1', profileId: 'self',
    messages: [
      { id: 'h1', role: 'USER', content: '旧问题' },
      { id: 'h2', role: 'ASSISTANT', content: '旧回答第一段。\n旧回答第二段。', citations: [] }
    ]
  }
  page.openHistory()
  await tick()
  page.openConversation('c1')
  await tick()
  const reply = page.data.messages.find(m => m.role === 'assistant')
  assert.equal(reply.paragraphs.length, 2)
  assert.equal(reply.paragraphs[1].text, '旧回答第二段。')
  page.onParagraphLongPress({ currentTarget: { dataset: { msgId: 'h2', index: 1 } }, touches: [{ clientX: 180, clientY: 300 }] })
  assert.equal(page.data.paraMenu.text, '旧回答第二段。')
  act(page, 'copy')
  assert.equal(clipboards.at(-1), '旧回答第二段。')
})