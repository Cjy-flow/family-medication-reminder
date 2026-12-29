// 系统公告是全员广播，后端不保存个人已读状态；按登录账号在本机记录已看过的公告 ID。
// 只缓存 ID，不缓存公告正文；接口下架的公告自然不会出现在列表里。
const KEY = 'announcement.read.v1'
const LIMIT = 300

function accountId() {
  try {
    const id = require('./care-mode').account()
    if (id) return id
  } catch (_) { /* 未加载关怀模式模块时退回当前账号 */ }
  try {
    const app = typeof getApp === 'function' ? getApp() : null
    return (app && app.globalData && app.globalData.user && app.globalData.user.id) || 'guest'
  } catch (_) {
    return 'guest'
  }
}

function storageKey() {
  return 'u:' + accountId()
}

function all() {
  if (typeof wx === 'undefined' || typeof wx.getStorageSync !== 'function') return {}
  try {
    const raw = wx.getStorageSync(KEY)
    return raw && typeof raw === 'object' && !Array.isArray(raw) ? raw : {}
  } catch (_) {
    return {}
  }
}

function readIds() {
  const saved = all()[storageKey()]
  return Array.isArray(saved) ? saved.filter(id => typeof id === 'string' && id) : []
}

function save(ids) {
  if (typeof wx === 'undefined' || typeof wx.setStorageSync !== 'function') return
  const next = { ...all(), [storageKey()]: Array.from(new Set(ids)).slice(0, LIMIT) }
  try { wx.setStorageSync(KEY, next) } catch (_) { /* 存储不可写时仅本次会话内生效 */ }
}

function markReadMany(ids) {
  const clean = normalize(ids)
  if (clean.length) save([...clean, ...readIds()])
}

function markRead(id) {
  if (!id) return
  markReadMany([String(id)])
}

function markUnreadMany(ids) {
  const remove = new Set(normalize(ids))
  if (!remove.size) return
  save(readIds().filter(id => !remove.has(id)))
}

function markUnread(id) {
  if (!id) return
  markUnreadMany([String(id)])
}

function markAllRead(rows) {
  markReadMany((Array.isArray(rows) ? rows : []).map(row => row && row.id))
}

function normalize(ids) {
  return Array.from(new Set((Array.isArray(ids) ? ids : [])
    .filter(Boolean)
    .map(String)
    .filter(Boolean)))
}

function withState(rows) {
  const seen = new Set(readIds())
  return (Array.isArray(rows) ? rows : []).map(row => Object.assign({}, row, {
    unread: !seen.has(String(row && row.id))
  }))
}

function unreadCount(rows) {
  const seen = new Set(readIds())
  return (Array.isArray(rows) ? rows : []).filter(row => row && row.id && !seen.has(String(row.id))).length
}

module.exports = { KEY, accountId, readIds, markRead, markReadMany, markUnread, markUnreadMany, markAllRead, withState, unreadCount }