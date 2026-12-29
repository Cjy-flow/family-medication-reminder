const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const api = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }
const app = { globalData: {} }
global.getApp = () => app
let list, assistant, code, plans
global.Page = def => { list = def }
require('../miniprogram/pages/plan-list/plan-list')
global.Page = def => { plans = def }
require('../miniprogram/pages/plans/plans')
global.Component = def => { assistant = def }
require('../miniprogram/components/plan-assistant/plan-assistant')
global.Page = def => { code = def }
require('../miniprogram/pages/plan-code/plan-code')

const target = { id: 'plan-123456', profileId: 'family', revision: 0, recipientId: 'other',
  medicineId: 'catalog', medicineName: '同名药品', recipientName: '接收人', profileName: '测试档案',
  historyStatus: 'ACTIVE', canManage: true, canWithdraw: true, canStop: true, canTerminate: true,
  canEnableReminder: true, shared: true,
  dosageText: '测试说明', doseAmount: 1, doseUnit: '片', times: ['08:00'], startDate: '2027-01-01',
  durationDays: 10, intervalDays: 1, endDate: '2027-01-10', pendingChanges: 0 }
function setData(data, cb) { Object.assign(this.data, data); if (cb) cb() }
const event = dataset => ({ currentTarget: { dataset } })
const tick = () => new Promise(resolve => setImmediate(resolve))
async function setup() {
  let modal
  const toasts = []
  global.wx = { showToast: r => toasts.push(r.title), showModal: r => { modal = r },
    showLoading() {}, hideLoading() {}, pageScrollTo() {}, setNavigationBarTitle() {}, switchTab() {} }
  api.listPlanHistory = async () => ({ items: [target, target, { ...target, id: 'other-plan' }], total: 2 })
  api.getPlanHistory = async id => ({ ...target, id })
  const page = { ...list, data: structuredClone(list.data), setData }
  page.onLoad({ profileId: 'family', readonly: '1' })
  await page.load(false)
  await page.openDetail(event({ id: target.id }))
  return { page, toasts, modal: () => modal }
}

test('同 ID 原位展开，同名不同 ID 保留，按详情权限预填', async () => {
  const { page } = await setup()
  assert.deepEqual(page.data.items.map(i => i.id), [target.id, 'other-plan'])
  const html = fs.readFileSync(require.resolve('../miniprogram/pages/plan-list/plan-list.wxml'), 'utf8')
  assert.ok(html.indexOf('wx:for="{{items}}"') < html.indexOf('wx:if="{{detail && detailId === item.id}}"'))
  assert.ok(html.includes('wx:else class="card pl-card"'))
  assert.equal(page.data.detail.canViewRecords, false)
  let url
  global.wx.navigateTo = r => { url = r.url }
  global.wx.navigateBack = () => {}
  page.openRevision()
  assert.equal(url, '/pages/plans/plans?profileId=family&planId=plan-123456')
  const editor = { ...plans, data: structuredClone(plans.data), setData }
  await editor.onLoad({ profileId: 'family', planId: target.id })
  assert.equal(editor.data.revisionForm.times, '08:00')
  editor.changeRevision({ ...event({ field: 'times' }), detail: { value: '09:00' } })
  let calls = 0
  api.planAction = async (id, action, data) => {
    calls++
    assert.equal(id, target.id)
    assert.equal(action, 'revision')
    assert.equal(data.profileId, 'family')
    assert.deepEqual(data.plan.times, ['09:00'])
    throw new Error('连接失败')
  }
  await Promise.all([editor.saveRevision(), editor.saveRevision()])
  assert.equal(calls, 1)
  assert.equal(editor.data.stockError, '连接失败')
  assert.equal(editor.data.revisionForm.times, '09:00')
  api.planAction = async () => ({ id: target.id, pending: true })
  api.getPlanHistory = async () => ({ ...target, pendingChanges: 1 })
  await editor.saveRevision()
  await page.load(false)
  assert.equal(page.data.detail.pendingChanges, 1)
  assert.equal(editor.data.revisionForm, null)
  assert.equal(page.data.detail.timesText, '08:00')
})

test('撤回确认范围、取消、重复点击、异常返回和无权限', async () => {
  const { page, modal, toasts } = await setup()
  let calls = 0
  api.planAction = async (id, action, payload) => {
    calls++
    assert.equal(id, target.id)
    assert.equal(action, 'withdraw')
    assert.deepEqual(payload, { recipientId: 'other', profileId: 'family', revision: 0 })
    return {}
  }
  page.manage(event({ action: 'withdraw' }))
  const prompt = modal()
  for (const part of ['接收人','测试档案','同名药品','123456','不代表停止用药']) assert.ok(prompt.content.includes(part))
  await prompt.success({ confirm: false })
  assert.equal(calls, 0)
  await Promise.all([prompt.success({ confirm: true }), prompt.success({ confirm: true })])
  assert.equal(calls, 1)
  assert.deepEqual(toasts, [])
  page.data.detail.canWithdraw = false
  page.manage(event({ action: 'withdraw' }))
  assert.equal(modal(), prompt)
})

test('停止提醒需确认并明确提示不代表停止用药，失败不显示成功，成功后才刷新', async () => {
  const { page, modal, toasts } = await setup()
  let calls = 0, refresh = 0
  page.load = () => { refresh++; return Promise.resolve() }
  api.stopPlanReminder = async (id, profileId) => {
    calls++
    assert.equal(id, target.id)
    assert.equal(profileId, 'family')
    if (calls === 1) throw new Error('网络不可用')
    return { planId: target.id, reminderEnabled: false }
  }
  page.manage(event({ action: 'stopReminder' }))
  const prompt = modal()
  assert.ok(prompt.content.includes('不代表停止用药'))
  await prompt.success({ confirm: true })
  await tick()
  assert.equal(calls, 1)
  assert.deepEqual(toasts, [])
  assert.equal(page.data.stockError, '网络不可用')
  assert.equal(refresh, 0)
  page.manage(event({ action: 'stopReminder' }))
  await modal().success({ confirm: true })
  await tick()
  assert.equal(calls, 2)
  assert.deepEqual(toasts, ['已停止提醒'])
  assert.equal(refresh, 1)
})

test('已保存尚未执行的计划可停止执行，提示不再执行且保留历史', async () => {
  const { page, modal, toasts } = await setup()
  let refresh = 0
  page.load = () => { refresh++; return Promise.resolve() }
  page.data.detail = { ...page.data.detail, historyStatus: 'DISABLED', canStop: true, canTerminate: true }
  let calls = 0
  api.planAction = async (id, action, payload) => {
    calls++
    assert.equal(id, target.id)
    assert.equal(action, 'stop')
    assert.deepEqual(payload, { recipientId: 'other', profileId: 'family', revision: 0 })
    return { id: target.id, status: 'STOPPED' }
  }
  page.manage(event({ action: 'stop' }))
  const prompt = modal()
  assert.ok(prompt.title.includes('停止计划'))
  assert.ok(prompt.content.includes('尚未开始执行'))
  assert.ok(prompt.content.includes('历史记录保留'))
  await prompt.success({ confirm: true })
  await tick()
  assert.equal(calls, 1)
  assert.deepEqual(toasts, ['计划已停止'])
  assert.equal(refresh, 1)
})

test('照护人只有提醒控制权限时也能暂停或恢复，编辑按钮仍按编辑权限显示', async () => {
  const { page } = await setup()
  api.getPlanHistory = async id => ({ ...target, id, canManage: false, canEditMedicine: false,
    canEditSchedule: false, canStop: true, canEnableReminder: true, canTerminate: false })
  page.data.detailId = ''
  await page.openDetail(event({ id: target.id }))
  assert.equal(page.data.detail.canPause, true)
  assert.equal(page.data.detail.canResume, false)
  assert.equal(page.data.detail.canEdit, false)
  page.data.detailId = ''
  api.getPlanHistory = async id => ({ ...target, id, historyStatus: 'PAUSED', canManage: false,
    canStop: true, canEnableReminder: true, canTerminate: false })
  await page.openDetail(event({ id: target.id }))
  assert.equal(page.data.detail.canResume, true)
})

test('补充和替换均交给原录入助手，确认请求绑定原档案和指定版本，重试复用草稿', async () => {
  const { page } = await setup()
  page.data.canSend = true
  page.publish(event({}))
  assert.equal(app.globalData.planPublication.replace, null)
  page.publish(event({ mode: 'replace' }))
  const data = app.globalData.planPublication
  assert.ok(data.replace.label.includes('123456'))
  const editor = { ...assistant.methods, data: structuredClone(assistant.data), setData,
    loadProfiles() {}, loadDrafts() {}, scrollToId() {}, manualTextOf: () => '虚构文本' }
  editor.beginPublication(data)
  assert.equal(editor.data.targetProfileId, target.profileId)
  let attempts = 0, created = 0
  api.createManualPlanDraft = async () => { created++; return { id: 'new' } }
  api.confirmPlanDraft = async (id, req) => {
    attempts++
    assert.equal(id, 'new')
    assert.equal(req.targetProfileId, target.profileId)
    assert.equal(req.replacesPlanId, target.id)
    assert.equal(req.replacesRevision, 0)
    return attempts === 1 ? null : { inviteCode: 'test', planIds: [] }
  }
  await editor.doConfirm([target])
  assert.equal(editor.data.sent, false)
  await editor.doConfirm([target])
  assert.equal(editor.data.sent, true)
  assert.equal(created, 1)
  assert.equal(attempts, 2)
})

test('接收页显示变更项并锁定档案，只接受一次', async () => {
  const { modal } = await setup()
  const receiver = { ...code, data: { ...structuredClone(code.data), code: 'code',
    profiles: [{ id: 'other' }, { id: 'family', displayName: '测试档案' }] }, setData }
  api.previewPlanCode = async () => ({ delivery: 'AUTHORIZATION', targetProfileId: 'family', changeKind: 'EDIT',
    before: target, plans: [{ ...target, doseAmount: 2, times: ['07:00'] }] })
  receiver.loadPreview()
  await tick()
  assert.equal(receiver.data.profileIndex, 1)
  assert.equal(receiver.data.changes, '剂量、服药时间')
  let calls = 0
  api.acceptPlanCode = async (code, req) => {
    calls++
    assert.equal(req.profileId, 'family')
    return { planIds: [target.id] }
  }
  receiver.accept()
  modal().success({ confirm: true })
  modal().success({ confirm: true })
  await tick()
  assert.equal(calls, 1)
  assert.equal(receiver.data.receipt.profileId, 'family')
})

test('首页刷新按剂次统计，延后不重复，过期响应不能恢复已取消提醒', async () => {
  let home
  global.Page = def => { home = def }
  require('../miniprogram/pages/home/home')
  const today = require('../miniprogram/utils/format').todayStr()
  const page = { ...home, data: structuredClone(home.data), setData }
  api.getMe = async () => ({ currentProfileId: 'family' })
  api.listProfiles = async () => [{ id: 'family', isOwner: true }]
  const dose = { profileId: 'family', scheduledAt: today + 'T11:00:00' }
  const rows = [{ ...dose, id: 'p', status: 'POSTPONED' },
    { ...dose, id: 'q', sourceTaskId: 'p', status: 'PENDING' },
    { ...dose, id: 'r', status: 'PENDING', profileId: 'other' }]
  api.listReminders = async () => rows
  await page.load()
  assert.equal(page.data.pendingCount, 1)
  assert.equal(page.data.next.id, 'q')
  let done
  api.listReminders = () => new Promise(resolve => { done = resolve })
  const late = page.load()
  await tick()
  api.listReminders = async () => []
  await page.load()
  done(rows)
  await late
  assert.equal(page.data.pendingCount, 0)
  assert.equal(page.data.next, null)
})
