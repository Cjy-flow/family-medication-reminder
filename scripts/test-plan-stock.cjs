const test = require('node:test')
const assert = require('node:assert/strict')
const inventory = require('../miniprogram/utils/plan-stock')
const api = require('../miniprogram/utils/api')
let page
global.getApp = () => ({})
global.Page = def => { page = def }
require('../miniprogram/pages/plan-list/plan-list')
const source = { planId: 'a', profileId: 'p', medicineId: 'm', revision: 2, threshold: 1,
  unit: '片', doseUnit: '片', doseAmount: 1, boxes: [{ id: 'old', unit: '片', quantity: 1.1, expiryDate: '2027-02-01' }] }

test('库存草稿可缺有效期，分单位合计，不允许截断小数', () => {
  const form = inventory.begin(source)
  form.boxes.push(inventory.box({ quantity: '0.2', unit: '片' }), inventory.box({ quantity: '3', unit: '袋' }))
  assert.equal(inventory.summary(form).total, '1.3 片、3 袋')
  assert.throws(() => inventory.payload(form, false), /第 2 盒/)
  const draft = inventory.payload(form, true)
  assert.equal(inventory.begin({ ...source, draft }).boxes[1].quantity, '0.2')
  form.boxes[0].quantity = '0.123'
  assert.throws(() => inventory.payload(form, false), /两位小数/)
})

test('散装小袋须确认且少于半盒，半盒原包装可正常录入', () => {
  const form = inventory.begin(source)
  const row = form.boxes[0]
  Object.assign(row, { quantity: '5', packageSize: '10' })
  assert.ok(inventory.payload(form, false))
  row.loose = true
  assert.throws(() => inventory.payload(form, false), /小袋/)
  row.shortTerm = true
  assert.throws(() => inventory.payload(form, false), /小袋/)
  row.quantity = '4'
  assert.ok(inventory.payload(form, false))
})

test('库存编辑核对三个 ID，保存失败保留输入，重复点击只提交一次', async () => {
  const toasts = []
  global.wx = { showToast: data => toasts.push(data.title) }
  const p = { ...page, data: { ...page.data, detail: { id: 'a', profileId: 'p', medicineId: 'm', canEdit: true } },
    profileId: 'p', setData(data) { Object.assign(this.data, data) }, load() {} }
  api.planInventory = async () => ({ ...source, medicineId: 'other' })
  await p.openStock()
  assert.equal(p.data.editor, null)
  api.planInventory = async () => source
  await p.openStock()
  const event = (dataset, value) => ({ currentTarget: { dataset }, detail: { value } })
  p.changeStock(event({field:'quantity', index:0}, '1.5'))
  p.changeStock(event({action:'add'}))
  p.changeStock(event({field:'quantity', index:1}, '2'))
  p.changeStock(event({field:'expiryDate', index:1}, '2027-12-31'))
  api.planInventory = async () => { throw new Error('offline') }
  await p.saveStock(event({}))
  assert.equal(p.data.editor.boxes[0].quantity, '1.5')
  assert.deepEqual(toasts, [])
  let calls = 0
  api.planInventory = async (detail,data) => {
    calls++
    assert.equal(data.boxes[0].expiryDate, '2027-02-01')
    assert.equal(data.boxes[1].id, null)
    return { ...source, revision: 3 }
  }
  await Promise.all([p.saveStock(event({})),p.saveStock(event({}))])
  assert.equal(calls,1)
  assert.deepEqual(toasts,['已保存计划'])
})

test('库存消息打开指定计划详情，不按同名药定位或回退其他档案', async () => {
  let scrolled = false
  global.wx = { showLoading() {}, hideLoading() {}, setNavigationBarTitle() {},
    pageScrollTo({selector}) { scrolled = selector === '.pl-detail' } }
  const p = { ...page, data: { ...page.data }, setData(data) { Object.assign(this.data,data) } }
  p.onLoad({ profileId: 'p', planId: 'A' })
  const item = { medicineName: '测试药', profileId: 'p', medicineId: 'm', historyStatus: 'ACTIVE', canManage: true }
  api.listPlanHistory = async () => ({ items:[{ ...item, id:'B' }] })
  api.getPlanHistory = async id => ({ ...item,id })
  await p.load(false)
  assert.equal(p.data.detail.id, 'A')
  assert.equal(p.data.detail.canEdit, true)
  assert.ok(scrolled)
  p.closeDetail()
  api.getPlanHistory = async id => ({ ...item,id,profileId:'other' })
  await p.openDetail({ currentTarget:{ dataset:{ id:'B' } } })
  assert.equal(p.data.detail, null)
})
