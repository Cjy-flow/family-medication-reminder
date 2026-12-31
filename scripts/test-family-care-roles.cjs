const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')

const api = {}
const apiPath = require.resolve('../miniprogram/utils/api')
require.cache[apiPath] = { id: apiPath, filename: apiPath, loaded: true, exports: api }

const modals = []
global.wx = {
  showModal(o) { modals.push(o); if (o.success) o.success({ confirm: true }) },
  showToast() {},
  pageScrollTo() {}
}
let definition
global.Page = (body) => { definition = body }
require('../miniprogram/pages/family/family')

const wxml = fs.readFileSync(path.join(__dirname, '../miniprogram/pages/family/family.wxml'), 'utf8')

function page(overrides = {}) {
  const p = {
    ...definition,
    data: JSON.parse(JSON.stringify(definition.data)),
    setData(changes) { Object.assign(this.data, changes) }
  }
  Object.assign(api, {
    listProfiles: async () => [],
    listFamilyRelations: async () => [],
    listCareRequests: async () => [],
    listTransferablePlans: async () => [],
    getCareEligibility: async () => ({ allowed: true })
  }, overrides)
  return p
}

/** 照护人视角：王二蛋看被照护人王二狗 */
const CAREGIVER_ROW = {
  id: 'rel-1', profileId: 'p-1', status: 'ACTIVE', myRole: 'CAREGIVER',
  relatedUserId: 'u-erge', relatedUserName: '王二蛋', relatedUserPhoneMasked: '130****0002',
  profilePersonName: '王二狗', profileName: '王二狗的用药档案', relationType: 'CHILD', profileDependentRelation: 'FATHER',
  authorizations: ['VIEW_PROFILE', 'VIEW_REMINDERS', 'CONFIRM_MEDICATION']
}

/** 被照护人视角：王二狗看照护人王二蛋 */
const CARED_ROW = {
  id: 'rel-1', profileId: 'p-1', status: 'ACTIVE', myRole: 'CARED',
  relatedUserId: 'u-erge', relatedUserName: '王二蛋', relatedUserPhoneMasked: '130****0002',
  profilePersonName: '王二狗', profileName: '王二狗的用药档案', relationType: 'CHILD',
  authorizations: ['VIEW_PROFILE', 'VIEW_REMINDERS', 'CONFIRM_MEDICATION']
}

test('照护人视角明确标注：我是照护人，对方是被照护人，仅管理被照护人自行修改的例外', async () => {
  const p = page({ listFamilyRelations: async () => [CAREGIVER_ROW] })
  await p.load()
  const row = p.data.list[0]
  assert.equal(row.isCaregiver, true)
  assert.equal(row.roleTag, '被照护人')
  assert.equal(row.roleLine, '照护人：王二蛋（我） · 被照护人：王二狗')
  assert.equal(row.showGrants, true)
  assert.ok(!row.grants.some(g => g.code === 'CONFIRM_MEDICATION'))
  assert.equal(row.grants.length, 8)
})

test('被照护人王二狗视角明确标注角色，但不显示整组功能授权开关', async () => {
  const p = page({ listFamilyRelations: async () => [CARED_ROW] })
  await p.load()
  const row = p.data.list[0]
  assert.equal(row.isCaregiver, false)
  assert.equal(row.roleTag, '照护人')
  assert.equal(row.roleLine, '照护人：王二蛋 · 被照护人：王二狗（我）')
  assert.equal(row.showGrants, false)
  assert.deepEqual(row.grants, [])
  assert.ok(wxml.includes('wx:if="{{item.showGrants}}"'))
  assert.ok(wxml.includes('wx:for="{{item.grants}}"'))
  assert.ok(!wxml.includes('授权这位照护人'), '被照护人账号不应再出现照护人授权标题')
  assert.ok(wxml.includes('{{item.roleLine}}'), '关系卡应展示照护方向说明')
  assert.ok(wxml.includes('{{item.roleTag}}'), '关系卡应展示角色标签')
})

test('照护人只能调用被照护人自修改例外接口，不能自行开启代记', async () => {
  const data = structuredClone(CAREGIVER_ROW)
  const calls = []
  const p = page({ listFamilyRelations: async () => [data] })
  await p.load()
  api.selfEditGrant = async (id, code, enabled) => {
    calls.push([id,code,enabled])
    data.selfEditPermissions = [code]
    return data
  }
  const toggle = code => p.togglePlanGrant({ currentTarget: { dataset: { id: data.id, code } }, detail: { value: true } })
  await toggle('EDIT_PLAN_SCHEDULE')
  await toggle('CONFIRM_MEDICATION')
  assert.deepEqual(calls, [[data.id,'EDIT_PLAN_SCHEDULE',true]])
  assert.ok(p.data.list[0].grants.find(g => g.code === 'EDIT_PLAN_SCHEDULE').enabled)
})

test('被照护人即使直接触发切换事件也不会调用授权接口', async () => {
  const p = page({ listFamilyRelations: async () => [CARED_ROW] })
  await p.load()
  const calls = []
  api.planGrant = async (...args) => { calls.push(['planGrant', ...args]) }
  api.selfEditGrant = async (...args) => { calls.push(['selfEditGrant', ...args]) }
  await p.togglePlanGrant({
    currentTarget: { dataset: { id: CARED_ROW.id, code: 'EDIT_PLAN_SCHEDULE' } },
    detail: { value: true }
  })
  assert.deepEqual(calls, [])
  assert.equal(p.data.list[0].showGrants, false)
  assert.deepEqual(p.data.list[0].grants, [])
})

test('被照护且计划执行中：页面按钮置灰并说明原因，点击不发申请', async () => {
  const reason = '你正在接受家人的照护，并且目前有正在执行的用药计划，这段时间内暂不能申请照护其他人。'
  const p = page({
    listFamilyRelations: async () => [CARED_ROW],
    getCareEligibility: async () => ({ allowed: false, code: 'CARED_IN_EXECUTION', reason })
  })
  await p.load()
  assert.equal(p.data.careApplyBlocked, reason)
  assert.ok(wxml.includes('disabled="{{careApplyBlocked ? true : false}}"'), '按钮应根据 careApplyBlocked 置灰禁用')
  assert.ok(wxml.includes('{{careApplyBlocked || \'申请会直接送到对方消息中心\'}}'), '按钮下方应展示拦截原因')

  modals.length = 0
  let listed = false
  api.listTransferablePlans = async () => { listed = true; return [] }
  p.openApply()
  assert.equal(p.data.showApply, false, '不可申请时不应打开申请弹层')
  assert.equal(listed, false)
  assert.equal(modals[0].content, reason)
})

test('正常照护人：资格通过时可以打开申请弹层', async () => {
  const p = page({ listFamilyRelations: async () => [CAREGIVER_ROW] })
  await p.load()
  assert.equal(p.data.careApplyBlocked, '')
  p.openApply()
  assert.equal(p.data.showApply, true)
})

test('申请提交时服务端返回 409 CARED_IN_EXECUTION：提示原因、关闭弹层并同步禁用按钮', async () => {
  const reason = '你正在接受家人的照护，并且目前有正在执行的用药计划，这段时间内暂不能申请照护其他人。待用药计划结束、暂停或照护关系解除后即可恢复申请。'
  let eligibilityCalls = 0
  const p = page({ listFamilyRelations: async () => [CARED_ROW] })
  await p.load()
  p.setData({ applyRelationIndex: 1, applyMode: 'phone', applyPhone: '13900000000' })
  modals.length = 0
  // 页面打开后状态才变化：首次资格返回可申请，提交时服务端已拒绝，之后刷新资格也返回不可申请
  api.getCareEligibility = async () => {
    eligibilityCalls++
    return { allowed: false, code: 'CARED_IN_EXECUTION', reason }
  }
  api.createCareRequest = async () => {
    const err = new Error(reason)
    err.code = 'CARED_IN_EXECUTION'
    throw err
  }
  await p.submitApply()
  assert.equal(p.data.showApply, false)
  assert.equal(p.data.busy, false)
  assert.equal(p.data.careApplyBlocked, reason)
  const blockedModal = modals.find(m => m.title === '暂不能申请照护其他人')
  assert.ok(blockedModal, '应弹出不可申请的原因说明')
  assert.equal(blockedModal.content, reason)
  assert.ok(eligibilityCalls >= 1, '拦截后应重新拉取资格同步按钮状态')
})