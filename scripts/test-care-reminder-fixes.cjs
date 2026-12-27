const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
const app = { globalData: {} }
global.getApp = () => app
global.wx = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }

const pages = {}
for (const name of ['home', 'reminders', 'family', 'channels', 'reminder-detail']) {
  global.Page = def => { pages[name] = def }
  require('../miniprogram/pages/' + name + '/' + name)
}
function page(name) {
  const def = pages[name]
  return { ...def, data: JSON.parse(JSON.stringify(def.data)), setData(data) {
    for (const [k, v] of Object.entries(data)) {
      const fields = k.split('.')
      const last = fields.pop()
      fields.reduce((value, field) => value[field], this.data)[last] = v
    }
  } }
}

const managed = id => ({ id, displayName: '同名', profileType: 'DEPENDENT', primaryContactUserId: 'a' })

test('多份同名照护档案不自动选错，首页按 ID 导航，保留本人的全局档案', async () => {
  const profiles = [managed('first'), managed('second')]
  const calls = []
  api.getMe = async () => ({ id: 'a' })
  api.listProfiles = async () => profiles
  api.listReminders = async (_, id) => { calls.push(id); return [] }
  const home = page('home')
  await home.load()
  assert.deepEqual(home.data.careEntries.map(p => p.id), ['first', 'second'])
  assert.equal(home.data.hasProfile, false)
  assert.deepEqual(calls, [])
  profiles.push({ id: 'own', isOwner: true, displayName: '自己' })
  await home.load()
  assert.deepEqual(calls, ['own'])
  wx.switchTab = ({ url }) => assert.equal(url, '/pages/reminders/reminders')
  home.goCareReminders({ currentTarget: { dataset: { id: 'second' } } })
  await page('reminders').load(app.globalData.reminderProfileId)
  assert.deepEqual(calls, ['own', 'second'])
  assert.equal(app.globalData.profileId, 'own')
})

test('提醒读取失败时清空上一个账号的任务，可原地重试', async () => {
  const home = page('home')
  home.data.todayList = [{ id: 'previous' }]
  api.getMe = async () => ({ id: 'a' })
  api.listProfiles = async () => [managed('mine')]
  api.listReminders = async () => { throw new Error('offline') }
  await home.load()
  assert.equal(home.data.loadError, true)
  assert.deepEqual(home.data.todayList, [])
  assert.equal(home.data.profileId, '')
  api.listReminders = async () => []
  await home.load()
  assert.equal(home.data.loadError, false)
  assert.equal(home.data.profileId, 'mine')
})

test('转交后不能仅靠原联系人身份进入提醒，无权时不回退到本人', async () => {
  const old = { ...managed('family'), ownerUserId: 'b', authorizations: ['VIEW_PROFILE'] }
  api.getMe = async () => ({ id: 'a', currentProfileId: 'own' })
  api.listProfiles = async () => [old, { id: 'own', isOwner: true }]
  let requests = 0
  api.listReminders = async () => { requests++; return [] }
  const reminders = page('reminders')
  await reminders.load('family')
  assert.equal(requests, 0)
  assert.equal(reminders.data.profileId, '')
  assert.deepEqual(reminders.data.options.map(p => p.id), ['own'])
})

test('代记需要显式同意，每次审批默认关闭，后续补发计划不扩大授权', async () => {
  const family = page('family')
  family.load = () => {}
  wx.pageScrollTo = () => {}
  const sent = []
  api.approveCareRequest = async (_, data) => {
    sent.push(data)
    return { profileId: 'shared', status: 'APPROVED' }
  }
  const request = { id: 'request', offeredProfileId: 'shared', attachedPlans: [{ token: 'plan' }] }
  family.openApproveWith(request)
  await family.submitApprove()
  assert.equal(sent[0].allowConfirmMedication, undefined)
  family.openApproveWith(request)
  family.toggleAllowConfirm()
  await Promise.all([family.submitApprove(), family.submitApprove()])
  assert.equal(sent.length, 2)
  assert.equal(sent[1].allowConfirmMedication, true)
  assert.equal(sent[1].allowPlanCreation, false)
  family.openApproveWith({ ...request, plansOnly: true })
  assert.equal(family.data.approveAllowConfirm, false)
  family.toggleAllowConfirm()
  await family.submitApprove()
  assert.equal(sent[2].allowConfirmMedication, undefined)
  assert.deepEqual(sent[2].confirmedPlanTokens, ['plan'])
})

test('只读任务不显示确认或补记，不发起提交，延后受次数和实际截止时间限制', () => {
  const detail = page('reminder-detail')
  const at = minutes => new Date(Date.now() + minutes * 60000).toISOString().slice(0, 19)
  const item = { status: 'MISSED', scheduledAt: at(-60), canRecord: false }
  let attempts = 0
  wx.showModal = () => { attempts++ }
  detail.fill(item)
  detail.act({ currentTarget: { dataset: { action: 'TAKEN' } } })
  assert.equal(attempts, 0)
  assert.equal(detail.data.item.canConfirm, false)
  detail.fill({ ...item, canRecord: true })
  assert.equal(detail.data.item.canConfirm, true)
  const now = require('../miniprogram/utils/format').todayStr()
  const pending = { canRecord: true, status: 'PENDING', scheduledAt: now + 'T00:00:00', postponeRemaining: 1 }
  assert.equal(detail.canPostpone({ ...pending, warningAt: now + 'T00:01:00' }), false)
  assert.equal(detail.canPostpone({ ...pending, warningAt: '2099-01-01T00:00:00' }), true)
  assert.equal(detail.canPostpone({ ...pending, warningAt: '2099-01-01T00:00:00', postponeRemaining: 0 }), false)
})

test('微信拒绝授权不请求后端，同意后只登记一次，停止失败不显示假成功', async () => {
  const ch = page('channels')
  const settings = { wechatTemplate: 'notice', hasSubscription: true, wechatCredits: 1 }
  ch.data.settings = { ...settings }
  api.getChannels = async () => ({ ...settings })
  api.getDeliveryHistory = async () => [{ channel: 'SMS_DEMO', status: 'SIMULATED' }]
  const events = []
  let choice = 'reject'
  wx.requestSubscribeMessage = ({ success }) => success({ notice: choice })
  wx.login = ({ success }) => { events.push('login'); success({ code: 'test' }) }
  wx.showToast = ({ title }) => events.push(title)
  api.subscribeReminder = async (code, template) => events.push([code, template])
  await ch.subscribe()
  assert.deepEqual(events, [])
  assert.match(ch.data.subscriptionError, /未授权/)
  choice = 'accept'
  await Promise.all([ch.subscribe(), ch.subscribe()])
  assert.deepEqual(events, ['login', ['test', 'notice'], '已登记一次订阅'])
  assert.equal(ch.data.deliveries[0].statusText, '已模拟')
  api.cancelReminderSubscription = async () => { throw new Error('offline') }
  await ch.cancelSubscription()
  assert.equal(ch.data.settings.hasSubscription, true)
  assert.match(ch.data.subscriptionError, /停止失败/)
  assert.equal(events.length, 3)
  api.cancelReminderSubscription = async () => {}
  await ch.cancelSubscription()
  assert.equal(ch.data.settings.hasSubscription, false)
  assert.equal(ch.data.settings.wechatCredits, 0)
})
