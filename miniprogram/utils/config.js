/**
 * 后端地址。
 *
 * 开发者工具（platform === 'devtools'）固定走 127.0.0.1：模拟器与后端在同一台电脑上，
 * 不受 Wi-Fi 重连、DHCP 换 IP 影响。
 * 真机走电脑的局域网 IP：手机上的 127.0.0.1 指向手机自己，必须用电脑地址。
 * 换网络后电脑 IP 变了，只改 LAN_BASE_URL 一处；也可以在运行时覆盖：
 *   wx.setStorageSync('baseUrl', 'http://192.168.x.x:8080/api/v1')
 */
const DEVTOOLS_BASE_URL = 'http://127.0.0.1:8080/api/v1'
const LAN_BASE_URL = 'http://192.168.138.58:8080/api/v1'

/**
 * 已经失效的旧地址。用户 Storage 里可能还存着上一次手动设置的 baseUrl，
 * 读到这些主机就丢弃，避免改完代码仍连旧网络。
 */
const STALE_HOSTS = ['192.168.3.54', '192.168.179.58']

function defaultBaseUrl() {
  try {
    const info = wx.getDeviceInfo ? wx.getDeviceInfo() : wx.getSystemInfoSync()
    if (info && info.platform === 'devtools') return DEVTOOLS_BASE_URL
  } catch (e) {
    // 取不到环境信息时按真机处理，至少不会把地址指到手机自己
  }
  return LAN_BASE_URL
}

function getBaseUrl() {
  const saved = wx.getStorageSync('baseUrl')
  if (saved) {
    const stale = STALE_HOSTS.some((host) => String(saved).indexOf(host) >= 0)
    if (!stale) return saved
    wx.removeStorageSync('baseUrl')
  }
  return defaultBaseUrl()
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
  // 兼容旧引用：语义仍是"真机默认地址"，但取值请优先用 getBaseUrl()
  DEFAULT_BASE_URL: LAN_BASE_URL,
  defaultBaseUrl,
  getBaseUrl,
  setBaseUrl
}
