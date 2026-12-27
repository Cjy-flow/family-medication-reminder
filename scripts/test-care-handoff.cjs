const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
const apiPath = require.resolve('../miniprogram/utils/api')
require.cache[apiPath] = { id: apiPath, filename: apiPath, loaded: true, exports: api }
global.wx = { showModal(o) { if (o.success) o.success({confirm:true}) }, pageScrollTo() {}, showToast() {} }
let definition
global.Page = body => { definition = body }
require('../miniprogram/pages/family/family')

const source = { id: 's', profileType: 'DEPENDENT', displayName: '原档案', editableFields: ['displayName'] }
const plan = { token: 'selected', times: ['08:00','18:00'], nextAt: '2026-12-16T08:00' }
const event = values => ({ currentTarget: { dataset: values } })
function page() {
  const p = { ...definition, data: JSON.parse(JSON.stringify(definition.data)),
    setData(changes) { Object.assign(this.data, changes) } }
  Object.assign(api, {
    listProfiles: async () => [source],
    listFamilyRelations: async () => [],
    listCareRequests: async () => [],
    listTransferablePlans: async () => [plan, { ...plan, token: 'other' }]
  })
  return p
}

test('档案默认单发，勾选的计划才发送，切换档案清除选择', async () => {
  const p = page()
  await p.load()
  const sent = []
  api.createCareRequest = async body => { sent.push(body); return { hasPlanBundle: !!body.planTokens.length } }
  for (const select of [false, true]) {
    p.openApply()
    p.setData({ applyRelationIndex: 1, applyPhone: '13900000000', applyOfferId: source.id })
    await p.loadChoices(source.id)
    if (select) p.toggleChoice(event({ index: 0 }))
    await p.submitApply()
  }
  assert.deepEqual(sent.map(s => s.planTokens), [[], ['selected']])
  p.onApplyOffer({ detail: { value: 0 } })
  assert.equal(p.data.planCount, 0)
})

test('补发入口只给有代建权限的照护人，补发不重复申请档案', async () => {
  const p = page()
  const relation = { id: 'r', profileId: source.id, status: 'ACTIVE', myRole: 'CAREGIVER', authorizations: ['VIEW_REMINDERS'] }
  api.listFamilyRelations = async () => [relation]
  api.listCareRequests = async () => [{ id: 'prior', relationId: 'r', status: 'APPROVED',
    myRole: 'REQUESTER', offeredProfileId: source.id }]
  await p.load()
  assert.equal(p.data.list[0].prior, null)
  relation.authorizations.push('ADD_OTC_REMINDER')
  await p.load()
  p.openLater(event({ prior: p.data.list[0].prior }))
  await Promise.resolve()
  p.toggleChoice(event({ index: 1 }))
  const sent = []
  api.sendCarePlans = async (...args) => sent.push(args)
  await Promise.all([p.submitApply(), p.submitApply()])
  assert.deepEqual(sent, [['prior', ['other'], false]])
})

test('已有本人档案可接收补发计划，核对后只提交一次', async () => {
  const p = page()
  api.listProfiles = async () => [{ id: 'self', isOwner: true, profileType: 'SELF' }]
  api.listCareRequests = async () => [{ id: 'new', plansOnly: true, offeredProfileId: source.id,
    hasPlanBundle: true, attachedPlans: [plan], status: 'PENDING', myRole: 'TARGET' }]
  await p.load()
  p.openApproveWith(p.data.incoming[0])
  assert.equal(p.data.approveRequest.attachedPlans[0].timeText, '08:00、18:00')
  const calls = []
  api.approveCareRequest = async (...args) => {
    calls.push(args)
    return { profileId: source.id, status: 'APPROVED', hasPlanBundle: true, startReminder: false }
  }
  await Promise.all([p.submitApprove(), p.submitApprove()])
  assert.equal(p.data.receipt.profileId, source.id)
  assert.deepEqual(calls, [['new', { profileId: null, startReminder: false, allowPlanCreation: false, confirmedPlanTokens: ['selected'] }]])
})

test('失效的计划不能静默改成只接收档案', async () => {
  const p = page()
  let submitted = false
  api.approveCareRequest = async () => { submitted = true }
  p.openApproveWith({ offeredProfileId: 's', hasPlanBundle: true, attachedPlans: [] })
  await p.submitApprove()
  assert.equal(submitted, false)
})

test('发送前核对并取消或失败均保留所选计划，按开启选项重试', async () => {
  const p = page()
  await p.load()
  p.openApply()
  p.setData({ applyOfferIndex: 1, applyRelationIndex: 2, applyPhone: '13900000000', applyOfferId: source.id })
  await p.loadChoices(source.id)
  p.toggleChoice(event({ index: 0 }))
  p.toggleReminder({ detail: { value: true } })
  const original = wx.showModal
  let count = 0
  api.createCareRequest = async payload => {
    count++
    assert.equal(payload.startReminder, true)
    if (count === 1) throw new Error('网络中断')
    return { hasPlanBundle: true }
  }
  wx.showModal = o => { assert.match(o.content, /对方确认后开启提醒/); o.success({confirm:false}) }
  await p.submitApply()
  assert.equal(count, 0)
  wx.showModal = original
  await p.submitApply()
  assert.equal(p.data.planCount, 1)
  assert.equal(p.data.busy, false)
  assert.equal(p.data.showApply, true)
  await p.submitApply()
  assert.equal(count, 2)
  assert.equal(p.data.showApply, false)
})

test('消息深链进入待处理申请，核对后按后端回执打开同一档案的待服药', async () => {
  const p = page()
  const app = {globalData:{}}
  global.getApp = () => app
  let route
  wx.switchTab = ({url}) => { route = url }
  const request = { id: 'req', status: 'PENDING', offeredProfileId: source.id,
    hasPlanBundle: true, startReminder: true, attachedPlans: [plan] }
  api.getCareRequestByCode = async code => {
    assert.equal(code, 'CARE-TEST')
    return request
  }
  p.onLoad({code:'CARE-TEST'})
  await p.load()
  assert.equal(p.data.showApprove, true)
  assert.equal(p.data.approveRequest.id, 'req')
  api.approveCareRequest = async (id, payload) => {
    assert.equal(payload.startReminder,true)
    return {...request, status:'APPROVED',profileId:source.id}
  }
  await p.submitApprove()
  p.viewReceipt()
  assert.equal(route, '/pages/reminders/reminders')
  assert.equal(app.globalData.reminderProfileId, source.id)
})
