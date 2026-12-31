const test = require('node:test')
const assert = require('node:assert/strict')
const api = require('../miniprogram/utils/api')
const tick = () => new Promise(resolve => setImmediate(resolve))

function loadPage(name) {
  let page
  global.Page = config => { page = config }
  require('../miniprogram/pages/' + name + '/' + name)
  return { ...page, data: structuredClone(page.data), setData(patch, cb) {
    Object.assign(this.data, patch)
    if (cb) cb()
  } }
}

test('公告中心刷新摘要与时间，长按切换状态，按 ID 只跳一次，下架及错误不展示旧数据', async () => {
  const urls = []
  const storage = new Map()
  global.getApp = () => ({ requireSession: () => true })
  global.wx = {
    navigateTo: ({ url }) => urls.push(url),
    getStorageSync: k => storage.get(k), setStorageSync: (k, v) => storage.set(k, v),
    showActionSheet: m => m.success({ tapIndex: 0 })
  }
  const page = loadPage('announcements')
  const row = { id: 'n', title: '维护', content: '正文'.repeat(60), publishedAt: '2026-12-01T08:00:00' }
  api.getAnnouncements = async () => [row, { ...row, id: 'old', publishedAt: '2026-11-01T08:00:00' }]
  page.onShow()
  await tick()
  assert.deepEqual(page.data.announcements.map(n => n.id), ['n', 'old'])
  assert.equal(page.data.announcements[0].timeText, '2026-12-01 08:00')
  assert.equal(page.data.announcements[0].summary, '正文'.repeat(36) + '…')
  const event = { currentTarget: { dataset: { id: 'n' } } }
  page.openAnnouncement(event)
  page.openAnnouncement(event)
  assert.deepEqual(urls, ['/pages/announcement-detail/announcement-detail?id=n'])
  row.content = '更新后的正文'
  page.onShow()
  await tick()
  assert.equal(page.data.announcements[0].summary, row.content)
  assert.equal(page.data.announcements[0].unread, true)
  page.longpressAnnouncement(event)
  page.openAnnouncement(event)
  assert.equal(urls.length, 1)
  assert.equal(page.data.announcements[0].unread, false)
  page.longpressAnnouncement(event)
  assert.equal(page.data.announcements[0].unread, true)
  let release
  api.getAnnouncements = () => new Promise(resolve => { release = resolve })
  const earlier = page.loadAnnouncements()
  api.getAnnouncements = async () => []
  await page.loadAnnouncements()
  release([{ id: 'stale' }])
  await earlier
  assert.deepEqual(page.data.announcements, [])
  assert.equal(page.data.state, 'ready')
  api.getAnnouncements = async () => { throw new Error('offline') }
  await page.loadAnnouncements()
  assert.deepEqual(page.data.announcements, [])
  assert.equal(page.data.state, 'error')
})

test('公告详情按 ID 展示同名公告的完整正文，支持失败重试且下架后不显示过期响应', async () => {
  global.getApp = () => ({ requireSession: () => true })
  const page = loadPage('announcement-detail')
  const notice = { id: 'n', title: '版本更新', content: '第一段\n第二段', publishedAt: '2026-12-28T02:28:10' }
  const rows = [{ ...notice, id: 'other', content: '另一条公告' }, notice]
  api.getAnnouncements = async () => rows
  page.onLoad({ id: 'n' })
  page.onShow()
  await tick()
  assert.equal(page.data.state, 'ready')
  assert.deepEqual(page.data.notice, { title: notice.title, timeText: '2026-12-28 02:28',
    content: notice.content, salutation: '', signature: '', signDate: '' })
  Object.assign(notice, { salutation: '各位用户', signature: '测试管理组', signDate: '2026年12月28日' })
  await page.load()
  assert.equal(page.data.notice.salutation, notice.salutation)
  assert.equal(page.data.notice.signature, notice.signature)
  assert.equal(page.data.notice.signDate, notice.signDate)
  assert.equal(page.data.notice.content, notice.content)
  api.getAnnouncements = async () => { throw new Error('offline') }
  await page.load()
  assert.equal(page.data.state, 'error')
  assert.equal(page.data.notice, null)
  api.getAnnouncements = async () => rows
  await page.load()
  assert.equal(page.data.state, 'ready')
  let release
  api.getAnnouncements = () => new Promise(resolve => { release = resolve })
  const earlier = page.load()
  api.getAnnouncements = async () => [rows[0]]
  await page.load()
  release(rows)
  await earlier
  assert.equal(page.data.state, 'missing')
  assert.equal(page.data.notice, null)
})

test('自然月、上月及自定义日期在报表与 CSV 使用同一档案和起止日', async () => {
  const page = loadPage('statistics')
  const now = new Date()
  const date = d => [d.getFullYear(), d.getMonth() + 1, d.getDate()].map(v => String(v).padStart(2, '0')).join('-')
  const today = date(now)
  const first = today.slice(0, 8) + '01'
  const reports = [], exports = []
  api.getExpiring = async () => ({ items: [] })
  api.getStatistics = async params => { reports.push(params); return {} }
  api.exportStatistics = async params => { exports.push(params); return new ArrayBuffer(2) }
  global.wx = { env: { USER_DATA_PATH: '/tmp' }, showLoading() {}, hideLoading() {},
    getFileSystemManager: () => ({ writeFile: options => options.success() }), shareFileMessage() {} }
  async function check(from, to) {
    await tick()
    page.exportReport()
    await tick()
    assert.deepEqual(reports.at(-1), { from, to, profileId: 'family' })
    assert.deepEqual(exports.at(-1), reports.at(-1))
  }
  page.onLoad({ profileId: 'family' })
  await check(first, today)
  page.applyLastMonth()
  await check(date(new Date(now.getFullYear(), now.getMonth() - 1, 1)), date(new Date(now.getFullYear(), now.getMonth(), 0)))
  page.onFrom({ detail: { value: '2024-02-28' } })
  page.onTo({ detail: { value: '2024-02-29' } })
  await check('2024-02-28', '2024-02-29')
  page.applyThisMonth()
  await check(first, today)
})
