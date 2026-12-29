const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }
const app = { globalData: {} }
global.getApp = () => app
const planConflict = require('../miniprogram/utils/plan-conflict')

let plans, assistant
global.Page = def => { plans = def }
require('../miniprogram/pages/plans/plans')
global.Component = def => { assistant = def }
require('../miniprogram/components/plan-assistant/plan-assistant')

const event = (value, fields = {}) => ({ currentTarget: { dataset: { index: 0, ...fields } }, detail: { value } })
const tick = () => new Promise(resolve => setImmediate(resolve))
function setData(patch, done) {
  for (const [path, value] of Object.entries(patch)) {
    const keys = path.replace(/\[(\d+)\]/g, '.$1').split('.')
    const last = keys.pop()
    keys.reduce((o, k) => o[k], this.data)[last] = value
  }
  if (done) done()
}

test('冲突结果摘要区分硬冲突与可确认提醒，并把提醒拼进原确认文案', () => {
  assert.equal(planConflict.summarize({ conflicts: [], warnings: [] }).empty, true)
  const blocked = planConflict.summarize({
    conflicts: [{ title: '同一周期药名重复', message: '两个计划重叠' }],
    warnings: [{ title: '同药计划间隔过短', message: '间隔过短' }]
  })
  assert.equal(blocked.blocked, true)
  assert.equal(blocked.confirmText, '返回修改')
  assert.match(blocked.content, /同一周期药名重复：两个计划重叠/)
  const warned = planConflict.summarize({
    conflicts: [],
    warnings: [{ title: '同药计划间隔过短', message: '首尾时刻相接' }]
  })
  assert.equal(warned.blocked, false)
  assert.equal(warned.confirmText, '仍然提交')
  assert.match(planConflict.appendTo('原确认文案', {
    warnings: [{ title: '换药衔接副作用警示', message: '存在相互作用' }]
  }), /换药衔接副作用警示：存在相互作用\n\n原确认文案/)
})

async function setupEditor() {
  const modals = []
  const toasts = []
  global.wx = {
    showToast: r => toasts.push(r.title),
    showModal: r => modals.push(r),
    navigateBack() {},
    redirectTo() {},
    setNavigationBarTitle() {}
  }
  const target = { id: 'plan-1', profileId: 'family', revision: 2, medicineId: 'med-a',
    medicineName: '测试药A', dosageText: '饭后服，每次 1 片', doseAmount: 1, doseUnit: '片',
    times: ['12:00'], startDate: '2028-01-01', durationDays: 10, intervalDays: 1,
    historyStatus: 'ACTIVE', canManage: true, pendingChanges: 0 }
  api.getPlanHistory = async () => ({ ...target })
  const page = { ...plans, data: structuredClone(plans.data), setData, getOpenerEventChannel: () => null }
  await page.onLoad({ profileId: 'family', planId: 'plan-1' })
  return { page, modals, toasts, target }
}

test('编辑计划保存前调用冲突预检：首尾相接警告需确认，硬冲突不调用保存接口', async () => {
  const { page, modals, toasts } = await setupEditor()
  let checkPayload, saves = 0
  api.checkPlanConflicts = async payload => { checkPayload = payload; return {
    conflicts: [], warnings: [{ code: 'SAME_MEDICINE_INTERVAL', title: '同药计划间隔过短', message: '首尾时刻相接' }]
  } }
  api.planAction = async () => { saves++; return { id: 'plan-1', pending: true } }

  const pending = page.saveRevision()
  await tick()
  assert.equal(checkPayload.profileId, 'family')
  assert.equal(checkPayload.excludePlanId, 'plan-1')
  assert.equal(checkPayload.plans.length, 1)
  assert.equal(modals.length, 1)
  assert.equal(modals[0].confirmText, '仍然提交')
  modals[0].success({ confirm: false })
  await pending
  assert.equal(saves, 0)
  assert.equal(page.data.managing, false)

  const second = page.saveRevision()
  await tick()
  assert.equal(modals.length, 2)
  modals[1].success({ confirm: true })
  await second
  assert.equal(saves, 1)
  assert.deepEqual(toasts, ['已提交，等待接收人确认'])
})

test('编辑计划预检返回重叠冲突时只提示返回修改，不进入保存确认', async () => {
  const { page, modals, toasts } = await setupEditor()
  let saves = 0
  api.checkPlanConflicts = async () => ({ conflicts: [
    { code: 'SAME_MEDICINE_OVERLAP', title: '同一周期药名重复', message: '用药周期重叠' }
  ], warnings: [] })
  api.planAction = async () => { saves++; return { id: 'plan-1', pending: false } }
  await page.saveRevision()
  assert.equal(modals.length, 0)
  assert.equal(saves, 0)
  assert.match(page.data.stockError, /同一周期药名重复/)
  assert.equal(page.data.managing, false)
  assert.deepEqual(toasts, [])
})

function setupAssistant() {
  const modals = []
  const toasts = []
  global.wx = {
    showToast: o => toasts.push(o.title),
    showModal: o => modals.push(o)
  }
  const page = {
    ...assistant.methods, data: structuredClone(assistant.data), setData,
    loadDrafts() {}, scrollToId() {}
  }
  page.applyMethod(page.data.sourceType)
  page.setData({ today: '2028-01-01', profileId: 'p-self', profilesLoading: false })
  return { page, modals, toasts }
}

function fillPlan(page, index, name) {
  page.onField(event(name, { index, field: 'medicineName' }))
  page.toggleOtc(event(null, { index }))
  page.onDoseInput(event('1', { index }))
  page.onDoseUnitChange(event(1, { index }))
  page.onDate(event('2028-02-28', { index }))
  page.onField(event('5', { index, field: 'durationDays' }))
  page.onCount(event(1, { index }))
  page.onTime(event('12:00', { index, slot: 0 }))
  page.onStockInput(event('30', { index, field: 'packageSize' }))
  page.onQuantityUnitChange(event(1, { index }))
  page.onStockInput(event('1', { index, field: 'packageCount' }))
  page.onExpiry(event('2028-12-31', { index }))
}

test('补充多个新计划前整批预检：警告需确认后才提交，调用参数带全部计划', async () => {
  const { page, modals, toasts } = setupAssistant()
  fillPlan(page, 0, '测试药A')
  page.addCandidate()
  fillPlan(page, 1, '测试药B')
  let checkPayload, confirmed = 0
  page.doConfirm = plans => { confirmed = plans.length }
  api.checkPlanConflicts = async payload => { checkPayload = payload; return {
    conflicts: [], warnings: [{
      code: 'INTERACTION_TRANSITION', title: '换药衔接副作用警示',
      message: '测试药A结束与测试药B开始间隔过短，存在相互作用'
    }]
  } }
  page.save()
  await tick()
  assert.ok(checkPayload)
  assert.equal(checkPayload.profileId, 'p-self')
  assert.equal(checkPayload.excludePlanId, null)
  assert.deepEqual(checkPayload.plans.map(p => p.medicineName), ['测试药A', '测试药B'])
  assert.equal(modals.length, 1)
  assert.equal(modals[0].title, '用药冲突提醒')
  assert.equal(modals[0].confirmText, '仍然提交')
  assert.match(modals[0].content, /换药衔接副作用警示/)
  modals[0].success({ confirm: true })
  assert.equal(confirmed, 2)
  assert.deepEqual(toasts, [])
})

test('补充计划预检到同一周期药名冲突时阻断，不调用保存确认', async () => {
  const { page, modals } = setupAssistant()
  fillPlan(page, 0, '测试药A')
  page.addCandidate()
  fillPlan(page, 1, '测试药A')
  let confirmed = 0
  page.doConfirm = () => { confirmed++ }
  api.checkPlanConflicts = async () => ({ conflicts: [
    { code: 'SAME_MEDICINE_OVERLAP', title: '同一周期药名重复', message: '同一用药周期内药名不能重复' }
  ], warnings: [] })
  page.save()
  await tick()
  assert.equal(modals.length, 1)
  assert.equal(modals[0].showCancel, false)
  assert.equal(modals[0].confirmText, '返回修改')
  assert.match(modals[0].content, /同一用药周期内药名不能重复/)
  assert.equal(confirmed, 0)
})