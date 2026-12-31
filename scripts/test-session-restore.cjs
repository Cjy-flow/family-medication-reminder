const { test } = require('node:test')
const assert = require('node:assert/strict')
let definition
let app
global.App = config => { definition = config }
global.getApp = () => app
require('../miniprogram/app.js')
const { request } = require('../miniprogram/utils/request')

function setup(route = 'pages/reminders/reminders') {
  const storage = new Map()
  const navigation = []
  global.getCurrentPages = () => [{ route, options: {} }]
  global.wx = {
    getStorageSync: key => storage.get(key),
    setStorageSync: (key, value) => storage.set(key, structuredClone(value)),
    removeStorageSync: key => storage.delete(key),
    clearStorageSync: () => storage.clear(),
    getDeviceInfo: () => ({ platform: 'devtools' }),
    getWindowInfo: () => ({ statusBarHeight: 20 }),
    reLaunch: ({ url, complete }) => { navigation.push(url); complete?.() }
  }
  const restart = () => {
    app = { ...definition, globalData: structuredClone(definition.globalData) }
    app.onLaunch()
    return app
  }
  return { storage, navigation, restart }
}

test('刷新后继续使用未过期的会话，不重定向受保护页面', () => {
  const { restart, storage, navigation } = setup()
  const before = restart()
  before.setSession('existing-token', {
    id: 'member', currentProfileId: 'profile', mustChangePassword: false,
    displayName: '测试会员', phoneMasked: '139****1234'
  }, 600)
  const expiresAt = before.getSession().expiresAt
  before.onHide()
  const after = restart()
  after.onShow()
  assert.deepEqual(after.requireSession(), { token: 'existing-token', expiresAt })
  assert.equal(after.globalData.profileId, 'profile')
  assert.deepEqual(navigation, [])
  const saved = [...storage.values()][0]
  assert.equal(saved.user.phoneMasked, undefined)
  assert.equal(saved.user.displayName, undefined)
})

test('默认从登录页打开时，有效会话直接进入首页', () => {
  const { restart, navigation } = setup('pages/login/login')
  restart().setSession('existing-token', { id: 'member', currentProfileId: 'profile' }, 600)
  restart().onShow()
  let page
  global.Page = definition => { page = definition }
  require('../miniprogram/pages/login/login')
  const login = { ...page, data: structuredClone(page.data), setData(data) { Object.assign(this.data, data) } }
  login.onLoad()
  assert.deepEqual(navigation, ['/pages/home/home'])
})

test('会话过期后清除缓存，刷新不恢复过期登录', () => {
  const { restart, storage, navigation } = setup()
  restart().setSession('expired-token', { id: 'member' }, 600)
  const saved = [...storage.values()][0]
  saved.expiresAt = Date.now() - 1
  const after = restart()
  assert.equal(after.getSession(), null)
  assert.equal(storage.size, 0)
  after.onShow()
  assert.deepEqual(navigation, ['/pages/login/login'])
})

test('保留原有的后台五分钟锁定', () => {
  const { restart, storage } = setup()
  const before = restart()
  before.setSession('existing-token', { id: 'member' }, 3600)
  before.onHide()
  const saved = [...storage.values()][0]
  saved.backgroundAt = Date.now() - 5 * 60 * 1000 - 1
  assert.equal(restart().getSession(), null)
  assert.equal(storage.size, 0)
})

test('主动退出后刷新仍处于退出状态，保留记住的手机号', () => {
  const { restart, storage, navigation } = setup()
  storage.set('deviceId', 'device')
  storage.set('rememberedPhone', '13900001122')
  const before = restart()
  before.setSession('existing-token', { id: 'member' }, 600)
  before.logout()
  assert.equal(restart().getSession(), null)
  assert.equal(storage.get('rememberedPhone'), '13900001122')
  assert.equal(storage.get('deviceId'), 'device')
  assert.deepEqual(navigation, ['/pages/login/login'])
})

test('服务端拒绝旧令牌后，本地会话无法被刷新恢复', async () => {
  const { restart, navigation } = setup()
  restart().setSession('revoked-token', { id: 'member' }, 600)
  global.wx.request = ({ success }) => success({ statusCode: 401, data: { code: 'UNAUTHORIZED' } })
  await assert.rejects(request({ url: '/me', silent: true }), /登录已过期/)
  assert.equal(restart().getSession(), null)
  assert.deepEqual(navigation, ['/pages/login/login'])
})

test('切换账号后旧成功响应、401 和网络失败均不污染当前会话', async () => {
  const { restart, navigation } = setup()
  const app = restart()
  let callback
  global.wx.request = options => { callback = options }
  for (const statusCode of [200,401,0]) {
    app.setSession('before', { id: 'a' }, 600)
    const old = request({ url: '/medication-profiles', silent: true })
    app.setSession('after', { id: 'b' }, 600)
    if (statusCode) callback.success({ statusCode, data: [] })
    else callback.fail({ errMsg: 'offline' })
    await assert.rejects(old, { code: 'SESSION_CHANGED' })
    assert.equal(app.globalData.user.id, 'b')
    assert.deepEqual(navigation, [])
  }
})
