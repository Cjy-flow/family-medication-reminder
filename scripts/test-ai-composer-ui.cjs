/**
 * AI 助手输入条改版回归（参照豆包样式）：
 * - 白底胶囊：左侧相机、中间「发消息或按住说话...」、右侧声波与加号；不显示「内容由AI生成，注意核实」提示语
 * - 点击最右加号：输入区贴底成为底部面板，加号变 ×，下方升起相机 / 相册 / 文件三个磁贴
 * - 输入文字（或选好图片）后：最右加号变为系统主色蓝色（#2B7DE9）圆形发送箭头
 */
const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')

const apiPath = require.resolve('../miniprogram/utils/api')
const uploads = []
require.cache[apiPath] = {
  id: apiPath, filename: apiPath, loaded: true,
  exports: { uploadAiImage: async (filePath) => { uploads.push(filePath); return { id: 'img-' + uploads.length } } }
}

const session = { token: 'test' }
global.getApp = () => ({ getSession: () => session })
const wxCalls = { media: [], file: [], tips: [] }
global.wx = {
  showModal(o) { o.success({confirm:true}) },
  hideKeyboard() {},
  showToast(o) { wxCalls.tips.push(o.title) },
  chooseMedia(o) { wxCalls.media.push(o) },
  chooseMessageFile(o) { wxCalls.file.push(o) }
}
const mountComposer = require('./ai-composer-fixture.cjs')
const root = path.join(__dirname, '../miniprogram')
const wxml = fs.readFileSync(path.join(root, 'components/ai-composer/index.wxml'), 'utf8')
const wxss = fs.readFileSync(path.join(root, 'components/ai-composer/index.wxss'), 'utf8')

function setup(props = {}) {
  const events = []
  const host = { data: { question: '', attachment: null, voiceMode: false, sending: false, uploading: false, ...props } }
  host.onDraft = (e) => { const d = e.detail; events.push(['draft', d]); Object.assign(host.data, d) }
  host.onComposerSubmit = (e) => events.push(['submit', e.detail])
  host.onComposerAction = (e) => events.push(['action', e.detail])
  host.onComposerMenu = (e) => events.push(['menu', e.detail])
  host.keyboardChange = () => {}
  const c = mountComposer(host)
  return { c, host, events }
}

test('模板：左侧相机、占位文案、右侧声波与加号齐全且顺序正确，不显示 AI 提示语', () => {
  assert.ok(wxml.includes('发消息或按住说话...'), '占位文案应为「发消息或按住说话...」')
  assert.ok(!wxml.includes('内容由AI生成'), '输入条下方不应再显示「内容由AI生成，注意核实」')
  assert.ok(wxml.includes('wx:if="{{!moreOpen && voiceMode}}" class="composer-hint"'), '提示行只在语音输入时显示')
  assert.ok(wxml.includes('按住说话，松开转成文字 · 上滑取消'), '语音模式保留按住说话提示')
  assert.match(wxss, /\.composer\s*\{[^}]*padding:\s*8rpx 26rpx calc\(96rpx \+ env\(safe-area-inset-bottom\)\)/, '输入条应跟随通栏 Tab 下移（88rpx + 8rpx 间隙）')
  const camera = wxml.indexOf('bar-icon bar-camera')
  const input = wxml.indexOf('<input')
  const voice = wxml.indexOf('class="bar-icon mode-toggle"')
  const more = wxml.indexOf('class="bar-icon bar-more"')
  assert.ok(camera > 0 && camera < input, '相机按钮应在输入框左侧')
  assert.ok(voice > input && voice < more, '声波按钮应在输入框右侧、加号左侧')
  assert.ok(wxml.includes('aria-label="{{moreOpen ? \'收起面板\' : \'更多\'}}"'), '加号展开后应可收起')
  assert.ok(wxml.includes('wx:if="{{moreOpen}}" class="ic-close"'), '面板展开时最右加号变为 ×')
})

test('模板与样式：底部面板含相机 / 相册 / 文件三个磁贴，带从底部升起的动画', () => {
  const panel = wxml.match(/<view wx:if="\{\{!floating\}\}" class="tile-panel[\s\S]*?<\/view>\s*<\/view>\s*<\/view>/)
  assert.ok(panel, '应存在页内底部磁贴面板')
  const keys = [...panel[0].matchAll(/data-key="(\w+)"/g)].map(m => m[1])
  assert.deepEqual(keys, ['camera', 'album', 'file'], '页内面板依次为相机、相册、文件')
  for (const label of ['相机', '相册', '文件']) assert.ok(panel[0].includes(`>${label}</text>`), '磁贴文案应包含：' + label)
  assert.ok(/\.tile-panel\s*\{[^}]*translateY\(64rpx\)/.test(wxss), '面板收起时应在下方并隐藏')
  assert.ok(/\.tile-panel\.is-open\s*\{[^}]*translateY\(0\)/.test(wxss), '展开时面板应升到位')
  assert.ok(wxss.includes('@keyframes composer-rise'), '展开应有从底部升起的动画')
  assert.ok(/\.composer--sheet\s*\{[^}]*position:\s*fixed[^}]*bottom:\s*0/.test(wxss), '展开后输入区贴底成为底部面板')
  assert.ok(/\.tile\s*\{[^}]*background:\s*#ececef/.test(wxss), '磁贴应为浅灰圆角块')
  assert.ok(/\.tile\s*\{[^}]*border-radius:\s*32rpx/.test(wxss))
})

test('模板与样式：输入文字后最右加号变为系统主色蓝色圆形发送箭头，不使用绿色', () => {
  assert.ok(wxml.includes('wx:if="{{!voiceMode && (question || attachment)}}"'), '有文字或图片时展示发送按钮')
  assert.ok(wxml.includes('class="bar-icon bar-send"'), '发送按钮沿用 bar-send')
  assert.ok(/\.bar-send\s*\{[^}]*border-radius:\s*50%/.test(wxss), '发送按钮应为圆形')
  assert.ok(/\.bar-send\s*\{[^}]*background:\s*#2B7DE9/.test(wxss), '发送按钮应为系统主色蓝 #2B7DE9')
  assert.ok(!/#(?:07c160|2ecc71|22c55e|1db954|34c759)/i.test(wxss), '发送按钮不应使用绿色')
  const encoded = wxss.match(/data:image\/svg\+xml;base64,([A-Za-z0-9+/=]+)/)
  assert.ok(encoded, '发送箭头使用内联 SVG')
  const arrowSvg = Buffer.from(encoded[1], 'base64').toString('utf8')
  assert.ok(arrowSvg.includes('stroke="#ffffff"'), '箭头应为白色')
  assert.ok(/M12 21V4/.test(arrowSvg), '发送箭头应为向上的箭头')
})

test('点击加号展开面板，再点变 × 收起；开始输入时自动收起面板', () => {
  const { c, host, events } = setup()
  c.toggleMore()
  assert.equal(c.data.moreOpen, true)
  assert.deepEqual(events.at(-1), ['menu', { open: true }])
  c.onInput({ detail: { value: '你好' } })
  assert.equal(c.data.moreOpen, false, '输入文字时应自动收起面板')
  assert.equal(host.data.question, '你好')
  c.toggleMore()
  c.toggleMore()
  assert.equal(c.data.moreOpen, false, '再次点击 × 应收起面板')
  assert.deepEqual(events.at(-1), ['menu', { open: false }])
})

test('相机 / 相册 / 文件三个磁贴分别调用相机、相册与聊天文件，选完上传并生成附件', async () => {
  const { c, host, events } = setup()
  // 相机
  c.toggleMore()
  c.moreAction({ currentTarget: { dataset: { key: 'camera' } } })
  assert.equal(c.data.moreOpen, false, '选入口后应收起面板')
  assert.deepEqual(wxCalls.media.at(-1).sourceType, ['camera'])
  await wxCalls.media.at(-1).success({ tempFiles: [{ tempFilePath: '/tmp/cam.jpg', size: 100 }] })
  assert.equal(host.data.attachment.path, '/tmp/cam.jpg')
  assert.equal(host.data.attachment.id, 'img-' + uploads.length)

  // 相册
  c.toggleMore()
  c.moreAction({ currentTarget: { dataset: { key: 'album' } } })
  assert.deepEqual(wxCalls.media.at(-1).sourceType, ['album'])
  await wxCalls.media.at(-1).success({ tempFiles: [{ tempFilePath: '/tmp/album.jpg', size: 100 }] })
  assert.equal(host.data.attachment.path, '/tmp/album.jpg')

  // 文件：只挑图片，走同一条上传链路
  c.toggleMore()
  c.moreAction({ currentTarget: { dataset: { key: 'file' } } })
  assert.equal(wxCalls.file.length, 1)
  assert.equal(wxCalls.file[0].type, 'image')
  await wxCalls.file[0].success({ tempFiles: [{ path: '/tmp/prescription.png', size: 100 }] })
  assert.equal(host.data.attachment.path, '/tmp/prescription.png')
  assert.ok(events.some(e => e[0] === 'draft' && e[1].uploading === true))
})

test('输入文字后可发送，清空后恢复相机/声波/加号布局', async () => {
  const { c, host, events } = setup()
  c.onInput({ detail: { value: '布洛芬怎么吃' } })
  assert.equal(host.data.question, '布洛芬怎么吃')
  c.submit()
  assert.deepEqual(events.at(-1), ['submit', { text: '布洛芬怎么吃' }])
  // 清空后无内容：不显示发送按钮（模板 wx:if 条件不再成立）
  c.onInput({ detail: { value: '' } })
  assert.equal(host.data.question, '')
  c.submit()
  assert.equal(events.at(-1)[0], 'draft', '空输入不应触发提交')
})