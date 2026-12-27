import assert from 'node:assert/strict'
import { after, test } from 'node:test'
import { createServer } from 'vite'

const server = await createServer({ configFile: false, optimizeDeps: { noDiscovery: true, include: [] }, server: { middlewareMode: true, hmr: false }, appType: 'custom' })
after(() => server.close())
const storage = () => {
  const data = new Map()
  return { getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => data.set(key, String(value)), removeItem: (key) => data.delete(key) }
}
globalThis.sessionStorage = storage()
globalThis.localStorage = storage()

// Web 用户端已下线，用户侧逻辑由小程序覆盖。
// 下方标注 test.skip 的用例依赖已移除的 Web 用户端模块
// （preferences.js / avatarUpload.js / confirmMedicationAction.js /
//  reminderPlans.js / api/reminders.js），断言原样保留，仅跳过执行。
// 账号隔离、请求取消与真实登录不降级等仍有效的用例保持运行。

test('共享档案也不能读取或续写另一个演示账号的 AI 对话', async () => {
  const session = await server.ssrLoadModule('/src/utils/session.js')
  const runtime = await server.ssrLoadModule('/src/mock/runtime.js')
  const demo = await server.ssrLoadModule('/src/mock/services.js')
  session.setToken('demo-token-u-guardian')
  runtime.demoRuntime.session.user = null
  assert.deepEqual(demo.demoListConversations(), [])
  assert.throws(() => demo.demoGetConversation('conv-1'), /对话不存在/)
  assert.throws(() => demo.demoListRecords({ profileId: 'p-self' }), /未获得/)
  assert.throws(() => demo.demoReminderAction('rt-1', { action: 'TAKEN' }), /未获得/)
  assert.throws(() => demo.demoAsk({ question: '今天有哪些提醒', profileId: 'p-self', conversationId: 'conv-1' }), /当前对话已不可用/)
  session.setToken('demo-token-u-patient')
  runtime.demoRuntime.session.user = null
  assert.equal(demo.demoGetConversation('conv-1').id, 'conv-1')
  session.setToken('real-user-token')
  runtime.demoRuntime.session.user = null
  assert.throws(() => demo.demoGetConversation('conv-1'), /演示会话无效/)
})

test.skip('提醒偏好按账号隔离，自动记漏服不会沿用另一个账号的开关（Web 用户端已下线，用户侧逻辑由小程序覆盖）', async () => {
  const prefs = await server.ssrLoadModule('/src/utils/preferences.js')
  prefs.setPreferenceOwner('user-a')
  prefs.reminderPrefs.autoMissed = true
  prefs.reminderPrefs.sound = true
  prefs.setPreferenceOwner('user-b')
  assert.equal(prefs.reminderPrefs.autoMissed, false)
  assert.equal(prefs.reminderPrefs.sound, false)
  prefs.setPreferenceOwner('user-a')
  assert.equal(prefs.reminderPrefs.autoMissed, true)
  prefs.setPreferenceOwner(null)
  assert.equal(prefs.reminderPrefs.autoMissed, false)
})

test('切换账号后到达的旧请求响应被丢弃', async () => {
  const session = await server.ssrLoadModule('/src/utils/session.js')
  const { default: http } = await server.ssrLoadModule('/src/api/http.js')
  let complete
  let ready
  const started = new Promise(resolve => { ready = resolve })
  session.setToken('account-a')
  const pending = http.get('/me', { adapter: config => new Promise(resolve => {
    complete = () => resolve({ data: { id: 'private-a' }, status: 200, statusText: 'OK', headers: {}, config })
    ready()
  }) })
  await started
  session.setToken('account-b')
  complete()
  await assert.rejects(pending, { code: 'ERR_CANCELED' })
  assert.equal(session.getToken(), 'account-b')
})

test('真实登录会话即使用户名是 demo 也不会回退到虚构数据', async () => {
  const session = await server.ssrLoadModule('/src/utils/session.js')
  const runtime = await server.ssrLoadModule('/src/mock/runtime.js')
  const { default: http } = await server.ssrLoadModule('/src/api/http.js')
  const { request } = await server.ssrLoadModule('/src/api/request.js')
  session.setToken('real-server-jwt')
  runtime.demoRuntime.session.user = { id: 'u-patient', username: 'demo' }
  let fellBack = false
  const previous = http.defaults.adapter
  http.defaults.adapter = async config => {
    const error = new Error('unimplemented')
    error.config = config
    error.response = { status: 404, data: {} }
    throw error
  }
  try {
    await assert.rejects(request({ url: '/private-unimplemented', method: 'get' }, () => {
      fellBack = true
      return ['other-account-data']
    }), /unimplemented/)
    assert.equal(fellBack, false)
  } finally {
    http.defaults.adapter = previous
  }
})

test.skip('上传、预置和默认头像都同步到同一份账号状态，默认头像不会残留旧图片（Web 用户端已下线，用户侧逻辑由小程序覆盖）', async () => {
  const { createPinia, setActivePinia } = await import('pinia')
  setActivePinia(createPinia())
  const session = await server.ssrLoadModule('/src/utils/session.js')
  session.setToken('avatar-test-session')
  const { useAuthStore } = await server.ssrLoadModule('/src/stores/auth.js')
  const { default: http } = await server.ssrLoadModule('/src/api/http.js')
  const auth = useAuthStore()
  auth.user = { id: 'avatar-user', username: 'avatar-user', displayName: '已保存昵称', gender: 'FEMALE', avatar: 'data:image/png;base64,old' }
  const previous = http.defaults.adapter
  http.defaults.adapter = async config => {
    let avatar
    if (config.method === 'post') {
      assert.ok(config.data instanceof FormData)
      avatar = '/api/v1/avatars/new-image.jpg'
    } else {
      assert.equal(config.url, '/me/profile')
      const data = JSON.parse(config.data)
      assert.equal(data.displayName, '已保存昵称')
      assert.equal(data.username, 'avatar-user')
      assert.equal(data.gender, 'FEMALE')
      assert.ok(data.avatar === 'a2' || data.avatar === '')
      avatar = data.avatar || null
    }
    return { config, data: { avatar }, status: 200, statusText: 'OK', headers: {} }
  }
  try {
    const upload = new FormData()
    upload.append('file', new Blob(['image']), 'avatar.jpg')
    await auth.uploadAvatar({ formData: upload, dataUrl: 'data:image/png;base64,new' })
    assert.equal(auth.user.avatar, '/api/v1/avatars/new-image.jpg')
    await auth.updateAvatarPreset('a2')
    assert.equal(auth.user.avatar, 'a2')
    await auth.updateAvatarPreset('')
    assert.equal(auth.user.avatar, '')
  } finally { http.defaults.adapter = previous }
})

test.skip('五种手动服药操作都要确认，确认前不会提交记录（Web 用户端已下线，用户侧逻辑由小程序覆盖）', async () => {
  const { confirmAndRecordMedication } = await server.ssrLoadModule('/src/utils/confirmMedicationAction.js')
  const session = await server.ssrLoadModule('/src/utils/session.js')
  session.setToken('medication-session')
  const task = { id: 'dose-1', profileName: '张三', medicineName: '测试药品', scheduledAt: '2026-10-18T12:00:00' }
  for (const action of ['TAKEN', 'PARTIAL', 'SKIPPED', 'MISSED', 'POSTPONED']) {
    let calls = 0
    let accept
    let options
    const pending = confirmAndRecordMedication(task, { action, postponeMinutes: 45 }, async () => {
      calls++
      return { saved: true }
    }, { confirm: data => {
      options = data
      return new Promise(resolve => { accept = resolve })
    } })
    assert.equal(calls, 0)
    assert.match(options.message, /张三/)
    assert.match(options.message, /测试药品/)
    assert.match(options.message, /12:00/)
    assert.equal(options.cancelButtonText, '取消')
    accept()
    const outcome = await pending
    assert.equal(outcome.confirmed, true)
    assert.equal(calls, 1)
  }
})

test.skip('取消二次确认、切换账号或切换任务都不会提交服药记录（Web 用户端已下线，用户侧逻辑由小程序覆盖）', async () => {
  const { confirmAndRecordMedication } = await server.ssrLoadModule('/src/utils/confirmMedicationAction.js')
  const session = await server.ssrLoadModule('/src/utils/session.js')
  const task = { id: 'dose-1', medicineName: '测试药品' }
  let calls = 0
  const submit = async () => { calls++ }
  for (const action of ['TAKEN', 'PARTIAL', 'SKIPPED', 'MISSED', 'POSTPONED']) {
    const result = await confirmAndRecordMedication(task, { action }, submit,
      { confirm: async () => { throw new Error('cancel') } })
    assert.equal(result.confirmed, false)
  }
  session.setToken('before-confirmation')
  const changed = await confirmAndRecordMedication(task, { action: 'TAKEN' }, submit,
    { confirm: async () => { session.setToken('another-account') } })
  assert.equal(changed.confirmed, false)
  const navigated = await confirmAndRecordMedication(task, { action: 'TAKEN' }, submit,
    { confirm: async () => {}, stillCurrent: () => false })
  assert.equal(navigated.confirmed, false)
  assert.equal(calls, 0)
})

test.skip('并行及交错时间的计划按计划编号隔离，同药不同计划也不会合并（Web 用户端已下线，用户侧逻辑由小程序覆盖）', async () => {
  const { buildReminderPlans, reminderPlanDraft } = await server.ssrLoadModule('/src/utils/reminderPlans.js')
  const base = { profileId: 'profile-a', medicineName: '同一种药', medicineId: 'medicine', sourceType: 'SELF_OTC', planStartDate: '2026-10-18', planDurationDays: 14, planIntervalDays: 1, status: 'PENDING' }
  const tasks = [
    { ...base, id: 'a-08', planId: 'plan-a', scheduledAt: '2026-10-18T08:00:00', dosageText: '一片' },
    { ...base, id: 'a-18', planId: 'plan-a', scheduledAt: '2026-10-18T18:00:00', dosageText: '一片' },
    { ...base, id: 'b-08', planId: 'plan-b', scheduledAt: '2026-10-18T08:00:00', dosageText: '两片' },
    { ...base, id: 'b-12', planId: 'plan-b', scheduledAt: '2026-10-18T12:00:00', dosageText: '两片' },
    { ...base, id: 'foreign', planId: 'plan-foreign', profileId: 'profile-b', scheduledAt: '2026-10-18T08:00:00' },
    { ...base, id: 'deleted', planId: 'plan-deleted', planDeletedAt: '2026-10-18T10:00:00', scheduledAt: '2026-10-18T08:00:00' }
  ]
  const plans = buildReminderPlans(tasks, 'profile-a')
  assert.deepEqual(plans.map(plan => plan.id), ['plan-a', 'plan-b'])
  assert.deepEqual(plans[0].times, ['08:00', '18:00'])
  assert.deepEqual(plans[1].times, ['08:00', '12:00'])
  const draftA = reminderPlanDraft(plans[0])
  draftA.times[0] = '09:00'
  assert.equal(reminderPlanDraft(plans[1]).dosageText, '两片')
  assert.deepEqual(plans[0].times, ['08:00', '18:00'])
  assert.deepEqual(buildReminderPlans(tasks, ''), [])
})

test.skip('延后任务不改变计划每日时间点，且同一剂不会重复计数（Web 用户端已下线，用户侧逻辑由小程序覆盖）', async () => {
  const { buildReminderPlans } = await server.ssrLoadModule('/src/utils/reminderPlans.js')
  const base = { profileId: 'profile', planId: 'plan', sourceType: 'SELF_OTC', medicineName: '药品' }
  const [plan] = buildReminderPlans([
    { ...base, id: 'root', scheduledAt: '2026-10-18T08:00:00', status: 'POSTPONED' },
    { ...base, id: 'later', sourceTaskId: 'root', scheduledAt: '2026-10-18T08:30:00', status: 'PENDING' }
  ], 'profile')
  assert.deepEqual(plan.times, ['08:00'])
  assert.equal(plan.pendingCount, 1)
})

test.skip('计划修改及删除请求仅提交所选计划编号，不会操作并行计划（Web 用户端已下线，用户侧逻辑由小程序覆盖）', async () => {
  const session = await server.ssrLoadModule('/src/utils/session.js')
  session.setToken('plan-operation-session')
  const { default: http } = await server.ssrLoadModule('/src/api/http.js')
  const api = await server.ssrLoadModule('/src/api/reminders.js')
  const requests = []
  const previous = http.defaults.adapter
  http.defaults.adapter = async config => {
    requests.push({ url: config.url, method: config.method, data: config.data ? JSON.parse(config.data) : null })
    return { config, data: { changed: true }, status: 200, statusText: 'OK', headers: {} }
  }
  try {
    await api.updateReminderPlan('plan-b', { times: ['09:00'], dosageText: '一片' })
    await api.updateReminderPlanCycle('plan-b', { durationDays: 21, intervalDays: 2 })
    await api.updateReminderPlanMedicine('plan-b', { medicineId: 'new-medicine' })
    await api.deleteReminderPlan('plan-b')
    assert.deepEqual(requests.map(item => item.url), [
      '/reminders/plans/plan-b', '/reminders/plans/plan-b/cycle', '/reminders/plans/plan-b/medicine', '/reminders/plans/plan-b'
    ])
    assert.equal(requests[3].method, 'delete')
    assert.ok(requests.every(item => !item.url.includes('plan-a')))
  } finally { http.defaults.adapter = previous }
})
