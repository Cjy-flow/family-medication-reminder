/** 稳定标识仅供演示后端派生模拟微信身份。真实微信身份由 wx.login 的 code 决定。 */
function deviceId() {
  let id = wx.getStorageSync('deviceId')
  if (!id) {
    id = 'mp-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10)
    wx.setStorageSync('deviceId', id)
  }
  return id
}

module.exports = { deviceId }
