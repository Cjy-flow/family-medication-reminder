const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
const app = { globalData: {} }
global.getApp = () => app
global.wx = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }

const pages = {}
for (const name of ['home', 'reminders', 'family', 'channels', 'reminder-detail', 'profiles']) {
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
  assert.deepEqual(home.data.profileOptions.map(p => p.id), ['', 'first', 'second'])
  assert.equal(home.data.hasProfile, false)
  assert.deepEqual(calls, [])
  profiles.push({ id: 'own', isOwner: true, displayName: '自己' })
  await home.load()
  assert.deepEqual(calls, ['own'])
  wx.switchTab = ({ url }) => assert.equal(url, '/pages/reminders/reminders')
  await home.switchHomeProfile({ detail: { value: '2' } })
  assert.equal(home.data.profileId, 'second')
  assert.equal(home.data.profileCode, 'second')
  home.goReminders()
  await page('reminders').load(app.globalData.reminderProfileId)
  assert.deepEqual(calls, ['own', 'second', 'second'])
  assert.equal(app.globalData.profileId, 'own')
})

test('代管与授权档案共存时首页只展示当前档案，提醒、管理、记录和统计沿用同一 ID', async () => {
  const home = page('home')
  const managedProfile = { ...managed('profile-111111'), displayName: '测试代管档案' }
  const shared = { id: 'profile-222222', displayName: '测试授权档案', ownerUserId: 'other',
    authorizations: ['VIEW_REMINDERS'] }
  const day = require('../miniprogram/utils/format').todayStr()
  const routes = []
  wx.navigateTo = ({ url }) => routes.push(url)
  wx.showToast = ({ title }) => routes.push(title)
  const rows = [managedProfile, shared, shared].map((p, i) => ({
    id: 'task-' + i, profileId: p.id, scheduledAt: day + 'T0' + (7 + i) + ':00:00', status: 'PENDING'
  }))
  api.getMe = async () => ({ id: 'a', displayName: '测试账号' })
  api.listProfiles = async () => [shared, managedProfile]
  api.listReminders = async () => rows
  await home.load()
  assert.equal(home.data.profileId, managedProfile.id)
  assert.equal(home.data.profileName, managedProfile.displayName)
  assert.equal(home.data.profileOptions[home.data.profileIndex].id, managedProfile.id)
  assert.equal(home.data.pendingCount, 1)
  home.goRecords()
  home.goStatistics()
  home.goProfiles()
  assert.deepEqual(routes, ['records', 'statistics', 'profiles'].map(name =>
    '/pages/' + name + '/' + name + '?profileId=' + managedProfile.id))
  const profiles = page('profiles')
  profiles.loadProfileData = () => {}
  profiles.onLoad({ profileId: managedProfile.id })
  await profiles.load()
  assert.equal(profiles.data.current.id, managedProfile.id)

  await home.switchHomeProfile({ detail: { value: 0 } })
  api.listProfiles = async () => [managedProfile, shared]
  await home.load()
  assert.equal(home.data.profileId, shared.id)
  assert.equal(home.data.profileName, shared.displayName)
  assert.equal(home.data.profileCode, '222222')
  assert.equal(home.data.profileOptions[home.data.profileIndex].id, shared.id)
  assert.equal(home.data.pendingCount, 2)
  assert.ok(home.data.todayList.every(row => row.profileId === shared.id))
  assert.equal(home.data.next.profileId, shared.id)
  assert.ok(home.data.viewOnly)
  assert.equal(app.globalData.profileId, '')
  home.goRecords()
  assert.match(routes.at(-1), /没有查看/)
  assert.ok(!JSON.stringify(home.careReadingItems()).includes(managedProfile.displayName))

  shared.authorizations = ['VIEW_PROFILE']
  await home.load()
  assert.equal(home.data.profileId, '')
  assert.equal(home.data.hasProfile, false)
  assert.equal(home.data.pendingCount, 0)
  assert.deepEqual(home.data.todayList, [])
  assert.deepEqual(home.data.profileOptions.map(row => row.id), ['', managedProfile.id])
})

test('切换首页档案时丢弃上一档案迟到的提醒响应，切换账号时清除旧选择', async () => {
  const home = page('home')
  const own = { id: 'own', isOwner: true, displayName: '测试本人档案' }
  const other = { id: 'other', displayName: '测试家人档案', authorizations: ['VIEW_REMINDERS'] }
  const day = require('../miniprogram/utils/format').todayStr()
  api.getMe = async () => ({ id: 'a' })
  api.listProfiles = async () => [own, other]
  api.listReminders = async () => []
  await home.load()
  let release
  api.listReminders = async (_, id) => id === 'own'
    ? new Promise(resolve => { release = resolve }) : []
  const previous = home.load()
  await new Promise(resolve => setImmediate(resolve))
  await home.switchHomeProfile({ detail: { value: 1 } })
  release([{ id: 'late', profileId: 'own', scheduledAt: day + 'T08:00:00', status: 'PENDING' }])
  await previous
  assert.equal(home.data.profileId, other.id)
  assert.equal(home.data.pendingCount, 0)
  assert.deepEqual(home.data.todayList, [])
  api.getMe = async () => ({ id: 'b' })
  api.listReminders = async () => []
  await home.load()
  assert.equal(home.data.profileId, own.id)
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

test('档案列表同名不合并，搜索与选中按 ID，旧库存响应不能覆盖当前成员', async () => {
  const p = page('profiles')
  api.getMe = async () => ({id:'a',currentProfileId:'mine'})
  const mine = {id:'mine',displayName:'本人',isOwner:true,profileType:'DEPENDENT'}
  api.listProfiles = async () => [mine, managed('one'), managed('two'), managed('two')]
  api.listFamilyRelations = async () => []
  let finish
  api.listProfileMedicines = async id => id==='one' ? new Promise(resolve=>{finish=resolve}) : [{id}]
  api.getExpiring = async id => ({items:[{id,daysToExpiry:1}]})
  await p.load()
  assert.deepEqual(p.data.personal.map(item=>item.id),['mine'])
  p.filterMembers({detail:{value:'同名'}})
  assert.deepEqual(p.data.family.map(item=>item.id),['one','two'])
  assert.equal(p.data.personal.length,0)
  for(const item of p.data.family) p.switchMember({currentTarget:{dataset:{item}}})
  finish([{id:'one'}])
  await new Promise(resolve=>setImmediate(resolve))
  assert.equal(p.data.currentId,'two')
  assert.equal(p.data.medicines[0].id,'two')
  assert.equal(p.data.expiring[0].id,'two')
})
