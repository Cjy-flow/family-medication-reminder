// node --test scripts/test-ai-profiles.cjs
// 运行真实页面和请求封装，只模拟微信运行时和网络响应。
const { test } = require('node:test')
const assert = require('node:assert/strict')
const tick = () => new Promise((resolve) => setImmediate(resolve))
const session = { token: 'test' }
const app = { globalData: {}, requireSession: () => session, getSession: () => session }
let definition
global.getApp = () => app
global.Page = (options) => { definition = options }
require('../miniprogram/pages/ai/ai.js')

const self = { id: 'self', displayName: '本人档案', isOwner: true, status: 'ACTIVE' }
const managed = { id: 'managed', profileType: 'DEPENDENT', displayName: '家人档案', primaryContactUserId: 'me', status: 'ACTIVE' }
const shared = {
  id: 'shared', profileType: 'SELF', displayName: '家人档案', status: 'ACTIVE',
  authorizations: ['VIEW_PROFILE', 'VIEW_REMINDERS']
}

function setup(profiles, relations = []) {
  const currentProfileId = profiles.find((p) => p.isOwner)?.id || ''
  app.globalData = { profileId: currentProfileId }
  const requests = []
  const responses = {
    '/me': { id: 'me', currentProfileId },
    '/medication-profiles': profiles,
    '/family/relations': relations,
    '/ai/ask': { answer: '模拟回答', conversationId: 'chat' },
    '/ai/conversations': []
  }
  global.wx = {
    showModal:o=>o.success({confirm:true}),
    getStorageSync: () => '', setStorageSync() {}, removeStorageSync() {},
    getDeviceInfo: () => ({ platform: 'devtools' }),
    showToast() {}, showLoading() {}, hideLoading() {},
    request(options) {
      const path = options.url.split('/api/v1')[1]
      requests.push({ path, data: options.data })
      const body = responses[path]
      if (typeof body === 'function') return body(options)
      options.success({ statusCode: body ? 200 : 404, data: body })
    }
  }
  const page = { ...definition, data: structuredClone(definition.data),
    setData(patch) { Object.assign(this.data, patch) } }
  page.onLoad()
  page.onShow()
  return { page, responses, requests, choose: (profileId) => {
    page.openProfilePicker()
    assert.equal(page.data.profilePickerOpen, true)
    page.chooseProfile({ currentTarget: { dataset: { profileId } } })
    assert.equal(page.data.profilePickerOpen, false)
  } }
}

test('只有被照护档案时直接选中，快捷提问和追问均指定该档案', async () => {
  const { page, requests } = setup([managed])
  page.submit('加载完成前不可发送')
  await tick()
  assert.equal(page.data.profileName, managed.displayName)
  assert.equal(page.data.caring, true)
  page.useQuick({ currentTarget: { dataset: { text: page.data.quick[0].text } } })
  await tick()
  page.submit('明天呢？')
  await tick()
  const asks = requests.filter((r) => r.path === '/ai/ask')
  assert.deepEqual(asks.map(({ data }) => [data.profileId, data.conversationId]),
    [['managed', undefined], ['managed', 'chat']])
  assert.equal(page.data.messages.at(-1).content, '模拟回答')
  assert.equal(app.globalData.profileId, '')
})

test('独立的同名档案可区分，过滤已归档和权限不完整的档案，按 ID 去重', async () => {
  const missingPermission = { id: 'limited', status: 'ACTIVE', authorizations: ['VIEW_PROFILE'] }
  const { page, choose, requests } = setup([
    managed, self, missingPermission, shared, shared,
    { ...shared, id: 'archived', status: 'ARCHIVED' },
    { ...shared, id: 'limited', authorizations: ['VIEW_REMINDERS'] }
  ])
  await tick()
  assert.equal(page.chatProfileId, 'self')
  assert.deepEqual(page.data.profileOptions.map(p => p.label), ['家人档案 · 我维护', '本人档案 · 本人', '家人档案 · 家人授权'])
  page.submit('我的计划')
  await tick()
  page.setData({ question: '未发送的草稿', attachment: { id: 'photo' } })
  choose('shared')
  assert.deepEqual(page.data.messages, [])
  assert.equal(page.data.question, '')
  assert.equal(page.data.attachment, null)
  page.onShow()
  await tick()
  page.submit('今天有哪些安排？')
  await tick()
  assert.equal(requests.filter(r => r.path === '/ai/ask').at(-1).data.profileId, 'shared')
  assert.equal(requests.filter(r => r.path === '/ai/ask').at(-1).data.conversationId, undefined)
  assert.equal(requests.some((r) => r.path === '/me/current-profile'), false)
  assert.equal(app.globalData.profileId, 'self')
})

test('第七份及以后的档案可选，切换后丢弃旧回答，授权撤销后清空对话', async () => {
  const { page, responses, choose } = setup([self, ...Array.from({ length: 6 }, (_, i) =>
    ({ ...managed, id: 'p' + i })), shared])
  await tick()
  let pending
  responses['/ai/ask'] = (req) => { pending = req }
  page.submit('我的计划')
  choose('shared')
  pending.success({ statusCode: 200, data: { answer: '旧回答', conversationId: 'old' } })
  await tick()
  assert.equal(page.chatProfileId, 'shared')
  assert.deepEqual(page.data.messages, [])
  assert.equal(page.data.sending, false)
  page.submit('家人的计划')
  responses['/medication-profiles'] = [self]
  pending.success({ statusCode: 200, data: { refusal: true, refusalReason: 'NOT_AUTHORIZED' } })
  await tick()
  assert.equal(page.chatProfileId, 'self')
  assert.equal(page.data.conversationId, '')
  assert.deepEqual(page.data.messages, [])
})

test('历史对话标注所属档案，打开后续问使用原档案和对话 ID', async () => {
  const { page, responses, requests } = setup([self, shared])
  await tick()
  responses['/ai/conversations'] = [{ id: 'c1', profileId: 'shared' }, { id: 'c2', profileId: 'removed' }]
  responses['/ai/conversations/c1'] = { id: 'c1', profileId: 'shared', messages: [] }
  page.openHistory()
  await tick()
  assert.deepEqual(page.flatConversations.map((c) => c.profileLabel), ['家人档案 · 家人授权'])
  page.openConversation('c1')
  await tick()
  assert.equal(page.data.selectedProfileId, 'shared')
  page.submit('计划来源是什么？')
  assert.equal(requests.filter(r => r.path === '/ai/ask').at(-1).data.profileId, 'shared')
  assert.equal(requests.filter(r => r.path === '/ai/ask').at(-1).data.conversationId, 'c1')
  await tick()
})

test('无档案时保留公共资料问答，加载失败时不以默认身份发送', async () => {
  const { page, responses, requests } = setup([])
  await tick()
  page.submit('查说明书')
  await tick()
  assert.equal(requests.filter(r => r.path === '/ai/ask').at(-1).data.profileId, undefined)
  responses['/medication-profiles'] = (req) => req.fail(new Error('offline'))
  await page.loadAccount()
  assert.equal(page.data.profileError, true)
  page.submit('重试前不得发送')
  assert.equal(requests.filter((r) => r.path === '/ai/ask').length, 1)
  responses['/medication-profiles'] = [managed]
  await page.loadAccount()
  assert.equal(page.chatProfileId, managed.id)
})

test('切换后延迟完成的图片、转写和历史详情不会带入新对话', async () => {
  const { page, responses, choose } = setup([self, managed])
  await tick()
  let upload
  wx.chooseMedia = (options) => options.success({ tempFiles: [{ tempFilePath: 'test.jpg' }] })
  wx.uploadFile = (options) => { upload = options }
  const bar = require('./ai-composer-fixture.cjs')(page)
  bar.pickImage()
  await tick()
  choose('managed')
  upload.success({ statusCode: 200, data: '{"id":"previous-image"}' })
  await tick()
  assert.equal(page.data.attachment, null)
  let started, stopped
  wx.getRecorderManager = () => ({
    onStart(fn) { started = fn }, onStop(fn) { stopped = fn }, onError() {},
    start() { started() }, stop() { stopped({ tempFilePath: 'test.wav', duration: 800 }) }
  })
  wx.getSetting = o => o.success({ authSetting: { 'scope.record': true } })
  wx.getFileSystemManager = () => ({ readFile: o => o.success({ data: Uint8Array.from(Buffer.from('RIFF0000WAVE')).buffer }) })
  bar.startRecord({ touches: [{ clientY: 120 }] })
  await tick()
  await new Promise(resolve => setTimeout(resolve, 620))
  bar.stopRecord()
  await tick()
  assert.equal(page.data.transcribing, true)
  choose('self')
  upload.success({ statusCode: 200, data: '{"text":"上个档案的问题"}' })
  await tick()
  assert.equal(page.data.question, '')
  assert.equal(page.data.transcribing, false)
  let pending
  responses['/ai/conversations/old'] = (req) => { pending = req }
  page.openConversation('old')
  choose('managed')
  pending.success({ statusCode: 200, data: { id: 'old', profileId: 'self', messages: [] } })
  await tick()
  assert.equal(page.chatProfileId, 'managed')
  assert.equal(page.data.conversationId, '')
})

test('多次刷新乱序返回时，较早的响应不能恢复已撤销授权', async () => {
  const { page, responses } = setup([shared])
  await tick()
  assert.equal(page.chatProfileId, 'shared')
  let pending
  responses['/medication-profiles'] = (req) => { pending = req }
  const first = page.loadAccount()
  responses['/medication-profiles'] = []
  await page.loadAccount()
  pending.success({ statusCode: 200, data: [shared] })
  await first
  assert.equal(page.chatProfileId, '')
  assert.deepEqual(page.data.profileOptions, [])
})

test('同一 ID 的授权行先到，后到的维护身份仍优先，忽略授权记录 ID', async () => {
  const auth = { id: managed.id, status: 'ACTIVE', displayName: '授权名称', authorizations: shared.authorizations }
  const { page, requests } = setup([auth, managed], [
    { id: 'rel1', profileId: managed.id, myRole: 'CAREGIVER', status: 'ACTIVE', authorizations: shared.authorizations }
  ])
  await tick()
  assert.deepEqual(page.data.profileOptions.map(p => [p.id, p.role]), [['managed', '我维护']])
  page.openProfilePicker()
  assert.equal(page.data.profilePickerOpen, false)
  page.submit('当前用药计划')
  assert.equal(requests.filter(r => r.path === '/ai/ask').at(-1).data.profileId, 'managed')
  await tick()
})

test('同名档案重排后仍按点击的 ID 检索，取消不改变对话', async () => {
  const { page, responses, requests, choose } = setup([managed, shared])
  await tick()
  assert.deepEqual(page.data.profileOptions.map(p => [p.id, p.kind]),
    [['managed', '照护型档案'], ['shared', '照护型档案']])
  page.submit('原档案的计划')
  await tick()
  page.openProfilePicker()
  page.closeProfilePicker()
  assert.equal(page.data.conversationId, 'chat')
  responses['/medication-profiles'] = [
    { ...managed, id: 'third' }, managed, shared
  ]
  await page.loadAccount()
  choose('relation-id')
  assert.equal(page.chatProfileId, 'managed')
  choose('shared')
  page.submit('本人档案的计划')
  await tick()
  choose('third')
  page.submit('另一份同名档案的计划')
  await tick()
  assert.deepEqual(requests.filter(r => r.path === '/ai/ask').map(r => r.data.profileId), ['managed','shared','third'])
  assert.equal(requests.some(r => r.path === '/me/current-profile'), false)
})

test('照护人不再从家庭关系追加已交还的本人档案，双方各自只见一项', async () => {
  const copy = { ...shared, isOwner: true, authorizations: [] }
  const relation = { id: 'rel-id', profileId: copy.id, profileName: copy.displayName,
    profileType: 'SELF', myRole: 'CAREGIVER', status: 'ACTIVE', authorizations: shared.authorizations }
  for (const [profile, role, access] of [[managed, '我维护', relation], [copy, '本人', { ...relation, myRole: 'CARED' }]]) {
    const { page, requests } = setup([profile], [access])
    await tick()
    assert.deepEqual(page.data.profileOptions.map(p => [p.id, p.role]), [[profile.id, role]])
    page.openProfilePicker()
    assert.equal(page.data.profilePickerOpen, false)
    assert.equal(requests.some(r => r.path === '/family/relations'), false)
    page.submit('当前计划')
    await tick()
    assert.equal(requests.filter(r => r.path === '/ai/ask').at(-1).data.profileId, profile.id)
  }
})

test('智能问答共用输入栏仍由原页面处理图文、历史、新建和计划录入',async()=>{
  const {page,requests}=setup([self,managed])
  await tick()
  const bar=require('./ai-composer-fixture.cjs')(page)
  const action=key=>{bar.toggleMore();bar.moreAction({currentTarget:{dataset:{key}}})}
  const photos=[]
  wx.chooseMedia=o=>photos.push(o)
  wx.uploadFile=o=>o.success({statusCode:200,data:'{"id":"chat-photo"}'})
  wx.setNavigationBarTitle=()=>{}
  action('camera')
  await photos[0].success({tempFiles:[{tempFilePath:'chat.jpg'}]})
  assert.equal(page.data.attachment.id,'chat-photo')
  bar.toggleVoice();bar.toggleVoice()
  bar.onInput({detail:{value:'  图片问题  '}})
  bar.submit();bar.submit()
  await tick()
  const calls=requests.filter(r=>r.path==='/ai/ask')
  assert.equal(calls.length,1)
  assert.equal(calls[0].data.imageId,'chat-photo')
  assert.equal(calls[0].data.profileId,'self')
  assert.equal(calls[0].data.question,'图片问题')
  assert.equal(page.data.conversationId,'chat')
  action('history')
  assert.ok(requests.some(r=>r.path==='/ai/conversations'))
  page.closeHistory()
  action('new')
  assert.equal(page.data.conversationId,'')
  action('assistant')
  assert.equal(page.data.mode,'assistant')
  bar.detach()
})
