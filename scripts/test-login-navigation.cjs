// node --test scripts/test-login-navigation.cjs
// 使用小程序的 App、登录页与请求封装，网络请求和页面跳转由测试模拟。
const { test } = require('node:test')
const assert = require('node:assert/strict')
const tick = () => new Promise((resolve) => setImmediate(resolve))
const home = '/pages/home/home'
let app, login, resetPage
global.App = (config) => { app = config }
global.getApp = () => app
global.Page = (config) => { login = config }
require('../miniprogram/app.js')
require('../miniprogram/pages/login/login.js')
global.Page = config => { resetPage = config }
require('../miniprogram/pages/password-reset/password-reset.js')

const fs = require('node:fs')
const path = require('node:path')
const session = { accessToken: 'mock', userId: 'test', expiresIn: 600 }

function setup(responses = {}, initialStorage = {}) {
  const actions = []
  const requests = []
  const toasts = []
  const storage = { ...initialStorage }
  const listeners = {}
  const eventChannel = { on: (name, fn) => { listeners[name] = fn }, emit: (name, data) => listeners[name]?.(data) }
  const reLaunch = options => { actions.push(options.url); options.success?.() }
  global.wx = {
    getWindowInfo: () => ({ statusBarHeight: 20 }),
    getDeviceInfo: () => ({ platform: 'devtools' }),
    getStorageSync: key => storage[key],
    setStorageSync: (key, value) => { storage[key] = value },
    removeStorageSync: key => { delete storage[key] },
    showToast: ({ title }) => toasts.push(title),
    login: ({ success }) => success({ code: 'mock-wechat-code' }),
    request({ url, data, success }) {
      const endpoint = url.split('/api/v1')[1]
      requests.push({ endpoint, data })
      const response = responses[endpoint] || { statusCode: 200, data: session }
      success(response)
    },
    switchTab: reLaunch,
    reLaunch,
    navigateTo: ({ url, success }) => { actions.push(url); success?.({ eventChannel }) },
    navigateBack: () => actions.push('back')
  }
  app.clearSession()
  app.loginTarget = ''
  delete app.passwordResetPhone
  const page = { ...login, data: structuredClone(login.data), setData(values) {
    for (const [path, value] of Object.entries(values)) {
      const [field, child] = path.split('.')
      if (child) this.data[field][child] = value
      else this.data[field] = value
    }
  }}
  page.onLoad()
  const reset = { ...resetPage, data: structuredClone(resetPage.data),
    setData: page.setData, getOpenerEventChannel: () => eventChannel }
  reset.onLoad()
  return { page, reset, actions, requests, toasts, storage }
}

test('演示版登录页仅保留短信验证码与密码入口，无微信登录残留', () => {
  const root = path.join(__dirname, '../miniprogram/pages/login')
  const wxml = fs.readFileSync(path.join(root, 'login.wxml'), 'utf8')
  const css = fs.readFileSync(path.join(root, 'login.wxss'), 'utf8')
  const js = fs.readFileSync(path.join(root, 'login.js'), 'utf8')
  assert.doesNotMatch(wxml + css, /未收到验证码|demoHint|demo-banner--hint|演示测试号/)
  assert.equal((wxml.match(/短信验证码登录/g) || []).length, 1)
  assert.equal((wxml.match(/手机验证码登录/g) || []).length, 1)
  assert.doesNotMatch(wxml, /微信登录|wechat-btn|bindtap="wechatLogin"|showBind|验证手机号|其他登录方式/)
  assert.doesNotMatch(css, /\.wechat-btn|background:\s*#198838|\.sheet-demo/)
  assert.doesNotMatch(js, /wechatLogin\s*\(|api\.wechatLogin|bindWechatPhone|showBind/)
  assert.doesNotMatch(wxml, /data-field="username"|getPhoneNumber|旧账号用用户名登录/)
  assert.match(wxml, /《隐私保护指引》/)
  assert.match(wxml, /不提供诊断、处方或剂量建议/)
})

test('名单外号码只在后端明确演示时自动填入六位码，冷却时不能重发', async () => {
  for (const demo of [true, false]) {
    const { page, requests } = setup({
      '/auth/sms/send': { statusCode: 200, data: { demo, demoCode: '012345', cooldownSeconds: 43 } }
    })
    try {
      page.setData({ phone: '13000000001' })
      page.sendLoginCode()
      await tick()
      assert.equal(page.data.smsCode, demo ? '012345' : '')
      assert.equal(page.data.demoCode, page.data.smsCode)
      assert.equal(page.data.countdownText, '43s')
      page.sendLoginCode()
      assert.equal(requests.length, 1)
      assert.deepEqual(requests[0].data, { phone: '13000000001', scene: 'LOGIN' })
    } finally { page.onUnload() }
  }
})

test('无效手机号不请求，短信发送失败保留提示且不启动倒计时', async () => {
  const { page, requests } = setup({ '/auth/sms/send': { statusCode: 429, data: { message: '请求过于频繁' } } })
  page.setData({ phone: '123' })
  page.sendLoginCode()
  assert.equal(requests.length, 0)
  page.setData({ phone: '13000000001' })
  page.sendLoginCode()
  await tick()
  assert.equal(page.data.phoneError, '请求过于频繁')
  assert.equal(page.data.countdown, 0)
  assert.equal(page.data.sending, false)
})

test('短信登录进入首页，连续点击只发一次请求', async () => {
  const { page, requests, actions } = setup({ '/auth/login/phone': { statusCode: 200, data: { ...session, newUser: true } } })
  page.setData({ phone: '13900001122', smsCode: '123456' })
  page.submitSms()
  page.submitSms()
  await tick()
  assert.deepEqual(requests, [{ endpoint: '/auth/login/phone', data: { phone: '13900001122', code: '123456' } }])
  assert.equal(app.isLoggedIn(), true)
  assert.deepEqual(actions, [home])
})

test('密码登录发送手机号，按选择记住手机号', async () => {
  const { page, requests, storage } = setup({}, { rememberedUsername: 'old-user', rememberedPhone: '13900001122' })
  page.switchMode({ currentTarget: { dataset: { mode: 'password' } } })
  assert.equal(storage.rememberedUsername, undefined)
  assert.equal(page.data.phone, '13900001122')
  page.setData({ password: 'TestPassword' })
  page.submitPassword()
  await tick()
  assert.deepEqual(requests, [{ endpoint: '/auth/login/phone/password', data: { phone: '13900001122', password: 'TestPassword' } }])
  assert.equal(storage.rememberedPhone, '13900001122')
})

test('忘记密码打开独立页面并带入可修改的手机号', () => {
  const { page, reset, actions } = setup()
  page.setData({ mode: 'password', phone: '13900001122' })
  page.forgotPassword()
  assert.deepEqual(actions, ['/pages/password-reset/password-reset'])
  assert.equal(reset.data.phone, '13900001122')
  reset.inputPhone({ detail: { value: '13900001133' } })
  assert.equal(reset.data.phone, '13900001133')
})

test('验证码错误或过期时保留手机号，并停留在验证步骤', async () => {
  for (const message of ['验证码不正确，请重新输入', '验证码已过期，请重新获取']) {
    const { reset, toasts } = setup({ '/auth/password-reset/verify': { statusCode: 400, data: { message } } })
    reset.setData({ phone: '13900001122', code: '654321' })
    await reset.verifyCode()
    assert.equal(reset.data.phone, '13900001122')
    assert.equal(reset.data.step, 'phone')
    assert.equal(reset.data.codeError, message)
    assert.deepEqual(toasts, [])
  }
})

test('重设验证码倒计时期间不再次发码', async () => {
  const { reset, requests } = setup({
    '/auth/password-reset/code': { statusCode: 200, data: { demo: true, demoCode: '654321', cooldownSeconds: 60 } }
  })
  reset.setData({ phone: '13900001122' })
  try {
    await reset.sendCode()
    assert.ok(reset.data.countdown > 0)
    assert.equal(reset.data.code, '654321')
    await reset.sendCode()
    assert.equal(requests.length, 1)
  } finally {
    reset.onUnload()
  }
})

test('两次密码不一致时不提交，成功后回到密码登录页且密码留空', async () => {
  const ticket = 'a'.repeat(43)
  const { page, reset, requests, actions, toasts } = setup({
    '/auth/password-reset/verify': { statusCode: 200, data: { ticket } },
    '/auth/password-reset/complete': { statusCode: 204 }
  })
  reset.setData({ phone: '13900001122', code: '654321' })
  await reset.verifyCode()
  assert.equal(reset.data.step, 'password')
  reset.setData({ newPassword: 'NewTestPassword', confirmPassword: 'WrongPassword' })
  await reset.savePassword()
  assert.equal(reset.data.confirmError, '两次输入的密码不一致')
  assert.equal(requests.length, 1)
  reset.setData({ confirmPassword: 'NewTestPassword' })
  await Promise.all([reset.savePassword(), reset.savePassword()])
  assert.equal(requests.length, 2)
  assert.deepEqual(requests[1], {
    endpoint: '/auth/password-reset/complete',
    data: { ticket, newPassword: 'NewTestPassword', confirmPassword: 'NewTestPassword' }
  })
  assert.deepEqual(actions, ['back'])
  page.onShow()
  assert.equal(page.data.mode, 'password')
  assert.equal(page.data.phone, '13900001122')
  assert.equal(page.data.password, '')
  assert.deepEqual(toasts, ['密码已重设'])
  assert.equal(app.isLoggedIn(), false)
})

test('异常的保存响应不能触发成功或返回登录页', async () => {
  const { reset, actions, toasts } = setup({
    '/auth/password-reset/complete': { statusCode: 200, data: {} }
  })
  reset.ticket = 'a'.repeat(43)
  reset.setData({ step: 'password', newPassword: 'NewTestPassword', confirmPassword: 'NewTestPassword' })
  await reset.savePassword()
  assert.equal(reset.data.step, 'password')
  assert.equal(reset.data.passwordError, '请求未完成，请稍后重试')
  assert.deepEqual(actions, [])
  assert.deepEqual(toasts, [])
})

test('短信验证码错误留在登录页并显示字段提示', async () => {
  const { page, actions } = setup({ '/auth/login/phone': { statusCode: 400, data: { message: '验证码已失效' } } })
  page.setData({ phone: '13900001122', smsCode: '123456' })
  page.submitSms()
  await tick()
  assert.equal(app.isLoggedIn(), false)
  assert.deepEqual(actions, [])
  assert.equal(page.data.codeError, '验证码已失效')
})
