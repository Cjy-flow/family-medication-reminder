// 只持久化有限的显示和语音偏好，不缓存档案、问题、音频或登录态。
const KEY = 'care.preferences.v1'
const listeners = new Set()
const defaults = { enabled: false, font: 'large', read: true, rate: 1 }
let account = ''
let state = { ...defaults }

function clean(p = {}) {
  return {
    enabled: p.enabled === true,
    font: p.font === 'standard' ? 'standard' : 'large',
    read: p.read !== false,
    rate: [0.8, 1, 1.2].includes(p.rate) ? p.rate : 1,
    ...(typeof p.speech === 'boolean' ? { speech: p.speech } : {})
  }
}

function preferences() {
  const out = {}
  const raw = wx.getStorageSync(KEY)
  if (raw && typeof raw === 'object') Object.keys(raw).forEach(key => {
    if (key.startsWith('u:') && raw[key] && typeof raw[key] === 'object') out[key] = clean(raw[key])
  })
  return out
}

function publish() {
  listeners.forEach(fn => fn(state))
}

function bind(id) {
  require('./speech-focus').reset()
  account = id || ''
  state = { ...defaults }
  if (account) {
    try {
      const saved = preferences()['u:' + account]
      if (saved) state = saved
      // 旧版的设备级开关只迁给首次登录的当前账号。
      const legacy = wx.getStorageSync('autoSpeakAi')
      if (typeof legacy === 'boolean') {
        if (state.speech === undefined) update({ speech: legacy })
        wx.removeStorageSync('autoSpeakAi')
      }
    } catch (_) { /* 本机存储不可读时保持安全默认值 */ }
  }
  publish()
}

function update(patch) {
  if (!account) throw new Error('请先登录')
  const next = clean({ ...state, ...patch })
  wx.setStorageSync(KEY, { ...preferences(), ['u:' + account]: next })
  if (next.enabled !== state.enabled || next.rate !== state.rate || next.read !== state.read) {
    require('./speech-focus').stop()
  }
  state = next
  publish()
}

function subscribe(fn) {
  listeners.add(fn)
  return () => listeners.delete(fn)
}

// 保留原页面的 this、生命周期返回值和路由。切字号仅更新显示字段，不重跑业务 onLoad。
function register(def) {
  const { onLoad, onShow, onHide, onUnload } = def
  function sync(page) {
    const careClass = state.enabled ? 'care-ui care-' + state.font : ''
    if (page.data.careClass !== careClass || page.data.care !== state) {
      page.setData({ care: state, careClass })
    }
  }
  Page({
    ...def,
    data: { ...def.data, care: defaults, careClass: '' },
    onLoad(options) {
      this.offCare = subscribe(() => sync(this))
      sync(this)
      if (onLoad) return onLoad.call(this, options)
    },
    onShow(...args) {
      this.careVisible = true
      sync(this)
      if (onShow) return onShow.apply(this, args)
    },
    onHide() {
      this.careVisible = false
      require('./speech-focus').stop()
      if (onHide) return onHide.call(this)
    },
    onUnload() {
      if (this.offCare) this.offCare()
      if (this.careVisible) require('./speech-focus').stop()
      this.careVisible = false
      if (onUnload) return onUnload.call(this)
    }
  })
}

module.exports = { KEY, bind, subscribe, register, preferences, update,
  current: () => state, account: () => account }
