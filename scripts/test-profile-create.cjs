const assert = require('node:assert/strict')
const { test } = require('node:test')
const fields = require('../miniprogram/utils/profile-fields')
const mockApi = {}
const apiPath = require.resolve('../miniprogram/utils/api')
require.cache[apiPath] = { exports: mockApi }
let def
let profilesDef
global.getApp = () => ({ globalData: {} })
global.Page = page => { def = page }
require('../miniprogram/pages/profile-create/profile-create')
global.Page = page => { profilesDef = page }
require('../miniprogram/pages/profiles/profiles')

function instance(definition) {
  return { ...definition, data: structuredClone(definition.data), setData(patch) {
    for (const [path, value] of Object.entries(patch)) {
      const [field, child] = path.split('.')
      if (child) this.data[field][child] = value
      else this.data[field] = value
    }
  }}
}

test('出生日期校验完整日期、闰年、月份天数和今天', () => {
  const now = new Date('2025-04-30T06:00:00Z')
  const date = input => fields.birthDate(fields.dateParts(input), now)
  assert.equal(date(''), null)
  assert.equal(date('2024-2-9'), '2024-02-09')
  assert.equal(date('2024-2-29'), '2024-02-29')
  for (const invalid of ['2025-2-29', '2025-4-31', '2025-5-1', '2025-04', '1900-2-29']) {
    assert.throws(() => date(invalid))
  }
})

test('身高体重兼容整数并保留两位小数，拒绝多余小数位', () => {
  assert.equal(fields.measurement('', '体重'), null)
  assert.equal(fields.measurement('52', '体重'), '52.00')
  assert.equal(fields.measurement('165.5', '身高'), '165.50')
  for (const invalid of ['0', '-1', '165.555', '165.500', '1e2']) {
    assert.throws(() => fields.measurement(invalid, '身高'))
  }
})

test('草稿保留部分日期、标签和自由文本，恢复后可转正', async () => {
  let saved, created
  const actions = []
  global.wx = { showToast: ({ title }) => actions.push(title), navigateBack: () => actions.push('back') }
  mockApi.saveProfileDraft = async (id, data) => { saved = structuredClone(data); return { id: 'draft-id' } }
  mockApi.getProfileDraft = async () => ({ id: 'draft-id', data: saved })
  mockApi.createProfile = async data => { created = data; return { id: 'official', profileType: 'DEPENDENT' } }
  const page = instance(def)
  page.setData({ 'form.profileType': 'DEPENDENT', 'form.personName': '张三', 'form.birthYear': '2024',
    'form.birthMonth': '2', 'form.medicalHistory': '自由文本', 'form.allergyHistory': '花粉' })
  const tag = (group, label) => page.toggleTag({ currentTarget: { dataset: { group, label } } })
  tag('medical', '高血糖')
  tag('medical', '糖尿病')
  tag('medical', '糖尿病')
  tag('allergy', '青霉素')
  tag('allergy', '其他')
  await page.submit()
  assert.equal(created, undefined)
  await page.saveDraft()
  assert.equal(saved.form.birthDay, '')
  assert.deepEqual(saved.medicalTags, ['高血糖'])
  const restored = instance(def)
  await restored.onLoad({ draftId: 'draft-id' })
  assert.equal(restored.data.form.medicalHistory, '自由文本')
  restored.setData({ 'form.birthDay': '29', 'form.gender': 'MALE', 'form.dependentRelation': 'FATHER', 'form.creationReason': '家属照护' })
  await restored.submit()
  assert.equal(created, undefined)
  assert.equal(actions.at(-1), '请填写紧急联系人姓名和手机号')
  restored.setData({ 'form.emergencyContactName': '联系人', 'form.emergencyContactPhoneMasked': '13900001234' })
  await restored.submit()
  assert.equal(created.draftId, 'draft-id')
  assert.equal(created.birthDate, '2024-02-29')
  assert.equal(created.medicalHistory, '高血糖\n自由文本')
  assert.equal(created.allergyHistory, '青霉素\n花粉')
  assert.equal('displayName' in created, false)
})

test('列表的建档入口与草稿入口分别导航，成功后选中新档案', () => {
  const page = instance(profilesDef)
  const calls = []
  global.wx = { navigateTo: options => calls.push(options) }
  page.openCreate()
  page.openDraft({ currentTarget: { dataset: { id: 'draft-test' } } })
  assert.equal(calls[0].url, '/pages/profile-create/profile-create')
  assert.equal(calls[1].url, '/pages/profile-create/profile-create?draftId=draft-test')
  calls[1].events.profileCreated({ id: 'official' })
  assert.equal(page.data.currentId, 'official')
})
