const { test, beforeEach } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const root = '../miniprogram/'
const mode = require(root + 'utils/care-mode')
const focus = require(root + 'utils/speech-focus')
const floating = require(root + 'utils/ai-float')
const speech = require(root + 'utils/care-speech')
const { important } = require(root + 'utils/care-notices')
const api = {}
require.cache[require.resolve(root + 'utils/api')] = { exports: api }
const { createReplySpeech } = require(root + 'utils/reply-speech')
const { player } = require(root + 'components/ai-float-ball/playback')
const appConfig = require(root + 'app.json')
const tick = () => new Promise(resolve => setImmediate(resolve))
let def, app, stack, store, players, routes, modal, errors, calls, downloads
global.App = global.Component = global.Page = x => { def = x }
global.getApp = () => app
global.getCurrentPages = () => stack
function load(file) {
  delete require.cache[require.resolve(root + file)]
  require(root + file)
  const instance = { ...def, ...def.methods, data: structuredClone(def.data || {}),
    setData(patch, done) { Object.assign(this.data, patch); if (done) done() } }
  return instance
}
function account(id) { app.setSession('synthetic-session', { id }, 600) }
function audio() {
  const a = { playbackRate: 1, played: 0, play() { this.played++ }, pause() {},
    stop() { this.stopped = true }, destroy() { this.closed = true } }
  for (const event of ['Play', 'Ended', 'Error', 'Pause', 'Stop']) a['on' + event] = cb => { a[event] = cb }
  players.push(a)
  return a
}
beforeEach(() => {
  focus.reset()
  players = []; routes = []; errors = []; calls = []; downloads = []
  store = new Map()
  stack = [{ route: 'pages/home/home' }]
  global.wx = {
    setStorageSync: (k, v) => store.set(k, structuredClone(v)), getStorageSync: k => store.get(k),
    removeStorageSync: k => store.delete(k), clearStorageSync: () => store.clear(),
    reLaunch: e => { routes.push(e.url); e.complete() }, switchTab: e => routes.push(e.url),
    navigateTo: e => routes.push(e.url), navigateBack: () => routes.push('back'),
    getWindowInfo: () => ({ windowWidth: 375, windowHeight: 800, screenHeight: 800,
      statusBarHeight: 24, safeArea: { top: 24, bottom: 768 } }),
    getMenuButtonBoundingClientRect: () => ({ bottom: 64 }),
    showModal: m => { modal = m }, showToast: e => errors.push(e.title),
    getDeviceInfo: () => ({ platform: 'devtools' }), env: { USER_DATA_PATH: 'synthetic' },
    getFileSystemManager: () => ({ unlink() {}, writeFile(opts) { opts.success() } }),
    createInnerAudioContext: audio,
    request(e) { calls.push(e); return { abort() {} } },
    downloadFile(e) { downloads.push(e); return { abort() {} } }
  }
  app = load('app.js')
  app.globalData = {}
  account('synthetic-a')
})
function enter() { mode.update({ enabled: true }) }
const event = id => ({ currentTarget: { dataset: { id } } })
test('设置进入默认大字，取消退出与确认退出均不影响会话、路由和未提交字段', () => {
  const settings = load('pages/reminder-settings/reminder-settings')
  const session = app.getSession()
  settings.enterCare()
  assert.equal(routes[0], '/pages/home/home')
  assert.equal(mode.current().font, 'large')
  mode.register({ data: { value: '未提交' } })
  const holder = { ...def, data: { ...def.data }, setData(patch) { Object.assign(this.data, patch) } }
  holder.onLoad()
  const bar = load('components/care-bar/index')
  bar.font({ currentTarget: { dataset: { value: 'standard' } } })
  assert.match(holder.data.careClass, /care-standard/)
  bar.exit()
  assert.equal(modal.title, '确定退出关怀模式？')
  modal.success({ confirm: false })
  assert.equal(mode.current().enabled, true)
  bar.exit()
  modal.success({ confirm: true })
  assert.equal(holder.data.careClass, '')
  assert.equal(holder.data.value, '未提交')
  assert.equal(app.getSession(), session)
  assert.equal(mode.current().font, 'standard')
  holder.onUnload()
})
test('注销缓存只恢复白名单偏好，跨账号及冷启动隔离开关、语速和朗读', () => {
  mode.update({ enabled: true, font: 'standard', rate: 0.8, read: false, privateText: '不保存' })
  floating.setAutoSpeak(false)
  store.set('transient', 'discard')
  app.logout()
  assert.deepEqual([...store.keys()], [mode.KEY])
  assert.equal(JSON.stringify(store.get(mode.KEY)).includes('privateText'), false)
  account('synthetic-b')
  assert.equal(mode.current().enabled, false)
  assert.equal(floating.autoSpeak(), true)
  account('synthetic-a')
  app.onLaunch()
  assert.equal(floating.autoSpeak(), false)
  assert.deepEqual(mode.current(), { enabled: true, font: 'standard', rate: 0.8, read: false, speech: false })
})
test('各业务页有单一关怀工具栏、四个普通 Tab 保留，登录和重设页排除', () => {
  assert.equal(appConfig.tabBar.list.length, 4)
  const read = file => fs.readFileSync(require.resolve(root + file), 'utf8')
  for (const route of appConfig.pages) {
    const enabled = !/login|password-reset/.test(route)
    assert.equal((read(route + '.wxml').match(/<care-bar /g) || []).length, +enabled, route)
    assert.equal(read(route + '.js').includes('care-mode').valueOf(), enabled, route)
  }
})
test('关怀模式取消 Tab 预留，保存球坐标不变，小屏和原生导航约束有效', () => {
  const tab = load('custom-tab-bar/index')
  const pos = { x: 22, y: 305 }
  floating.rememberPosition('synthetic-a', pos)
  for (const width of [320, 375, 430]) {
    wx.getWindowInfo = () => ({ windowWidth: width, windowHeight: 640, screenHeight: 640, safeArea: { bottom: 612 } })
    for (const { pagePath } of appConfig.tabBar.list) {
      stack = [{ route: pagePath, getTabBar: () => tab }]
      mode.update({ enabled: false }); tab.syncCare()
      assert.equal(tab.data.careHidden, false)
      assert.ok(floating.geometry('HOME').tabBarTop < 612)
      enter(); tab.syncCare()
      const g = floating.geometry('HOME')
      assert.equal(tab.data.careHidden, true)
      assert.equal(g.tabBarTop, 612)
      assert.deepEqual(g.restore(floating.savedPosition()), pos)
      assert.ok(g.maxY + g.ballSize <= 612)
    }
  }
})
test('其他页面保持胶囊型 Tab，切到 AI 助手页改为普通通栏 Tab', () => {
  const read = file => fs.readFileSync(require.resolve(root + file), 'utf8')
  const wxml = read('custom-tab-bar/index.wxml')
  const wxss = read('custom-tab-bar/index.wxss')
  // 样式必须直接跟随高亮下标，避免各页 onShow 只改 selected 时残留上一页的 Tab 形态
  assert.ok(wxml.includes("selected === 2 ? 'tabbar--plain' : ''"))
  assert.match(wxss, /\.tabbar\s*\{[^}]*bottom:\s*calc\(4rpx \+ env\(safe-area-inset-bottom\)\)/)
  assert.match(wxss, /\.tabbar--plain\s*\{[^}]*left:\s*0[^}]*right:\s*0[^}]*bottom:\s*0[^}]*height:\s*calc\(88rpx \+ env\(safe-area-inset-bottom\)\)[^}]*padding:\s*0[^}]*border-radius:\s*0/)
  assert.match(wxss, /\.tabbar--plain\s+\.tabbar-item\s*\{[^}]*height:\s*88rpx/)
  assert.match(wxss, /\.tabbar--plain\s+\.tabbar-item\.is-active\s*\{[^}]*background:\s*transparent/)
  assert.doesNotMatch(wxss, /\.tabbar--plain\s*\{[^}]*box-shadow:\s*0 12rpx/)
  // 双图标预渲染，切选中态只切 opacity，不再反复替换 image src
  assert.ok(wxml.includes('tabbar-icon--idle') && wxml.includes('tabbar-icon--active'))

  const tab = load('custom-tab-bar/index')
  let renders = 0
  tab.setData = function (patch, done) {
    renders++
    Object.assign(this.data, patch)
    if (done) done()
  }
  for (let i = 0; i < appConfig.tabBar.list.length; i++) {
    const { pagePath } = appConfig.tabBar.list[i]
    stack = [{ route: pagePath, getTabBar: () => tab }]
    tab.syncSelected()
    assert.equal(tab.data.selected, i)
  }
  const before = renders
  tab.activate(3, false)
  assert.equal(renders, before, '值没变化时不重复 setData')
  tab.onTap({ currentTarget: { dataset: { index: '2', path: '/pages/ai/ai' } } })
  assert.equal(tab.data.selected, 2)
  tab.onTap({ currentTarget: { dataset: { index: '1', path: '/pages/reminders/reminders' } } })
  assert.equal(tab.data.selected, 1)
  assert.doesNotMatch(read('custom-tab-bar/index.js'), /show\(\)\s*\{[^}]*syncSelected\(\)/)
})

test('首页五模块跳转及用药管理沿用指定档案，语音顺序与入口一致', () => {
  enter()
  const home = load('pages/home/home')
  home.data.profileId = 'profile-test'
  const ids = home.data.modules.map(x => x.id)
  assert.deepEqual(ids, ['today', 'manage', 'ask', 'family', 'news'])
  for (const id of ids) home.openModule(event(id))
  assert.equal(app.globalData.reminderProfileId, home.data.profileId)
  assert.equal(app.globalData.aiEntryMode, 'chat')
  assert.equal(home.data.management, true)
  for (const page of ['records', 'plan-list', 'calendar']) home.manageRoute({ currentTarget: { dataset: { page } } })
  assert.equal(routes.length, 7)
  assert.ok(routes.slice(-3).every(x => x.endsWith('?profileId=profile-test')))
  for (const url of routes) assert.ok(appConfig.pages.includes(url.slice(1).split('?')[0]))
})
test('关怀顶部设置与退出按钮只在首页显示，其他页面只保留返回或首页按钮', () => {
  const wxml = fs.readFileSync(require.resolve(root + 'components/care-bar/index.wxml'), 'utf8')
  const css = fs.readFileSync(require.resolve(root + 'components/care-bar/index.wxss'), 'utf8')
  assert.match(wxml, /wx:if="{{!home}}" class="btn bar-btn back" bindtap="goBack"/)
  assert.match(wxml, /\{\{back \? '‹ 返回' : '返回首页'\}\}/)
  assert.match(wxml, /style="margin-left:0; margin-right:auto;"/)
  assert.match(css, /\.bar--back \{ justify-content:flex-start; \}/)
  assert.match(css, /\.bar--back \.back \{[^}]*margin-left:0 !important; margin-right:0 !important/)
  assert.match(css, /\.back \{[^}]*margin-left:0 !important; margin-right:auto !important/)
  assert.match(wxml, /wx:if="{{home}}"[^>]*bindtap="settings"/)
  assert.match(wxml, /wx:if="{{home}}"[^>]*bindtap="exit"/)
  assert.equal((wxml.match(/bindtap="settings"/g) || []).length, 1)
  assert.equal((wxml.match(/bindtap="exit"/g) || []).length, 1)
})
test('关怀模式只优先展示未读申请及预警，公告和普通消息不伪造待处理状态', () => {
  assert.ok(important({ title: '提醒', link: '/pages/family/family' }))
  assert.ok(important({ title: '低库存预警' }))
  assert.equal(important({ title: '低库存预警', read: true }), false)
  assert.equal(important({ title: '已解除 · 库存不足' }), false)
  assert.equal(important({ title: '普通消息' }), false)
})
test('整页从设置开始按页面顺序朗读，动态内容即时合成，读完清除高亮且不导航', async () => {
  enter()
  const home = load('pages/home/home')
  home.setData({
    greeting: '下午好', user: { displayName: '王二狗' },
    role: '被照护型', profileName: '王二狗的用药档案',
    hasProfile: true, loading: false, pendingCount: 1, upcoming: '18:25',
    next: { time: '18:25', medicineName: '演示 · 阿莫西林胶囊', dosageText: '饭后服，每日 3 次，共 16 天' },
    viewOnly: false, importantCount: 0, careEntries: [], noticeFailed: false, unreadCount: 0
  })
  const spoken = []
  api.synthesizeAiReply = async text => { spoken.push(text); return new ArrayBuffer(80) }
  home.readModules()
  const expected = [
    { id: 'bar-settings', asset: 'page-settings' },
    { id: 'bar-exit', asset: 'page-exit' },
    { id: 'care-identity', text: '下午好，当前登录账号，王二狗' },
    { id: 'care-daily', text: '被照护型，王二狗的用药档案，今日待服药1次，下一次提醒18:25，待确认18:25，演示 · 阿莫西林胶囊，饭后服，每日 3 次，共 16 天' },
    { id: 'care-features', asset: 'page-features' },
    { id: 'today', asset: 'page-today' },
    { id: 'manage', asset: 'page-manage' },
    { id: 'ask', asset: 'page-ask' },
    { id: 'family', asset: 'page-family' },
    { id: 'news', asset: 'page-news' },
    { id: 'care-more', asset: 'page-more' },
    { id: 'care-note', asset: 'page-note' }
  ]
  for (const step of expected) {
    if (step.text) { await tick(); await tick() }
    const a = players.at(-1)
    assert.equal(home.data.playingId, '')
    if (step.text) assert.match(a.src, /care-page-.*\.wav$/)
    else assert.equal(a.src, '/assets/care/' + step.asset + '.mp3')
    a.Play()
    assert.equal(home.data.playingId, step.id)
    a.Ended()
  }
  assert.equal(home.data.reading, false)
  assert.equal(home.data.playingId, '')
  assert.deepEqual(spoken, [expected[2].text, expected[3].text])
  assert.equal(routes.length, 0)
  const assets = [...home.data.modules.map(x => x.id), 'saved', 'accepted', 'sample',
    'page-settings', 'page-exit', 'page-features', 'page-today', 'page-manage',
    'page-ask', 'page-family', 'page-news', 'page-more', 'page-note']
  for (const id of assets) {
    const buf = fs.readFileSync(require.resolve(root + 'assets/care/' + id + '.mp3'))
    assert.equal(buf[0], 0xFF)
    assert.equal(buf[1] & 0xE0, 0xE0)
    assert.ok(buf.length > 2000)
  }
})
test('暂停、失败、切页、停读、关闭模式清空高亮并忽略迟到回调', () => {
  enter()
  const page = load('pages/home/home')
  for (const cancel of [a => a.Pause(), a => a.Error(), () => page.onHide(), () => page.readModules(), () => mode.update({enabled:false})]) {
    page.readModules()
    const a = players.at(-1)
    a.Play()
    cancel(a)
    a.Ended(); a.Play()
    assert.equal(page.data.playingId, '')
    assert.ok(a.closed)
    assert.equal(players.at(-1), a)
  }
})
test('三档语速均写入试听、点读、反馈、WAV 和 MP3 播放器，播放互斥', async () => {
  api.synthesizeAiReply = async () => new ArrayBuffer(80)
  const wav = createReplySpeech(() => {}, assert.fail)
  const mp3 = player(() => {})
  for (const rate of [0.8, 1, 1.2]) {
    mode.update({ enabled: true, rate })
    speech.preview()
    const sample = players.at(-1)
    assert.equal(sample.playbackRate, rate)
    speech.modules([{id:'ask'}])
    assert.ok(sample.closed)
    assert.equal(players.at(-1).playbackRate, rate)
    speech.feedback({careVisible:true}, 'saved')
    const result = players.at(-1)
    assert.equal(result.playbackRate, rate)
    await wav.play('a', '合成内容')
    const reading = players.at(-1)
    assert.ok(result.closed)
    assert.equal(reading.playbackRate, rate)
    mp3.add('测试')
    assert.ok(reading.stopped)
    calls.at(-1).success({ statusCode: 200, data: { url: '/ai/reply-speech/' + 'a'.repeat(36) + '.mp3' } })
    downloads.at(-1).success({ statusCode: 200, tempFilePath: 'local.mp3' })
    const mp = players.find(a => a.src === 'local.mp3')
    assert.equal(mp.playbackRate, rate)
    mp.Ended()
  }
  mp3.destroy()
})
test('录音或切账号取消迟到的合成与下载，不覆盖文字或自动恢复', async () => {
  enter()
  const wav = createReplySpeech(() => {}, assert.fail)
  let resolve
  api.synthesizeAiReply = () => new Promise(ready => { resolve = ready })
  const pending = wav.play('a', '问题')
  focus.microphone(true)
  resolve(new ArrayBuffer(80))
  await pending
  speech.preview()
  assert.equal(players.length, 0)
  focus.microphone(false)
  const mp3 = player(() => {})
  mp3.add('文字')
  calls[0].success({statusCode:200, data:{url:'/ai/reply-speech/' + 'b'.repeat(36) + '.mp3'}})
  account('synthetic-b')
  downloads[0].success({statusCode:200, tempFilePath:'late.mp3'})
  assert.equal(players[0].played, 0)
  mp3.destroy()
})
test('普通和关怀首页加载同一个后端档案与剂次，模式切换不触发写入', async () => {
  api.getMe = async () => ({id:'synthetic-a',currentProfileId:'p1'})
  api.listProfiles = async () => [{id:'p1', isOwner:true, displayName:'虚构测试档案'}]
  const day = require(root+'utils/format').todayStr()
  api.listReminders = async (_,profile) => {
    assert.equal(profile,'p1')
    return [{id:'task', planId:'plan', profileId:'p1', scheduledAt:day+'T09:00:00', status:'PENDING'},
      {id:'other', profileId:'p2', scheduledAt:day+'T08:00:00',status:'PENDING'}]
  }
  const home = load('pages/home/home')
  await home.load()
  const regular = home.data.todayList
  assert.equal(regular.length,1)
  enter()
  await home.load()
  assert.deepEqual(home.data.todayList,regular)
  assert.equal(home.data.profileId,'p1')
})
test('不支持倍速时有明确降级，关闭功能朗读时无点读和成功语音', () => {
  mode.update({enabled:true,read:false,rate:1.2})
  speech.modules([{id:'news'}])
  speech.feedback({careVisible:true},'saved')
  assert.equal(players.length,0)
  assert.equal(focus.rate({}),false)
  assert.match(errors.at(-1),/不支持调速/)
})

test('计划接收失败、无结果不朗读，后端确认后才读一次且不重复提交', async () => {
  enter()
  const page = load('pages/plan-code/plan-code')
  page.careVisible = true
  page.setData({ code:'test-invite', profiles:[{id:'t1',displayName:'演示档案'}], preview:{targetProfileId:'t1'} })
  let count = 0
  api.acceptPlanCode = async () => {
    count++
    if (count === 1) throw Error('无权限')
    return count === 2 ? {} : { planIds: ['plan-test'] }
  }
  for (let i = 0; i < 3; i++) {
    page.accept()
    const confirm = modal.success
    confirm({confirm:true})
    confirm({confirm:true})
    await tick()
    assert.equal(count, i+1)
    assert.equal(players.length, i===2 ? 1 : 0)
  }
  assert.equal(page.data.receipt.profileId,'t1')
  assert.equal(players[0].src,'/assets/care/accepted.mp3')
  players[0].Ended()
})

test('关怀确认服药复用真实页面权限和提交锁，失败无语音，成功仅一个动作', async () => {
  enter()
  const page = load('pages/reminders/reminders')
  page.careVisible = true
  page.setData({ profileId:'p-one' })
  page.load = async () => {}
  wx.showLoading = wx.hideLoading = () => {}
  const item = { id:'one', status:'MISSED', canRecord:false, canConfirm:true, profileId:'p-one' }
  const e = {currentTarget:{dataset:{item}}}
  modal = null
  page.quickTake(e)
  assert.equal(modal,null)
  item.canRecord = true
  const submit = []
  api.reminderAction = async (...payload) => {
    submit.push(payload)
    if (submit.length === 1) throw Error('被拒绝')
  }
  for (let i=0; i<2; i++) {
    page.quickTake(e)
    modal.success({confirm:true})
    modal.success({confirm:true})
    await tick()
    assert.equal(submit.length, i+1)
    assert.equal(players.length,i)
  }
  assert.deepEqual(submit[1], ['one','TAKEN'])
  assert.equal(players[0].src,'/assets/care/saved.mp3')
  players[0].Ended()
})

test('两档字体切换不重新加载、不清空原计划表单，也不创建库存写请求', async () => {
  enter()
  const page = load('pages/plans/plans')
  let reads = 0
  api.getPlanHistory = async id => {
    reads++
    return {id, profileId:'test-profile', historyStatus:'ACTIVE', canManage:true, medicineName:'虚构药品',
      times:['09:00'],doseAmount:'1',doseUnit:'测试单位'}
  }
  await page.onLoad({profileId:'test-profile',planId:'plan-one'})
  page.changeRevision({currentTarget:{dataset:{field:'doseAmount'}},detail:{value:'2'}})
  const original = structuredClone(page.data.revisionForm)
  assert.equal(original.doseAmount,'2')
  mode.update({font:'standard'})
  assert.equal(page.data.careClass,'care-ui care-standard')
  mode.update({enabled:false})
  assert.deepEqual(page.data.revisionForm,original)
  assert.equal(reads,1)
  assert.equal(calls.length,0)
  page.onUnload()
})

test('同档案两种模式读取相同计划、记录、药盒及消息，关怀版只调展示顺序', async () => {
  const profileId = 'synthetic-p'
  const plan = {id:'plan-x', profileId, medicineId:'drug-x', canEdit:true, historyStatus:'ACTIVE',
    medicineName:'合成测试', times:['09:00'], startDate:'2026-12-01', endDate:'2026-12-31'}
  const received = []
  api.listPlanHistory = async q => { received.push(q.profileId); return {items:[plan],total:1} }
  api.planInventory = async detail => {
    assert.equal(detail.id,plan.id)
    return {profileId, planId:plan.id, medicineId:plan.medicineId, revision:2, boxes:[{id:'box',unit:'片',quantity:5,expiryDate:'2030-01-01'}]}
  }
  api.listRecords = async id => { received.push(id); return [{id:'rx',action:'TAKEN',actualAt:'2026-12-10T09:00:00',profileId}] }
  api.getNotifications = async () => ({items:[{id:'a',title:'普通消息'},{id:'b',title:'低库存预警'}]})
  wx.setNavigationBarTitle = () => {}
  const list = load('pages/plan-list/plan-list')
  const records = load('pages/records/records')
  const news = load('pages/notifications/notifications')
  const pages = [list, records, news]
  for (const p of pages) p.onLoad({profileId})
  async function inspect() {
    await Promise.all([list.load(false),records.load(),news.load()])
    list.setData({detail:plan,editor:null})
    await list.openStock()
    assert.equal(list.data.items[0].id,plan.id)
    assert.equal(records.data.list[0].id,'rx')
    assert.equal(list.data.stockSummary.total,'5 片')
    return [list.data.items,records.data.list,list.data.editor.boxes,news.data.list]
  }
  const regular = await inspect()
  assert.deepEqual(news.data.originalOrder,[0,1])
  enter()
  assert.deepEqual(await inspect(),regular)
  assert.deepEqual(news.data.priorityOrder,[1,0])
  assert.deepEqual(received,[profileId,profileId,profileId,profileId])
  pages.forEach(p => p.onUnload())
})

test('点击首页今日用药卡跳到提醒页，读取失败或无档案时不误跳', () => {
  enter()
  const home = load('pages/home/home')
  home.setData({ loading: false, hasProfile: true, profileId: 'profile-test' })
  home.openDaily()
  assert.equal(routes.at(-1), '/pages/reminders/reminders')
  assert.equal(app.globalData.reminderProfileId, 'profile-test')
  routes.length = 0
  home.setData({ loadError: true, hasProfile: false, profileId: '' })
  home.openDaily()
  assert.equal(routes.length, 0)
  const wxml = fs.readFileSync(require.resolve(root + 'pages/home/home.wxml'), 'utf8')
  assert.match(wxml, /id="care-daily"[^>]*bindtap="openDaily"/)
  assert.match(wxml, /catchtap="load"/)
})

test('个人消息同步首页和我的，公告未读仅显示在公告入口，公告服务失败不影响个人角标', async () => {
  enter()
  api.getNotifications = async () => ({ items: [{ id: 'x', read: false, title: '照护申请' }], unreadCount: 1 })
  api.getAnnouncements = async () => [{ id: 'notice-a' }, { id: 'notice-b' }]
  const home = load('pages/home/home')
  await home.loadUnread()
  const profile = load('pages/profile/profile')
  profile.onLoad()
  const news = load('pages/notifications/notifications')
  await Promise.all([news.load(), news.loadAnnouncements()])
  assert.equal(news.data.announcementUnread, 2)
  assert.equal(home.data.unreadCount, 1)
  assert.equal(home.data.importantCount, 1)
  assert.equal(profile.data.unreadCount, 1)
  api.getNotifications = async () => ({ items: [{ id: 'x', read: true, title: '照护申请' }], unreadCount: 0 })
  api.markAllNotificationsRead = async () => ({ unreadCount: 0 })
  await news.markAllRead()
  assert.equal(home.data.unreadCount, 0)
  assert.equal(home.data.importantCount, 0)
  assert.equal(profile.data.unreadCount, 0)
  assert.equal(news.data.announcementUnread, 2)
  news.enterManage()
  news.toggleSelectAll()
  api.markNotificationsUnread = async () => ({ unreadCount: 1 })
  await news.markSelectedUnread()
  api.getAnnouncements = async () => { throw new Error('offline') }
  await news.loadAnnouncements()
  assert.equal(home.data.unreadCount, 1)
  assert.equal(profile.data.unreadCount, 1)
  assert.equal(news.data.unreadCount, 1)
  assert.equal(news.data.announcementUnread, 0)
  assert.equal(home.data.noticeFailed, false)
  home.onUnload()
  profile.onUnload()
})

test('家庭照护页可独立处理待接收计划，不依赖消息列表', async () => {
  const family = load('pages/family/family')
  api.pendingPlanInvitations = async () => [{ id: 'a', code: 'test+1', change: true }]
  await family.loadPendingPlans()
  family.reviewPending(event('other'))
  assert.deepEqual(routes, [])
  family.reviewPending(event('a'))
  assert.deepEqual(routes, ['/pages/plan-code/plan-code?code=test%2B1'])
  api.pendingPlanInvitations = async () => { throw new Error('offline') }
  await family.loadPendingPlans()
  assert.equal(family.data.pendingError, true)
  assert.deepEqual(family.data.pendingPlans, [])
})

test('非首页业务页提供底部语音播报，内容按页面顺序生成并可暂停、切页停止', async () => {
  const reading = require(root + 'utils/care-page-reading')
  for (const route of appConfig.pages) {
    const enabled = !/login|password-reset/.test(route)
    const wxml = fs.readFileSync(require.resolve(root + route + '.wxml'), 'utf8')
    if (!enabled || route === 'pages/home/home' || route === 'pages/ai/ai') {
      assert.equal(wxml.includes('<care-read-dock'), false, route)
    } else {
      assert.equal((wxml.match(/<care-read-dock /g) || []).length, 1, route)
    }
  }

  for (const id of ['today', 'manage', 'ask', 'family', 'news']) {
    const svg = fs.readFileSync(require.resolve(root + 'assets/care/' + id + '.svg'), 'utf8')
    assert.match(svg, /stroke="#2B7DE9"/, id)
    assert.equal(svg.includes('#0959bc'), false, id)
  }
  const calCss = fs.readFileSync(require.resolve(root + 'pages/calendar/calendar.wxss'), 'utf8')
  assert.match(calCss, /\.care-ui \.cal-page \.cal-cell \{[^}]*height: auto;[^}]*min-height: 64px;/)
  // 首页「更多服务」按钮与上方功能卡片保持间距，不粘连
  const homeCss = fs.readFileSync(require.resolve(root + 'pages/home/home.wxss'), 'utf8')
  assert.match(homeCss, /\.care-home \.care-more \{ margin-top:14px; \}/)
  // 底部语音播报胶囊高 54px、离底 12px，个人页与通用关怀页的底部留白必须大于两者之和
  const appCss = fs.readFileSync(require.resolve(root + 'app.wxss'), 'utf8')
  const profileCss = fs.readFileSync(require.resolve(root + 'pages/profile/profile.wxss'), 'utf8')
  assert.ok(appCss.includes('.care-ui .page { min-height:calc(100vh - 63px); padding-left:12px; padding-right:12px; padding-bottom:calc(96px + env(safe-area-inset-bottom)); }'))
  assert.ok(profileCss.includes('.care-ui .page { padding-bottom:calc(104px + env(safe-area-inset-bottom)); }'))
  const noticeItems = reading.itemsFor({
    route: 'pages/notifications/notifications',
    data: {
      unreadCount: 3,
      list: [
        { title: '普通提醒', body: '请按时服用', timeText: '12-28 15:00', unread: false },
        { title: '家人照护申请', body: '请确认', timeText: '12-28 15:04', unread: true, priority: true }
      ],
      priorityOrder: [1, 0],
      originalOrder: [0, 1],
      care: { enabled: true },
      loading: false
    }
  })
  assert.match(noticeItems[0].text, /^消息中心/)
  assert.match(noticeItems[1].text, /3 条未读/)
  assert.match(noticeItems[2].text, /^重要消息/)
  const notices = reading.itemsFor({ route: 'pages/announcements/announcements',
    data: { state: 'ready', announcements: [{ title: '关怀模式上线', summary: '功能介绍', unread: true }] } })
  assert.match(notices[1].text, /关怀模式上线.*功能介绍/)
  assert.ok(noticeItems.findIndex(i => /优先|重要/.test(i.id) || i.text.indexOf('重要消息') === 0) >= 0)
  const noticeOrder = noticeItems.map(i => i.text).join('|')
  assert.ok(noticeOrder.indexOf('家人照护申请') < noticeOrder.indexOf('普通提醒'))

  const reminderItems = reading.itemsFor({
    route: 'pages/reminders/reminders',
    data: {
      profileName: '王二狗的用药档案', pendingToday: 1, totalToday: 3,
      tabs: [{ key: 'PENDING', label: '待服药' }, { key: 'ALL', label: '全部' }], active: 'PENDING',
      loading: false,
      list: [
        { id: 'r1', showDate: true, date: '今天', weekday: '周一', time: '18:25', medicineName: '演示 · 阿莫西林胶囊', statusText: '待服药', dosageText: '饭后服，每日 3 次，共 16 天', profileName: '王二狗的用药档案', sourceLabel: '用药计划', canConfirm: true }
      ]
    }
  })
  assert.match(reminderItems[0].text, /^用药提醒/)
  assert.match(reminderItems[1].text, /王二狗的用药档案/)
  assert.match(reminderItems[3].text, /18:25.*阿莫西林胶囊.*待服药/)

  enter()
  const page = {
    route: 'pages/notifications/notifications',
    data: {
      totalUnread: 0, announcements: [], list: [], loading: false,
      originalOrder: [], priorityOrder: [], care: { enabled: true }
    },
    highlighted: [],
    onCareReading(id) { this.highlighted.push(id) }
  }
  stack = [page]
  api.synthesizeAiReply = async () => new ArrayBuffer(80)
  const dock = load('components/care-read-dock/index')
  def.lifetimes.attached.call(dock)
  assert.equal(dock.data.visible, true)
  assert.equal(dock.data.big, true)
  dock.toggle()
  for (let i = 0; i < 3; i++) { await tick(); await tick(); const a = players.at(-1); a.Play(); a.Ended() }
  assert.equal(dock.data.reading, false)
  assert.equal(page.highlighted[0], 'title')
  assert.ok(page.highlighted.includes('empty'))
  assert.equal(players.length, 3)

  dock.toggle()
  await tick(); await tick()
  const active = players.at(-1)
  active.Play()
  assert.equal(dock.data.reading, true)
  dock.toggle()
  assert.equal(dock.data.reading, false)
  assert.equal(active.stopped, true)

  dock.toggle()
  await tick(); await tick()
  const hiddenPlayer = players.at(-1)
  hiddenPlayer.Play()
  def.pageLifetimes.hide.call(dock)
  assert.equal(dock.data.reading, false)
  assert.equal(hiddenPlayer.stopped, true)

  mode.update({ read: false })
  const toasts = errors.length
  dock.toggle()
  assert.equal(errors.length, toasts + 1)
  assert.match(errors.at(-1), /功能模块朗读/)

  stack = [{ route: 'pages/home/home' }]
  dock.sync()
  assert.equal(dock.data.visible, false)
  def.lifetimes.detached.call(dock)
})
