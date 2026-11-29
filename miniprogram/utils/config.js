/**
 * 后端地址。
 *
 * 默认值用电脑的局域网 IP，这样开发者工具和真机（同一 Wi-Fi）都能连上；
 * 手机端不能用 127.0.0.1——那指向手机自己。
 * 换网络后 IP 变了，改这里，或在小程序里写入 Storage 的 baseUrl 覆盖：
 *   wx.setStorageSync('baseUrl', 'http://192.168.x.x:8080/api/v1')
 * 只在电脑本地调试时可改回 http://127.0.0.1:8080/api/v1。
 */
const DEFAULT_BASE_URL = 'http://192.168.3.54:8080/api/v1'

function getBaseUrl() {
  return wx.getStorageSync('baseUrl') || DEFAULT_BASE_URL
}

function setBaseUrl(url) {
  if (url) {
    wx.setStorageSync('baseUrl', String(url).replace(/\/+$/, ''))
  } else {
    wx.removeStorageSync('baseUrl')
  }
}

module.exports = { DEFAULT_BASE_URL, getBaseUrl, setBaseUrl }
