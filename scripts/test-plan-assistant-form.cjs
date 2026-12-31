const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }
global.getApp = () => ({ globalData: {} })
let component
global.Component = definition => { component = definition }
require('../miniprogram/components/plan-assistant/plan-assistant')

const event = (value, fields = {}) => ({ currentTarget: { dataset: { index: 0, ...fields } }, detail: { value } })
function setup() {
  const notices = [], modals = []
  global.wx = {
    showToast: o => notices.push(o.title),
    showModal: o => modals.push(o)
  }
  const page = {
    ...component.methods, data: structuredClone(component.data),
    setData(patch, done) {
      for (const [path, value] of Object.entries(patch)) {
        const keys = path.replace(/\[(\d+)\]/g, '.$1').split('.')
        const last = keys.pop()
        keys.reduce((o, k) => o[k], this.data)[last] = value
      }
      if (done) done()
    },
    loadDrafts() {}
  }
  page.applyMethod(page.data.sourceType)
  page.setData({ today: '2028-01-01', profileId: 'p-self', profilesLoading: false })
  return { page, notices, modals }
}

function fill(p, index = 0) {
  p.onField(event('测试药品' + index, { index, field: 'medicineName' }))
  p.toggleOtc(event(null, { index }))
  p.onDoseInput(event('0.5', { index }))
  p.onDoseUnitChange(event(1, { index }))
  p.onDate(event('2028-02-28', { index }))
  p.onField(event('3', { index, field: 'durationDays' }))
  p.onCount(event(1, { index }))
  p.onTime(event('7:05', { index, slot: 0 }))
}

test('默认手填表单，按日历计算跨闰日的结束日期，库存可稍后补齐', () => {
  const { page } = setup()
  assert.equal(page.data.sourceType, 'MANUAL')
  assert.equal(page.data.draftReady, true)
  fill(page)
  assert.equal(page.data.candidates[0].endDate, '2028-03-01')
  const [plan] = page.collectPlans()
  assert.equal(plan.intervalDays, 1)
  assert.equal(plan.doseUnit, '片')
  assert.equal(plan.doseAmount, 0.5)
  assert.equal(plan.totalQuantity, null)
  assert.equal(page.requireInventory([plan]), false)
  assert.equal(page.data.scrollInto, 'stock-0')
  page.onStockInput(event('12', { field: 'packageSize' }))
  page.onQuantityUnitChange(event(1))
  page.onStockInput(event('2', { field: 'packageCount' }))
  page.onExpiry(event('2028-08-10'))
  assert.equal(page.data.candidates[0].stockTotalText, '24 片')
  assert.equal(page.requireInventory(page.collectPlans()), true)
  page.onStockInput(event('9999', { field: 'packageSize' }))
  page.onStockInput(event('100', { field: 'packageCount' }))
  assert.equal(page.collectPlans(), null)
  assert.match(page.data.formError, /库存合计/)
})

test('次数不预填时间，空位或重复时间不可提交，改时间和减次数需保留正确时刻', () => {
  const { page, notices, modals } = setup()
  fill(page)
  page.onFrequency(event(1))
  page.onCount(event(3))
  assert.deepEqual(page.data.candidates[0].slots.map(s => s.time), ['07:05', '', ''])
  page.onTime(event('07:05', { slot: 2 }))
  assert.match(notices.at(-1), /已添加/)
  page.onTime(event('21:00', { slot: 1 }))
  assert.equal(page.collectPlans(), null)
  assert.equal(page.data.scrollInto, 'schedule-0')
  page.onTime(event('11:00', { slot: 2 }))
  assert.deepEqual(page.collectPlans()[0].times, ['07:05', '11:00', '21:00'])
  page.onTime(event('12:00', { slot: 1 }))
  page.onCount(event(1))
  modals.pop().success({ confirm: false })
  assert.deepEqual(page.data.candidates[0].times, ['07:05', '12:00', '21:00'])
  page.removeTime(event(null, { slot: 0 }))
  const [plan] = page.collectPlans()
  assert.deepEqual(plan.times, ['12:00', '21:00'])
  assert.equal(plan.intervalDays, 2)
  assert.match(plan.dosageText, /每 2 天，服药日 2 次/)
  page.onCount(event(1))
  modals.pop().success({ confirm: true })
  assert.deepEqual(page.collectPlans()[0].times, ['12:00'])
})

test('多药品独立校验，手改目录药名后清除旧关联，不默认猜单位', () => {
  const { page } = setup()
  fill(page)
  page.addCandidate()
  assert.equal(page.data.scrollInto, 'name-1')
  fill(page, 1)
  page.setData({ pickerIndex: 1 })
  page.pickMedicine(event(null, { item: { id: 'catalog', displayName: '目录药乙' } }))
  assert.equal(page.collectPlans()[1].medicineId, 'catalog')
  page.onField(event('手填药丙', { index: 1, field: 'medicineName' }))
  assert.equal(page.data.candidates[1].medicineId, '')
  assert.equal(page.collectPlans(), null)
  assert.equal(page.data.scrollInto, 'name-1')
  page.toggleOtc(event(null, { index: 1 }))
  page.onDoseUnitChange(event(0, { index: 1 }))
  assert.equal(page.collectPlans(), null)
  assert.equal(page.data.scrollInto, 'dose-1')
  assert.equal(page.data.candidates[0].medicineName, '测试药品0')
})

test('切换方式可取消，确认后不把上一份照片或文字交给下一种提取方式', () => {
  const { page, modals } = setup()
  fill(page)
  page.chooseMethod(event(null, { id: 'PAPER' }))
  modals.pop().success({ confirm: false })
  assert.equal(page.data.candidates[0].medicineName, '测试药品0')
  page.chooseMethod(event(null, { id: 'PAPER' }))
  modals.pop().success({ confirm: true })
  assert.equal(page.data.imageMode, true)
  page.setData({ filePath: 'synthetic.png', text: '测试', consent: true })
  page.chooseMethod(event(null, { id: 'VOICE' }))
  modals.pop().success({ confirm: true })
  assert.equal(page.data.imageMode, false)
  assert.equal(page.data.filePath, '')
  assert.equal(page.data.text, '')
  assert.equal(page.data.consent, false)
  assert.equal(page.data.draftReady, false)
})

test('本人恢复草稿沿用关闭提醒和原频率，重新编辑日期及次数不遗留旧摘要', () => {
  const { page } = setup()
  fill(page)
  page.onFrequency(event(2))
  const candidates = page.collectPlans()
  page.applyDraft({ id: 'draft', purpose: 'USER', candidates, startReminder: false })
  assert.equal(page.data.startReminder, false)
  assert.equal(page.data.candidates[0].frequencyIndex, 2)
  assert.equal(page.data.candidates[0].slots[0].time, '07:05')
  page.onFrequency(event(0))
  page.onField(event('4', { field: 'durationDays' }))
  assert.match(page.collectPlans()[0].dosageText, /每日 1 次，共 4 天/)
  page.toggleStartReminder(event(true))
  assert.equal(page.data.startReminder, true)
})

test('家人档案选择按授权与 ID，关闭提醒仍需家人确认，校验失败不发请求', async () => {
  const { page, modals } = setup()
  Object.assign(api, {
    getMe: async () => ({ id: 'synthetic' }),
    listProfiles: async () => [{ id: 'p-self', isOwner: true }],
    listFamilyRelations: async () => ['one', 'two', 'view-only'].map(profileId => ({
      profileId, profileName: '同名测试', myRole: 'CAREGIVER', status: 'ACTIVE',
      authorizations: [profileId === 'view-only' ? 'VIEW_REMINDERS' : 'ADD_OTC_REMINDER']
    }))
  })
  page.setData({ purpose: 'family' })
  await page.loadProfiles()
  assert.deepEqual(page.data.careProfiles.map(p => p.id), ['one', 'two'])
  assert.notEqual(page.data.careProfiles[0].option, page.data.careProfiles[1].option)
  page.selectRecipient(event(1))
  assert.match(page.data.familyLabel, /two/)
  assert.equal(page.data.targetProfileId, 'two')
  fill(page)
  page.save()
  assert.equal(modals.length, 0)
  page.onStockInput(event('12', { field: 'packageSize' }))
  page.onQuantityUnitChange(event(1))
  page.onStockInput(event('2', { field: 'packageCount' }))
  page.onExpiry(event('2029-02-03'))
  page.toggleStartReminder(event(false))
  api.checkPlanConflicts = async () => ({ conflicts: [], warnings: [] })
  await page.save()
  assert.match(modals.at(-1).content, /确认接收后，只保存计划，暂不开启提醒/)
  assert.equal(page.data.sent, false)
})

test('文字提取先征得同意，复核时保留原文，重新编辑资料后再次征求同意', async () => {
  const { page, modals, notices } = setup()
  const calls = []
  api.extractPlanText = async data => {
    calls.push(data)
    return { id: 'extracted', originalText: data.text, candidates: [{
      medicineName: '虚构样品', dosageText: '原始资料中的说明', times: ['21:00', '7:05'],
      intervalDays: 2, startDate: '2028-02-28', durationDays: 3
    }] }
  }
  page.chooseMethod(event(null, { id: 'LONG_TEXT' }))
  page.onTextInput(event('合成资料'))
  page.extract()
  assert.equal(calls.length, 0)
  assert.match(notices.at(-1), /勾选/)
  page.toggleConsent()
  page.extract()
  page.extract()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(calls.length, 1)
  assert.equal(page.data.originalText, '合成资料')
  assert.deepEqual(page.data.candidates[0].times, ['07:05', '21:00'])
  assert.equal(page.data.candidates[0].dosageText, '原始资料中的说明')
  page.reviseSource()
  modals.pop().success({ confirm: true })
  assert.equal(page.data.draftReady, false)
  assert.equal(page.data.text, '合成资料')
  assert.equal(page.data.consent, false)
  assert.equal(page.data.draftId, '')
})

test('普通模式切回智能问答前可以取消，避免未保存表单丢失', () => {
  const { page, modals } = setup()
  const events = []
  page.triggerEvent = name => events.push(name)
  fill(page)
  page.goChat()
  modals.pop().success({ confirm: false })
  assert.deepEqual(events, [])
  assert.equal(page.data.candidates[0].doseAmount, '0.5')
  page.goChat()
  modals.pop().success({ confirm: true })
  assert.deepEqual(events, ['gochat'])
})

test('预选代管档案可更换，已存草稿换人先确认，预检失败保留表单并允许重试', async () => {
  const {page,modals}=setup()
  const writes=[]
  Object.assign(api,{
    listProfiles:async()=>[{id:'managed',profileType:'DEPENDENT',primaryContactUserId:'actor',personName:'合成甲'}],
    getMe:async()=>({id:'actor'}),
    listFamilyRelations:async()=>[{myRole:'CAREGIVER',status:'ACTIVE',profileId:'authorized',profileName:'合成乙',authorizations:['ADD_OTC_REMINDER']}],
    createManualPlanDraft:async data=>{writes.push(data.profileId);return {id:'new-draft'}},
    confirmPlanDraft:async(id,data)=>{writes.push([id,data.targetProfileId]);return {planIds:['created']}}
  })
  page.beginPublication({profileId:'managed'})
  await page.profileRequest
  page.selectRecipient(event(1))
  assert.equal(page.data.targetManaged,false)
  assert.equal(page.data.targetProfileId,'authorized')
  fill(page)
  page.onStockInput(event('12',{field:'packageSize'}))
  page.onQuantityUnitChange(event(1))
  page.onStockInput(event('2',{field:'packageCount'}))
  page.onExpiry(event('2029-02-03'))
  page.setData({draftId:'old',boundTargetId:'authorized',text:'原文',consent:true,filePath:'old-photo'})
  page.selectRecipient(event(0))
  modals.pop().success({confirm:false})
  assert.equal(page.data.draftId,'old')
  page.selectRecipient(event(0))
  modals.pop().success({confirm:true})
  assert.equal(page.data.targetManaged,true)
  assert.equal(page.data.draftId,'')
  assert.equal(page.data.filePath,'')
  assert.equal(page.data.consent,false)
  assert.ok(!page.data.candidates[0].medicineName)
  assert.ok(!page.data.candidates[0].packageSize)
  fill(page)
  page.onStockInput(event('12',{field:'packageSize'}))
  page.onQuantityUnitChange(event(1))
  page.onStockInput(event('2',{field:'packageCount'}))
  page.onExpiry(event('2029-02-03'))
  api.checkPlanConflicts=async()=>{throw Object.assign(new Error(),{code:'NOT_FOUND',status:404})}
  await page.save()
  assert.match(page.data.draftFeedback,/冲突检查接口/)
  assert.deepEqual(writes,[])
  assert.equal(page.data.candidates[0].medicineName,'测试药品0')
  api.checkPlanConflicts=async data=>{assert.equal(data.profileId,'managed');return {conflicts:[],warnings:[]}}
  const check=page.save()
  page.selectRecipient(event(1))
  await check
  await modals.pop().success({confirm:true})
  assert.deepEqual(writes,['managed',['new-draft','managed']])
  assert.equal(page.data.savedOpen,true)
})
test('替换计划锁定原档案，不允许切为本人或其他家人',()=>{
  const {page}=setup()
  page.setData({purpose:'family',targetProfileId:'old',replacement:{id:'old-plan'},careProfiles:[{id:'other'}]})
  page.selectRecipient(event(0))
  page.setPurpose(event(null,{mode:'own'}))
  assert.equal(page.data.purpose,'family')
  assert.equal(page.data.targetProfileId,'old')
})
