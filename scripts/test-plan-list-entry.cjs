const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const api = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }
const app = { globalData: { profileId: 'mine' } }
global.getApp = () => app
let assistant, ai, list
global.Component = def => { assistant = def }
global.Page = def => { ai = def }
require('../miniprogram/components/plan-assistant/plan-assistant')
require('../miniprogram/pages/ai/ai')
global.Page = def => { list = def }
require('../miniprogram/pages/plan-list/plan-list')

const own = { id: 'mine', isOwner: true, profileType: 'SELF', displayName: '本人' }
const managed = { id: 'managed', profileType: 'DEPENDENT', primaryContactUserId: 'me', displayName: '家人' }
const family = { id: 'relation', profileId: 'family-id', status: 'ACTIVE', myRole: 'CAREGIVER',
  profilePersonName: '家人', authorizations: ['VIEW_REMINDERS', 'ADD_OTC_REMINDER'] }
const event = dataset => ({ currentTarget: { dataset } })
const tick = () => new Promise(resolve => setImmediate(resolve))
function setData(patch, done) { Object.assign(this.data, patch); if (done) done() }

async function setup(profiles = [own, managed], relations = [family]) {
  const urls = [], queries = [], drafts = [], notices = []
  global.wx = {
    navigateTo: ({ url }) => urls.push(url), setNavigationBarTitle() {},
    showToast: ({ title }) => notices.push(title)
  }
  Object.assign(api, {
    getMe: async () => ({ id: 'me', currentProfileId: 'mine' }),
    listProfiles: async () => profiles,
    listFamilyRelations: async () => relations,
    listPlanHistory: async params => { queries.push(params); return { items: [] } },
    listPlanDrafts: async () => {
      drafts.push(true)
      return [{ id: 'personal', purpose: 'USER', profileId: 'mine' }, { id: 'other', purpose: 'FAMILY_OTC' }]
    }
  })
  const page = { ...assistant.methods, data: structuredClone(assistant.data), setData,
    triggerEvent(name, detail) { assert.equal(name, 'openplans'); ai.openPlanList({ detail }) } }
  await page.loadProfiles()
  async function visit(purpose, profileId) {
    const url = new URL(urls.at(-1), 'https://local.invalid')
    assert.equal(url.pathname, '/pages/plan-list/plan-list')
    assert.equal(url.searchParams.get('purpose'), purpose)
    assert.equal(url.searchParams.get('profileId'), profileId)
    const target = { ...list, data: structuredClone(list.data), setData }
    assistant.pageLifetimes.hide.call(page)
    target.onLoad(Object.fromEntries(url.searchParams))
    target.onShow()
    await tick()
    assert.equal(queries.at(-1).profileId, profileId)
    assistant.pageLifetimes.show.call(page)
    await tick()
    return target
  }
  return { page, urls, queries, drafts, notices, visit }
}

test('入口在用途标签与步骤之间，按用途显示文案', () => {
  const html = fs.readFileSync(require.resolve('../miniprogram/components/plan-assistant/plan-assistant.wxml'), 'utf8')
  const at = html.indexOf('bindtap="openPlanList"')
  assert.ok(at > html.indexOf('为家人代录用药计划') && at < html.indexOf('class="steps"'))
  assert.equal(html.match(/bindtap="openPlanList"/g).length, 1)
  assert.match(html, /purpose === 'family' [?] '查看家人计划 ›' : '查看本人计划 ›'/)
})

test('同档案返回保留录入，换档案取消保留、确认清空，计划入口按 ID 切换', async () => {
  const { page, visit, drafts, queries } = await setup()
  const inputs = { text: '已填文字', candidates: [{ medicineName: '测试', packageSize: '24' }], stage: 2 }
  page.setData({ ...structuredClone(inputs), savedTargetId: 'stale' })
  await page.openPlanList()
  const mine = await visit('own', 'mine')
  assert.deepEqual(mine.data.drafts.map(d => d.id), ['personal'])
  let confirm = false
  wx.showModal = options => options.success({ confirm })
  page.setPurpose(event({ mode: 'family' }))
  assert.equal(page.data.purpose, 'own')
  for (const [key, value] of Object.entries(inputs)) assert.deepEqual(page.data[key], value)
  confirm = true
  page.setPurpose(event({ mode: 'family' }))
  await tick()
  page.chooseCareProfile(event({ id: 'family-id' }))
  await page.openPlanList()
  await visit('family', 'family-id')
  assert.equal(drafts.length, 1)
  assert.equal(page.data.purpose, 'family')
  assert.equal(page.data.targetProfileId, 'family-id')
  assert.equal(page.data.text, '')
  assert.ok(!page.data.candidates[0].medicineName)
  page.setPurpose(event({ mode: 'own' }))
  await page.openPlanList()
  await visit('own', 'mine')
  page.setPurpose(event({ mode: 'family' }))
  await page.openPlanList()
  await visit('family', 'family-id')
  assert.deepEqual(queries.map(q => q.profileId), ['mine','family-id','mine','family-id'])
  assert.equal(app.globalData.profileId, 'mine')
})

test('未选时只列可查看的家人，查看只读档案不修改录入目标', async () => {
  const { page, urls, visit } = await setup([own, managed], [
    family, { ...family, profileId: 'view', authorizations: ['VIEW_REMINDERS'] },
    { ...family, profileId: 'write', authorizations: ['ADD_OTC_REMINDER'] },
    { ...family, profileId: 'revoked', status: 'REVOKED' }
  ])
  page.setPurpose(event({ mode: 'family' }))
  await page.openPlanList()
  assert.equal(urls.length, 0)
  assert.equal(page.data.choosingPlanProfile, true)
  assert.deepEqual(page.data.familyPlanProfiles.map(p => p.id), ['managed','family-id','view'])
  page.viewFamilyPlans(event({ id: 'mine' }))
  assert.equal(urls.length, 0)
  page.viewFamilyPlans(event({ id: 'view' }))
  const view = await visit('family', 'view')
  assert.equal(view.data.readonly, true)
  assert.equal(page.data.targetProfileId, '')
  page.chooseCareProfile(event({ id: 'managed' }))
  await page.openPlanList()
  await visit('family', 'managed')
})

test('缺少本人档案、无家人授权和家人路由缺 ID 均不跨档案查询', async () => {
  const { page, queries, urls, drafts } = await setup([], [])
  await page.openPlanList()
  assert.equal(page.data.scrollInto, 'own-profile')
  page.setPurpose(event({ mode: 'family' }))
  await page.openPlanList()
  assert.equal(page.data.choosingPlanProfile, true)
  assert.equal(page.data.familyPlanProfiles.length, 0)
  ai.openPlanList({ detail: { purpose: 'family' } })
  assert.equal(urls.length, 0)
  const target = { ...list, data: structuredClone(list.data), setData }
  target.onLoad({ purpose: 'family' })
  target.onShow()
  await tick()
  assert.equal(queries.length, 0)
  assert.equal(drafts.length, 0)
})

test('提醒入口可定位指定本人或家属档案，跨档案操作不继承旧药品',async()=>{
  const {page}=await setup()
  await page.enterProfile('managed')
  await page.profileRequest
  assert.equal(page.data.purpose,'family')
  assert.equal(page.data.targetProfileId,'managed')
  page.applyMethod('MANUAL')
  page.data.candidates[0].medicineName='旧药品'
  wx.showModal = options => options.success({confirm:true})
  await page.enterProfile('mine')
  assert.equal(page.data.purpose,'own')
  assert.equal(page.data.profileId,'mine')
  assert.equal(page.data.candidates[0].medicineName,'')
})

test('保存结果定位被照护型本人档案，不回退到默认本人', async () => {
  const received = { id:'received',isOwner:true,profileType:'DEPENDENT',displayName:'本人接收' }
  const {page,visit}=await setup([own,received])
  page.setData({purpose:'own',savedTargetId:received.id,savedTargetName:received.displayName})
  page.goPlanList()
  await visit('own',received.id)
  assert.equal(app.globalData.profileId,'mine')
})
