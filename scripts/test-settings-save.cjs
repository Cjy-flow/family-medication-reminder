const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }
let definition
global.Page = page => { definition = page }
global.getApp = () => ({ globalData: { user: { id: 'test' } } })
require('../miniprogram/pages/reminder-settings/reminder-settings')

function setup() {
  const alerts = [], saved = [], storage = {}, messages = []
  global.wx = {
    getStorageSync: key => storage[key],
    setStorageSync: (key, value) => { storage[key] = value },
    enableAlertBeforeUnload: () => alerts.push(true),
    disableAlertBeforeUnload: () => alerts.push(false),
    showToast: opts => messages.push(opts.title)
  }
  api.getReminderPreferences = async () => ({ warningMinutes: 30 })
  api.updateReminderPreferences = async data => saved.push(data)
  const page = { ...definition, data: { ...definition.data }, setData(data) { Object.assign(this.data, data) } }
  const edit = (field, value) => page.field({ currentTarget: { dataset: { field } }, detail: { value } })
  return { page, alerts, saved, storage, messages, edit }
}

test('预警开关和数值改动后提示一次，全部还原时取消返回提醒', async () => {
  const { page, edit, alerts, saved } = setup()
  await page.onLoad()
  edit('doseWarning', false)
  edit('warning', '60')
  assert.equal(page.data.autoMissed, '90')
  edit('doseWarning', true)
  assert.equal(page.data.dirty, true)
  assert.deepEqual(alerts, [true])
  edit('warning', '30')
  assert.deepEqual(alerts, [true, false])
  await page.save()
  assert.equal(saved.length, 0)
})

test('校验失败和接口失败保留未保存提示，成功后更新比较基准', async () => {
  const { page, edit, alerts, saved, messages } = setup()
  await page.onLoad()
  edit('warning', '')
  await page.save()
  assert.equal(saved.length, 0)
  edit('warning', '45')
  const save = api.updateReminderPreferences
  api.updateReminderPreferences = async () => { throw new Error('offline') }
  await page.save()
  assert.equal(page.data.dirty, true)
  assert.deepEqual(alerts, [true])
  assert.ok(!messages.includes('已保存预警设置'))
  assert.match(page.data.saveError, /重试/)
  api.updateReminderPreferences = save
  await Promise.all([page.save(), page.save()])
  assert.equal(saved.length, 1)
  assert.equal(saved[0].warningMinutes, 45)
  assert.deepEqual(alerts, [true, false])
  edit('warning', '30')
  assert.equal(page.data.dirty, true)
})

test('AI 开关独立自动保存，不触发或清除预警提示', async () => {
  const { page, edit, storage, alerts } = setup()
  await page.onLoad()
  page.changeFloat({ detail: { value: true } })
  assert.equal(storage['aiFloat.enabled.test'], true)
  assert.deepEqual(alerts, [])
  edit('careAlerts', true)
  page.changeVoice({ detail: { value: true } })
  assert.equal(storage.autoSpeakAi, true)
  assert.deepEqual(alerts, [true])
})

test('预警加载失败时不能提交默认值，重试成功后可正常修改', async () => {
  const { page, edit, saved } = setup()
  const load = api.getReminderPreferences
  api.getReminderPreferences = async () => { throw new Error('offline') }
  await page.onLoad()
  edit('warning', '15')
  await page.save()
  assert.equal(saved.length, 0)
  assert.equal(page.data.loadFailed, true)
  api.getReminderPreferences = load
  await page.loadPreferences()
  edit('warning', '15')
  assert.equal(page.data.dirty, true)
})

test('稍后提醒可与漏服预警同时到达，预警必须早于自动标记', async () => {
  const { page, edit, saved } = setup()
  await page.onLoad()
  edit('snooze', true)
  edit('interval', '30')
  edit('count', '3')
  edit('warning', '90')
  await page.save()
  assert.match(page.data.saveError, /次数|2 次/)
  edit('count','2')
  edit('interval', '46')
  await page.save()
  assert.match(page.data.saveError, /间隔/)
  assert.equal(saved.length, 0)
  edit('interval', '45')
  assert.equal(page.data.autoMissed, '120')
  await page.save()
  assert.deepEqual(saved, [{warningMinutes: 90, autoMissedMinutes: 120, snoozeEnabled: true,
    snoozeMinutes: 45, snoozeCount: 2, doseWarningEnabled: true, careAlertsEnabled: false}])
  assert.equal(page.data.dirty, false)
})

test('小窗静音与设置页同步，重新打开沿用显式关闭且不修改预警设置',async()=>{
  const {page,storage,alerts}=setup()
  const floating=require('../miniprogram/utils/ai-float')
  await page.onLoad()
  assert.equal(page.data.autoSpeak,true)
  floating.setAutoSpeak(false)
  assert.equal(page.data.autoSpeak,false)
  page.onUnload()
  const reopened={...definition,data:{...definition.data},setData(data){Object.assign(this.data,data)}}
  await reopened.onLoad()
  assert.equal(reopened.data.autoSpeak,false)
  reopened.changeVoice({detail:{value:true}})
  assert.equal(storage.autoSpeakAi,true)
  assert.equal(floating.autoSpeak(),true)
  assert.equal(page.data.autoSpeak,false)
  assert.deepEqual(alerts,[])
  reopened.onUnload()
})
