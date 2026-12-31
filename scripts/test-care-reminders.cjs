const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
const app = { globalData: {}, requireSession: () => true }
global.getApp = () => app
const paths = []
global.wx = { navigateTo: o => paths.push(o.url), switchTab: o => paths.push(o.url) }
const key = require.resolve('../miniprogram/utils/api')
require.cache[key] = { id: key, filename: key, loaded: true, exports: api }
let definition
global.Page = page => { definition = page }
require('../miniprogram/pages/reminders/reminders')
const { openReceipt } = require('../miniprogram/utils/care-receipt')
const fmt = require('../miniprogram/utils/format')
const today = fmt.todayStr()
const page = () => ({ ...definition, data: { ...definition.data }, setData(diff) { Object.assign(this.data, diff) } })
api.getMe = async () => ({ id: 'user', currentProfileId: 'own' })
api.listProfiles = async () => ['own', 'family'].map(id => ({ id, isOwner: true, displayName: '同名' }))
const dose = (id, status, profileId, day = today) => ({ id, profileId, status, scheduledAt: day + 'T08:00:00' })

test('三类接收按钮传入原 ID，切到待服药，未来首次提醒与今日计数独立', async () => {
  const p = page()
  p.data.active = 'MISSED'
  const receipt = { profileId: 'family' }
  openReceipt(receipt)
  openReceipt({ ...receipt, hasPlanBundle: true })
  openReceipt({ ...receipt, hasPlanBundle: true, startReminder: true })
  assert.deepEqual(paths, ['/pages/profile-detail/profile-detail?id=family',
    '/pages/plan-list/plan-list?profileId=family', '/pages/reminders/reminders'])
  api.listReminders = async (_, id) => [dose('task','PENDING', id, '2099-10-01')]
  p.onShow()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(p.data.profileId, 'family')
  assert.equal(p.data.active, 'PENDING')
  assert.equal(p.data.totalToday, 0)
  assert.equal(p.data.firstAt, '2099-10-01 08:00')
  assert.equal(p.data.list.length, 1)
})

test('同名不同 ID 切换，迟到结果不能覆盖，四个标签和今日计数同源', async () => {
  const p = page()
  let release
  api.listReminders = async (_, id) => id === 'own' ? new Promise(done => { release = done })
    : ['PENDING','COMPLETED','MISSED'].map(status => dose(status,status,id))
  const slow = p.load('own')
  await new Promise(resolve => setImmediate(resolve))
  for (const active of ['PENDING','COMPLETED','MISSED','ALL']) {
    p.data.active = active
    await p.load('family')
    assert.equal(p.data.totalToday, 3)
    assert.equal(p.data.pendingToday, 1)
    assert.equal(p.data.list.length, active === 'ALL' ? 3 : 1)
    if (active !== 'ALL') assert.equal(p.data.list[0].status, active)
  }
  release([dose('old','PENDING','own')])
  await slow
  assert.equal(p.data.profileId, 'family')
  assert.equal(p.data.list.length, 3)
  await p.load('revoked')
  assert.equal(p.data.list.length, 0)
  assert.equal(p.data.totalToday, 0)
})

test('时间筛选不会混入未来剂次，全部与今日分别计数', async () => {
  const p = page()
  api.listReminders = async (_, id) => [dose('future','PENDING',id,'2099-10-01'),
    dose('now','COMPLETED',id), dose('other','PENDING','own')]
  for (const range of ['TODAY','WEEK','MONTH','ALL']) {
    p.data.range = range
    p.data.active = 'ALL'
    await p.load('family')
    assert.equal(p.data.totalToday, 1)
    assert.equal(p.data.pendingToday, 0)
    assert.equal(p.data.totalCount, range === 'ALL' ? 2 : 1)
    assert.equal(p.data.list.length, p.data.totalCount)
  }
})

test('五份档案同药同时，按成员分组、日期和状态筛选，拒绝越权行和重复任务', async () => {
  const p = page()
  const people = ['own','a','b','c','d'].map((id,i) => ({ id, displayName: '同名', isOwner: !i,
    profileType: i ? 'DEPENDENT' : 'SELF', authorizations: ['VIEW_REMINDERS'] }))
  api.listProfiles = async () => [...people, people[1], { id: 'hidden', authorizations: [] }]
  const tasks = people.map(({id},i) => ({ ...dose('t'+id,i===3?'MISSED':'PENDING',id),
    planId: 'p'+id, medicineName: '同药', canRecord: !i }))
  api.listFamilyReminders = async () => [...tasks, tasks[0], dose('bad','PENDING','hidden'),
    dose('next','PENDING','a','2099-09-01')]
  await p.switchMode({ currentTarget: { dataset: { mode: 'family' } } })
  assert.equal(p.data.totalToday,5)
  assert.equal(p.data.pendingToday,4)
  assert.equal(p.data.filters.length,6)
  assert.equal(new Set(p.data.list.map(r=>r.profileName)).size,4)
  assert.ok(p.data.list.every(r=>r.showMember && r.memberPending===1))
  assert.ok(p.data.list.filter(r=>r.profileId!=='own').every(r=>!r.canConfirm))
  p.data.active='MISSED'
  await p.load()
  assert.deepEqual(p.data.list.map(r=>r.id),['tc'])
  p.data.active='ALL'
  await p.selectMember({detail:{value:2}})
  assert.equal(p.data.totalCount,1)
  await p.selectDay({detail:{value:'2099-09-01'}})
  assert.deepEqual(p.data.list.map(r=>r.id),['next'])
  api.listReminders = async (_,id) => [dose('next','PENDING',id,'2099-09-01')]
  await p.openMember({currentTarget:{dataset:{id:'a'}}})
  assert.equal(p.data.profileId,'a')
  assert.equal(p.data.family,false)
})

test('被照护档案归本人，家属按授权和代管区分，同名档案保留不同编号', () => {
  const role = require('../miniprogram/utils/profile-role')
  assert.equal(role.describe({profileType:'DEPENDENT',isOwner:true}).typeLabel,'被照护型')
  assert.equal(role.describe({profileType:'DEPENDENT',primaryContactUserId:'u'},{id:'u'}).typeLabel,'照护型（无账号代管）')
  assert.equal(role.describe({profileType:'SELF',ownerUserId:'v'},{id:'u'}).typeLabel,'照护型（已授权照护）')
  const list = role.members(['a123456','a123456','b123456'].map(id=>({id,displayName:'同名'})))
  assert.equal(list.length,2)
  assert.notEqual(list[0].memberLabel,list[1].memberLabel)
})

test('只读授权保留六个模块，无权访问的入口给出提示，不请求其他人的记录', async () => {
  const p = page()
  api.listProfiles = async () => [{ id:'view', displayName:'家属', authorizations:['VIEW_REMINDERS'] }]
  api.listReminders = async () => []
  await p.load('view')
  assert.deepEqual(p.data.shortcuts.map(x=>x.key), ['create','records','calendar','channels','plans','history'])
  const notices=[]
  wx.showModal = o => notices.push(o.content)
  const before = paths.length
  for(const key of ['records','create']) p.onShortcut({currentTarget:{dataset:{key}}})
  assert.equal(notices.length,2)
  assert.equal(paths.length,before)
})

test('旧服务汇总路由缺失时逐档只读，不因同药同时间折叠，也不接受跨档案行', async () => {
  const p = page()
  api.listProfiles = async () => ['own','other'].map(id=>({id,displayName:'同名',isOwner:true}))
  api.listFamilyReminders = async () => { throw Object.assign(new Error(),{status:404}) }
  api.listReminders = async (_,id) => [dose(id,'PENDING',id),dose('cross','PENDING',id==='own'?'other':'own')]
  await p.switchMode({currentTarget:{dataset:{mode:'family'}}})
  assert.equal(p.data.pendingToday,2)
  assert.equal(p.data.list.length,2)
})
