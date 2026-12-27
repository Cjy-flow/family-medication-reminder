/**
 * 后端地址。
 *
 * 开发者工具（platform === 'devtools'）固定走 127.0.0.1：模拟器与后端在同一台电脑上，
 * 不受 Wi-Fi 重连、DHCP 换 IP 影响。
 * 真机走电脑的局域网 IP：手机上的 127.0.0.1 指向手机自己，必须用电脑地址。
 *
 * 电脑可能同时有多张活动网卡（以太网接路由器、WLAN 连热点），换网络后 IP 也会变，
 * 所以真机维护一份 LAN_CANDIDATES：请求失败时按顺序自动换下一个地址重试，
 * 并把试通的地址写进 Storage，避免每次换网都要改代码、重新编译预览。
 * 仍可在运行时覆盖：wx.setStorageSync('baseUrl', 'http://192.168.x.x:8080/api/v1')
 */
const DEVTOOLS_BASE_URL = 'http://127.0.0.1:8080/api/v1'
const LAN_CANDIDATES = [
  'http://192.168.232.58:8080/api/v1', // WLAN：手机热点网段 192.168.232.x（当前演示环境，首选）
  'http://192.168.31.41:8080/api/v1'  // 以太网：家用路由器网段 192.168.31.x
]
const LAN_BASE_URL = LAN_CANDIDATES[0]

/**
 * 已经失效的旧地址。用户 Storage 里可能还存着上一次手动设置的 baseUrl，
 * 读到这些主机就丢弃，避免改完代码仍连旧网络。
 */
const STALE_HOSTS = ['192.168.3.54', '192.168.179.58', '192.168.138.58']

/**
 * 网络配置版本号。
 *
 * 手机本地的 baseUrl 会跨重启保留；换了网段/改了 LAN_CANDIDATES 后，
 * 旧值可能一直排在候选表第一位，让人误以为"改了代码还是连不上"。
 * 每次升级网络配置就把版本号加一，首次运行时丢弃旧 baseUrl，
 * 从当前 LAN_CANDIDATES 重新探测。
 */
const CONFIG_VERSION = '2026-12-13-phone-net-1'
let versionChecked = false

function ensureConfigVersion() {
  if (versionChecked) return
  versionChecked = true
  if (wx.getStorageSync('baseUrlVersion') !== CONFIG_VERSION) {
    wx.removeStorageSync('baseUrl')
    wx.setStorageSync('baseUrlVersion', CONFIG_VERSION)
  }
}

function isDevtools() {
  try {
    const info = wx.getDeviceInfo ? wx.getDeviceInfo() : wx.getSystemInfoSync()
    return !!info && info.platform === 'devtools'
  } catch (e) {
    // 取不到环境信息时按真机处理，至少不会把地址指到手机自己
    return false
  }
}

function defaultBaseUrl() {
  /*
   * 模拟器与真机都优先走局域网地址：
   * - 模拟器访问本机的 LAN IP 同样可达（项目已验证）；
   * - 真机一旦在"真机调试"里被报告成 platform=devtools，走 127.0.0.1 必然连到手机自己，
   *   这是手机端"一直连不上、换 IP 也没用"的常见原因。
   */
  return LAN_BASE_URL
}

function isStale(url) {
  return STALE_HOSTS.some((host) => String(url).indexOf(host) >= 0)
}

/**
 * 本次请求要依次尝试的地址：
 * 上次成功/手工设置的地址 → 配置里的局域网候选 → 模拟器的 127.0.0.1。
 *
 * 旧实现失败后只在 LAN_CANDIDATES 里往后找，且把失败地址写回 Storage；
 * 一旦手机里残留了旧网段地址（如 192.168.31.41），就会卡在它上面，
 * 永远试不到当前可用的 192.168.232.58。现在每次请求都从完整候选表重算。
 */
function getBaseUrlCandidates() {
  ensureConfigVersion()
  const list = []
  const push = (url) => {
    if (!url) return
    // 手工写入的 baseUrl 可能带尾斜杠，拼接后会出现 //auth/sms/send
    const clean = String(url).replace(/\/+$/, '')
    if (clean && list.indexOf(clean) < 0) list.push(clean)
  }
  const saved = wx.getStorageSync('baseUrl')
  if (saved && typeof saved === 'string') {
    if (isStale(saved)) wx.removeStorageSync('baseUrl')
    else push(saved)
  }
  LAN_CANDIDATES.forEach(push)
  if (isDevtools()) push(DEVTOOLS_BASE_URL)
  return list
}

function getBaseUrl() {
  const list = getBaseUrlCandidates()
  return list.length ? list[0] : DEVTOOLS_BASE_URL
}

/**
 * 兼容旧调用：返回 current 在候选表中的下一项，不写 Storage。
 * 由请求层在真正连通后调用 setBaseUrl 记录成功地址。
 */
function switchToNextBaseUrl(current) {
  const list = getBaseUrlCandidates()
  const index = list.indexOf(current)
  return index >= 0 ? (list[index + 1] || null) : (list[0] || null)
}

function setBaseUrl(url) {
  if (url) {
    wx.setStorageSync('baseUrl', String(url).replace(/\/+$/, ''))
  } else {
    wx.removeStorageSync('baseUrl')
  }
}

module.exports = {
  DEVTOOLS_BASE_URL,
  LAN_BASE_URL,
  LAN_CANDIDATES,
  // 兼容旧引用：语义仍是"真机默认地址"，但取值请优先用 getBaseUrl()
  DEFAULT_BASE_URL: LAN_BASE_URL,
  defaultBaseUrl,
  getBaseUrl,
  getBaseUrlCandidates,
  setBaseUrl,
  switchToNextBaseUrl,
  isDevtools
}
