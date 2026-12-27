const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }
let component
global.getApp = () => ({ globalData: {} })
global.Component = config => { component = config }
require('../miniprogram/components/plan-assistant/plan-assistant')
const example = {
  medicineId: 'medicine-1', medicineName: '演示药品', dosageText: '按核对信息',
  startDate: '2026-12-14', times: ['08:00'], durationDays: '3', intervalDays: ''
}

function setup({ failModal = false } = {}) {
  const modals = [], toasts = [], events = [], updates = []
  let creates = 0
  api.createManualPlanDraft = async () => { creates++; return { id: 'draft-1' } }
  api.updatePlanDraft = async (id, payload) => { updates.push({ id, payload }); return { id } }
  api.listPlanDrafts = async () => []
  global.wx = {
    showToast: config => toasts.push(config.title),
    showModal: options => {
      assert.ok(options.confirmText.length <= 4)
      assert.ok(options.cancelText.length <= 4)
      modals.push(options)
      if (failModal) options.fail()
    }
  }
  const page = { ...component.methods, data: {
    ...structuredClone(component.data), purpose: 'family', sourceType: 'MANUAL',
    targetProfileId: 'care-profile', candidates: [example]
  }, setData(patch) { Object.assign(this.data, patch) },
  triggerEvent: (...args) => events.push(args) }
  return { page, modals, toasts, events, updates, creates: () => creates }
}

test('手动草稿保存后提示成功，计划列表入口正常且连点不重复保存', async () => {
  const { page, modals, events, updates, creates } = setup()
  const saving = page.saveDraft()
  assert.equal(page.data.draftSaving, true)
  await page.saveDraft()
  await saving
  assert.equal(creates(), 1)
  assert.equal(updates.length, 1)
  assert.equal(updates[0].payload.targetProfileId, 'care-profile')
  assert.equal(page.data.draftSaving, false)
  assert.match(page.data.draftFeedback, /草稿已保存/)
  assert.equal(modals[0].confirmText, '计划列表')
  modals[0].success({ confirm: true })
  assert.deepEqual(events, [['openplans', { purpose: 'own' }]])
})

test('弹窗失败时仍有成功提示', async () => {
  const { page, toasts } = setup({ failModal: true })
  await page.saveDraft()
  assert.deepEqual(toasts, ['草稿已保存'])
  assert.equal(page.data.draftFailed, false)
})

test('更新失败留在表单，重试复用此前已创建的草稿', async () => {
  const { page, modals, creates } = setup()
  api.updatePlanDraft = async () => { throw Object.assign(new Error('档案权限已变化'), { status: 403 }) }
  await page.saveDraft()
  assert.equal(page.data.draftId, 'draft-1')
  assert.equal(page.data.draftFeedback, '档案权限已变化')
  assert.deepEqual(page.data.candidates, [example])
  assert.equal(modals.length, 0)
  api.updatePlanDraft = async id => ({ id })
  await page.saveDraft()
  assert.equal(creates(), 1)
  assert.match(page.data.draftFeedback, /草稿已保存/)
})

test('缺少计划信息时在按钮附近提示，不调用保存接口', async () => {
  const { page, creates } = setup()
  page.data.candidates = [{ ...example, times: [] }]
  await page.saveDraft()
  assert.equal(page.data.draftFailed, true)
  assert.match(page.data.draftFeedback, /具体时刻/)
  assert.equal(creates(), 0)
})

test('库存可留空存草稿，正式保存定位首个缺项并计算包装合计', async () => {
  const { page, updates } = setup()
  const scrolled = []
  page.scrollToId = id => scrolled.push(id)
  page.data.candidates = [{ ...example, packageSize: '24', packageCount: '2', quantityUnit: '粒', expiryDate: '2027-05-01' },
    { ...example, medicineName: '第二种测试药品', packageSize: '12' }]
  const plans = page.collectPlans()
  assert.equal(plans[0].totalQuantity, 48)
  assert.equal(plans[1].packageSize, 12)
  assert.equal(plans[1].packageCount, null)
  assert.equal(page.requireInventory(plans), false)
  assert.deepEqual(scrolled, ['stock-1'])
  assert.match(page.data.inventoryError, /第二种测试药品.*计量单位.*盒.*有效期/)
  await page.saveDraft()
  assert.equal(updates[0].payload.plans[1].packageSize, 12)
  assert.equal(updates[0].payload.plans[1].expiryDate, null)
})
