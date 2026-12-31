// 只用合成会话和接口返回值，验证小程序交互；年龄判断和数据归属另由 MockMvc 验证。
const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = require('../miniprogram/utils/api')
const session = { token: 'test-session' }
const app = { globalData: {}, getSession: () => session }
global.getApp = () => app
let component
global.Component = def => { component = def }
require('../miniprogram/components/age-registration/index')
function model(def) {
  return { ...def, data: structuredClone(def.data), setData(values) { Object.assign(this.data, values) } }
}
function form() {
  const result = model({ data: component.data, ...component.methods })
  result.triggerEvent = (name, data) => { result.event = { name, data } }
  return result
}
function page(name) {
  let config
  global.Page = def => { config = def }
  require('../miniprogram/pages/' + name + '/' + name)
  return model(config)
}
const press = (action, index = 0) => ({ currentTarget: { dataset: { action, index } } })
const step = { ticket: 'synthetic', demo: true, verificationReady: true, state: 'NEED_BIRTH' }

test('待注册凭证不进视图数据，申请不重复提交，查询同意结果不重发申请', async () => {
  const c = form()
  c.start(step)
  assert.equal(c.data.ticket, undefined)
  c.setData({ birthDate: '2018-01-02' })
  const calls = []
  api.finishRegistration = async data => {
    calls.push(data)
    return [{ state: 'GUARDIAN_REQUIRED' }, { state: 'PENDING' }, { accessToken: 'ok', userId: 'child' }][calls.length - 1]
  }
  await c.submit(press())
  assert.equal(c.data.locked, true)
  assert.equal(c.event, undefined)
  c.setData({ guardianPhone: '13900000001' })
  await Promise.all([c.submit(press('apply')), c.submit(press('apply'))])
  assert.equal(c.data.state, 'PENDING')
  assert.equal(c.event, undefined)
  await c.submit(press())
  assert.deepEqual(calls.map(x => x.guardianPhone), ['', '13900000001', ''])
  assert.equal(c.event.name, 'complete')
  assert.equal(c.ticket, null)
  assert.equal(c.data.open, false)
})

test('旧账号补录复用本人会话，失败不清空，撤回不触发开户', async () => {
  const c = form()
  c.start({ kind: 'UNKNOWN', state: 'UNKNOWN', demo: true, verificationReady: true })
  c.setData({ birthDate: '2017-01-02' })
  api.completeAge = async () => { throw new Error('网络失败') }
  await c.submit(press())
  assert.equal(c.data.birthDate, '2017-01-02')
  assert.equal(c.data.error, '网络失败')
  api.completeAge = async data => {
    assert.equal(data.ticket, undefined)
    return { state: data.withdraw ? 'WITHDRAWN' : 'PENDING' }
  }
  await c.submit(press())
  await c.submit(press('withdraw'))
  assert.equal(c.data.state, 'WITHDRAWN')
  assert.equal(c.event, undefined)
  c.close()
  assert.equal(c.event.name, 'refresh')
})

test('监护申请需要分别勾选声明和二次确定，取消不发送且不得重复同意', async () => {
  const p = page('age-protection')
  let dialog, calls = 0
  global.wx = { showModal(options) { dialog = options }, showToast() {} }
  p.reload = async () => {}
  api.decideConsent = async (id, data) => {
    assert.equal(id, 'a')
    assert.deepEqual(data, { action: 'APPROVE', relationshipConfirmed: true, noticeAccepted: true })
    calls++
    return { message: '已处理' }
  }
  p.setData({ list: [{ id: 'a', childMask: '139****0002' }] })
  p.decide(press('APPROVE'))
  assert.equal(dialog, undefined)
  p.data.list[0].confirmed = true
  p.decide(press('APPROVE'))
  await dialog.success({ confirm: false })
  assert.equal(calls, 0)
  p.decide(press('APPROVE'))
  const pending = dialog.success({ confirm: true })
  const original = dialog
  p.decide(press('APPROVE'))
  assert.equal(dialog, original)
  await pending
  assert.equal(calls, 1)
})

test('高龄提示按服务端状态显示，暂不需要不跳转，邀请只到家庭页', async () => {
  const p = page('home')
  const urls = []
  global.wx = { navigateTo: options => urls.push(options.url) }
  p.ageVisible = true
  let acknowledgements = 0
  api.ageGuidance = async () => ({ prompt: acknowledgements ? null : 'SENIOR' })
  api.acknowledgeAge = async () => { acknowledgements++ }
  await p.showAgePrompt()
  assert.match(p.data.ageInvite, /建议邀请家人.*关怀模式/)
  p.respondToInvite(press())
  await new Promise(resolve => setImmediate(resolve))
  await p.showAgePrompt()
  assert.equal(p.data.ageInvite, '')
  assert.equal(acknowledgements, 1)
  assert.deepEqual(urls, [])
  api.ageGuidance = async () => ({ prompt: 'TEEN' })
  await p.showAgePrompt()
  assert.match(p.data.ageInvite, /监护人/)
  p.respondToInvite({ currentTarget: { dataset: { invite: true } } })
  assert.deepEqual(urls, ['/pages/family/family?inviteFamily=1'])
})
