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

test('新手机号先打开注册弹层，没有正式凭证前不写会话或跳转', async () => {
  const step = { state: 'NEED_BIRTH', ticket: 'test-ticket', demo: true, verificationReady: true }
  const { page, actions, storage } = setup({ '/auth/login/phone': { statusCode: 200, data: step } })
  let opened
  page.selectComponent = id => {
    assert.equal(id, '#registration')
    return { start(data) { opened = data } }
  }
  page.setData({ phone: '13900001122', smsCode: '123456' })
  page.submitSms()
  await tick()
  assert.deepEqual(opened, step)
  assert.equal(app.isLoggedIn(), false)
  assert.equal(page.data.smsCode, '')
  assert.equal(JSON.stringify(storage).includes(step.ticket), false)
  assert.deepEqual(actions, [])
  page.onRegistered({ detail: session })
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

/* ------------------------- 密码登录：未注册 / 未设密自动切验证码 ------------------------- */

test('密码登录遇到未注册手机号自动切回验证码登录，保留手机号并清掉旧输入', async () => {
  const { page, requests, actions, toasts } = setup({
    '/auth/login/phone/password': { statusCode: 401, data: { code: 'ACCOUNT_NOT_FOUND', message: '该手机号未绑定账号，请检查手机号' } }
  })
  page.switchMode({ currentTarget: { dataset: { mode: 'password' } } })
  page.setData({ phone: '13800138000', password: 'SomePassword', loginError: '密码错误，请重新输入', smsCode: '123456', demoCode: '123456' })
  page.submitPassword()
  await tick()
  assert.equal(page.data.mode, 'sms')
  assert.equal(page.data.phone, '13800138000')
  assert.equal(page.data.password, '')
  assert.equal(page.data.smsCode, '')
  assert.equal(page.data.demoCode, '')
  assert.equal(page.data.loginError, '')
  assert.equal(page.data.codeError, '')
  assert.equal(page.data.smsNotice, '该手机号尚未注册，已切换到验证码登录，验证后请完善注册信息。')
  assert.deepEqual(toasts, ['手机号未注册，已切换验证码登录'])
  // 只发起了这一次密码登录：不自动发短信、不自动提交、不跳页
  assert.equal(requests.length, 1)
  assert.equal(requests[0].endpoint, '/auth/login/phone/password')
  assert.deepEqual(actions, [])
  assert.equal(app.isLoggedIn(), false)
  assert.equal(page.data.loading, false)
  assert.equal(page.data.countdown, 0)
})

test('账号尚未设置密码时同样切回验证码登录并给出设密指引', async () => {
  const { page, requests, toasts } = setup({
    '/auth/login/phone/password': { statusCode: 401, data: { code: 'PASSWORD_NOT_SET', message: '该账号尚未设置密码' } }
  })
  page.setData({ mode: 'password', phone: '13800138000', password: 'Whatever123' })
  page.submitPassword()
  await tick()
  assert.equal(page.data.mode, 'sms')
  assert.equal(page.data.phone, '13800138000')
  assert.equal(page.data.password, '')
  assert.equal(page.data.loginError, '')
  assert.equal(page.data.smsNotice, '该账号尚未设置密码，请使用验证码登录，登录后可在「我的」中设置密码。')
  assert.deepEqual(toasts, ['账号未设密码，请用验证码登录'])
  assert.equal(requests.length, 1)
})

test('密码错误或登录锁定不切换模式，留在密码登录并显示原因', async () => {
  const { page, toasts, actions } = setup({
    '/auth/login/phone/password': { statusCode: 401, data: { code: 'PASSWORD_MISMATCH', message: '密码错误，请重新输入' } }
  })
  page.setData({ mode: 'password', phone: '13800138000', password: 'WrongPass' })
  page.submitPassword()
  await tick()
  assert.equal(page.data.mode, 'password')
  assert.equal(page.data.phone, '13800138000')
  assert.equal(page.data.password, 'WrongPass')
  assert.equal(page.data.loginError, '密码错误，请重新输入')
  assert.equal(page.data.smsNotice, '')
  assert.deepEqual(toasts, [])
  assert.deepEqual(actions, [])

  // 后端连续输错 5 次后的锁定（429 LOGIN_LOCKED）：同样只是把原因写在密码页上
  const locked = setup({
    '/auth/login/phone/password': { statusCode: 429, data: { code: 'LOGIN_LOCKED', message: '密码错误次数过多，请 10 分钟后再试' } }
  })
  locked.page.setData({ mode: 'password', phone: '13800138000', password: 'WrongPass' })
  locked.page.submitPassword()
  await tick()
  assert.equal(locked.page.data.mode, 'password')
  assert.equal(locked.page.data.loginError, '密码错误次数过多，请 10 分钟后再试')
  assert.equal(locked.page.data.smsNotice, '')
  assert.deepEqual(locked.toasts, [])
  assert.equal(locked.page.data.loading, false)

  // 5xx 只能看到统一兜底文案，同样不能误判成未注册
  const broken = setup({
    '/auth/login/phone/password': { statusCode: 500, data: { code: 'INTERNAL_ERROR', message: '内部错误详情' } }
  })
  broken.page.setData({ mode: 'password', phone: '13800138000', password: 'SomePass' })
  broken.page.submitPassword()
  await tick()
  assert.equal(broken.page.data.mode, 'password')
  assert.equal(broken.page.data.loginError, '暂时无法完成请求，请检查网络后重试')
  assert.equal(broken.page.data.smsNotice, '')
})

test('自动切换后：改手机号或手动切模式会清掉说明条，重设密码返回也会清掉', async () => {
  const { page } = setup({
    '/auth/login/phone/password': { statusCode: 401, data: { code: 'ACCOUNT_NOT_FOUND', message: '该手机号未绑定账号，请检查手机号' } }
  })
  page.setData({ mode: 'password', phone: '13800138000', password: 'SomePass' })
  page.submitPassword()
  await tick()
  assert.ok(page.data.smsNotice)

  // 手动切到密码登录：说明条不该跟过去
  page.switchMode({ currentTarget: { dataset: { mode: 'password' } } })
  assert.equal(page.data.smsNotice, '')

  // 再来一次自动切换，然后改手机号：说明条与旧验证码一起清掉
  page.setData({ mode: 'password', password: 'SomePass' })
  page.submitPassword()
  await tick()
  page.setData({ smsCode: '123456', demoCode: '123456' })
  page.onPhoneInput({ detail: { value: '13900001122' } })
  assert.equal(page.data.phone, '13900001122')
  assert.equal(page.data.smsNotice, '')
  assert.equal(page.data.smsCode, '')

  // 再次自动切换后，输入同一个手机号不该误清掉说明条
  page.setData({ mode: 'password', phone: '13800138000', password: 'SomePass' })
  page.submitPassword()
  await tick()
  assert.ok(page.data.smsNotice)
  page.onPhoneInput({ detail: { value: '13800138000' } })
  assert.ok(page.data.smsNotice)

  // 从重设密码页返回（onShow）：说明条清空，模式回到密码登录
  app.passwordResetPhone = '13800138000'
  page.onShow()
  assert.equal(page.data.mode, 'password')
  assert.equal(page.data.smsNotice, '')
})

test('验证码登录可以直接接着走完：切换后输入手机号收码并登录成功', async () => {
  const { page, requests, actions } = setup({
    '/auth/login/phone/password': { statusCode: 401, data: { code: 'ACCOUNT_NOT_FOUND', message: '该手机号未绑定账号，请检查手机号' } },
    '/auth/sms/send': { statusCode: 200, data: { demo: true, demoCode: '012345', cooldownSeconds: 60 } },
    '/auth/login/phone': { statusCode: 200, data: { ...session, userId: 'new-user', newUser: true } }
  })
  try {
    page.setData({ mode: 'password', phone: '13800138000', password: 'SomePass' })
    page.submitPassword()
    await tick()
    assert.equal(page.data.mode, 'sms')
    page.sendLoginCode()
    await tick()
    assert.equal(page.data.demoCode, '012345')
    assert.deepEqual(requests[1], { endpoint: '/auth/sms/send', data: { phone: '13800138000', scene: 'LOGIN' } })
    page.submitSms()
    await tick()
    assert.equal(app.isLoggedIn(), true)
    assert.deepEqual(actions, [home])
  } finally { page.onUnload() }
})
