const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const tick = () => new Promise(resolve => setImmediate(resolve))

test('演示版账号与安全隐藏微信绑定入口及解绑弹层', () => {
  const wxml = fs.readFileSync(path.join(__dirname, '../miniprogram/pages/profile/profile.wxml'), 'utf8')
  const settings = fs.readFileSync(path.join(__dirname, '../miniprogram/pages/reminder-settings/reminder-settings.wxml'), 'utf8')
  assert.doesNotMatch(wxml + settings, /微信绑定|解除微信绑定|showWechatVerify|showUnbindVerify|manageWechat/)
  // 账号与安全已移到「我的 → 设置」，沿实际入口校验。
  assert.match(wxml, /bindtap="goReminderSettings"/)
  assert.match(settings, /账号与安全[\s\S]*实名认证/)
})
const user = { id: 'member-one', roles: ['USER'], phoneMasked: '139****1234', wechatBound: false }

let definition
let session
const app = {
  globalData: {},
  getSession: () => session,
  requireSession: () => session,
  clearSession: () => { session = null },
  redirectToLogin: () => { throw new Error('binding must not redirect') }
}
global.getApp = () => app
global.Page = page => { definition = page }
require('../miniprogram/pages/profile/profile')

function setup(response, loginFails = false) {
  session = { token: 'current-session' }
  app.globalData.user = { ...user }
  const requests = []
  const modals = []
  const toasts = []
  let loginCalls = 0
  const storage = { deviceId: 'stable-demo-device' }
  global.wx = {
    getDeviceInfo: () => ({ platform: 'devtools' }),
    getStorageSync: key => storage[key],
    setStorageSync: (key, value) => { storage[key] = value },
    removeStorageSync: key => { delete storage[key] },
    showModal: options => modals.push(options),
    showToast: options => toasts.push(options.title),
    login: options => {
      loginCalls++
      if (loginFails) options.fail()
      else options.success({ code: 'wechat-code-' + loginCalls })
    },
    request(options) {
      const path = options.url.split('/api/v1')[1]
      requests.push({ path, data: options.data, auth: options.header.Authorization })
      const result = response(path, options.data)
      if (result.networkFailure) options.fail({ errMsg: 'request:fail' })
      else options.success(result)
    }
  }
  const page = { ...definition, data: structuredClone(definition.data), setData(data) { Object.assign(this.data, data) } }
  page.applyUser(user)
  const confirm = (confirm = true) => {
    const modal = modals[0]
    modal.success({ confirm })
    modal.complete()
  }
  return { page, requests, toasts, modals, confirm, loginCalls: () => loginCalls }
}

test('取消确认不调用微信授权或后端', async () => {
  const { page, confirm, requests, loginCalls } = setup(() => { throw new Error('unexpected request') })
  page.manageWechat()
  page.manageWechat()
  confirm(false)
  await tick()
  assert.equal(loginCalls(), 0)
  assert.deepEqual(requests, [])
  assert.equal(page.data.wechatBound, false)
})

test('确认后使用当前令牌绑定，刷新后仍留在同一会话', async () => {
  const { page, confirm, requests, modals, toasts, loginCalls } = setup(path => ({
    statusCode: 200, data: path === '/me' ? { ...user, wechatBound: true } : { bound: true }
  }))
  const original = session
  page.manageWechat()
  confirm()
  page.manageWechat()
  await tick()
  assert.equal(loginCalls(), 1)
  assert.deepEqual(requests[0], {
    path: '/me/wechat/bind', data: { code: 'wechat-code-1', deviceId: 'stable-demo-device' }, auth: 'Bearer current-session'
  })
  assert.equal(requests[1].path, '/me')
  assert.equal(page.data.wechatBound, true)
  assert.equal(session, original)
  assert.deepEqual(toasts, ['微信已绑定'])
  // 演示版已隐藏微信绑定入口，解绑弹层不再对用户开放，这里不再断言二次弹窗。
})

test('补验只向账号发送验证码，并用新的微信 code 完成绑定', async () => {
  const { page, confirm, requests, toasts } = setup((path, data) => {
    if (path === '/me') return { statusCode: 200, data: { ...user, wechatBound: true } }
    if (path.endsWith('/code')) return { statusCode: 200, data: { cooldownSeconds: 0, demo: true, demoCode: '654321' } }
    if (!data.smsCode) return { statusCode: 409, data: { code: 'WECHAT_PHONE_VERIFICATION_REQUIRED', message: '请先验证手机号' } }
    return { statusCode: 200, data: { bound: true } }
  })
  page.manageWechat()
  confirm()
  await tick()
  assert.equal(page.data.showWechatVerify, true)
  await page.sendWechatCode()
  assert.equal(requests[1].path, '/me/wechat/bind/code')
  assert.equal(requests[1].data, undefined)
  await page.submitWechat(true)
  assert.deepEqual(requests[2].data, { code: 'wechat-code-2', deviceId: 'stable-demo-device', smsCode: '654321' })
  assert.equal(page.data.showWechatVerify, false)
  assert.deepEqual(toasts, ['微信已绑定'])
})

test('会话过期、绑定冲突、网络或微信授权失败均不显示绑定成功', async () => {
  const cases = [
    [{ statusCode: 401, data: { code: 'UNAUTHORIZED' } }, false, /登录已过期/],
    [{ statusCode: 409, data: { code: 'WECHAT_BOUND_TO_OTHER_PHONE', message: '该微信已绑定其他账号' } }, false, /已绑定其他账号/],
    [{ networkFailure: true }, false, /网络请求失败/],
    [{ statusCode: 502, data: { code: 'WECHAT_UNAVAILABLE', message: '微信服务暂时不可用，请重试' } }, false, /微信服务暂时不可用/],
    [null, true, /微信授权未成功/]
  ]
  for (const [response, loginFails, expected] of cases) {
    const { page, confirm, requests, modals, toasts } = setup(() => response, loginFails)
    page.manageWechat()
    confirm()
    await tick()
    assert.match(modals.at(-1).content, expected)
    assert.equal(page.data.wechatBound, false)
    assert.equal(page.data.wechatBusy, false)
    assert.deepEqual(toasts, [])
    assert.equal(requests.length, loginFails ? 0 : 1)
  }
})
