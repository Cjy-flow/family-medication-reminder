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
