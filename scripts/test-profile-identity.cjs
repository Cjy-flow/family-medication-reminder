const assert = require('node:assert/strict')
const { test } = require('node:test')
const { describe } = require('../miniprogram/utils/profile-role')

const wangErdan = { id: 'erdan' }

test('无账号父母档案标记为本人代管，有账号父母档案标记为家人账号已授权', () => {
  const mother = {
    id: 'mom',
    profileType: 'DEPENDENT',
    displayName: '牛翠花的用药档案',
    isOwner: false,
    ownerUserId: null,
    primaryContactUserId: 'erdan'
  }
  const father = {
    id: 'dad',
    profileType: 'SELF',
    displayName: '王二狗的用药档案',
    isOwner: false,
    ownerUserId: 'ergou',
    primaryContactUserId: 'erdan'
  }
  const mine = {
    id: 'self',
    profileType: 'SELF',
    displayName: '王二蛋的用药档案',
    isOwner: true,
    ownerUserId: 'erdan',
    primaryContactUserId: 'erdan'
  }

  const motherRole = describe(mother, wangErdan)
  const fatherRole = describe(father, wangErdan)
  const myRole = describe(mine, wangErdan)

  assert.equal(motherRole.key, 'MANAGED')
  assert.equal(motherRole.badge, '无账号 · 本人代管')
  assert.match(motherRole.detail, /提醒也只由当前账号接收/)

  assert.equal(fatherRole.key, 'AUTHORIZED')
  assert.equal(fatherRole.badge, '家人账号 · 已授权')
  assert.match(fatherRole.detail, /提醒仍发给对方/)

  assert.equal(myRole.key, 'SELF')
  assert.equal(myRole.badge, '本人账号')
  assert.notEqual(motherRole.badge, fatherRole.badge)
})

test('另一个账号看不到“本人代管”误标', () => {
  const mother = {
    id: 'mom',
    profileType: 'DEPENDENT',
    isOwner: false,
    ownerUserId: null,
    primaryContactUserId: 'erdan'
  }
  assert.equal(describe(mother, { id: 'other' }).key, 'AUTHORIZED')
})