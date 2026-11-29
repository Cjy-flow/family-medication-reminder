/**
 * RecorderManager 是小程序里的全局单例，onStop / onError 只保留最后一次注册的回调。
 *
 * 以前 AI 页和计划录入页各写一份 setupRecorder()，两个视图同时存在时（现在计划录入
 * 助手是 AI 页内的一个模式，不再跳新页面）后注册的那个会把前一个的回调顶掉，表现
 * 就是「录音结束没反应」。
 *
 * 这里集中托管：谁在录音谁注册，事件只发给最后一个注册者（也就是当前可见的视图），
 * 视图卸载时注销，控制权自动回到页面本身。
 */

let manager = null
let bound = false
const listeners = []

function dispatch(name, payload) {
  const target = listeners[listeners.length - 1]
  if (!target) return
  const handler = target[name]
  if (typeof handler === 'function') handler(payload)
}

function ensure() {
  if (!wx.getRecorderManager) return null
  if (!manager) manager = wx.getRecorderManager()
  if (!manager || bound) return manager
  bound = true
  if (manager.onStart) manager.onStart(() => dispatch('onStart'))
  manager.onStop((res) => dispatch('onStop', res))
  manager.onError((err) => dispatch('onError', err))
  return manager
}

/**
 * 注册一组录音回调，返回注销函数。
 * handlers: { onStart, onStop, onError }
 */
function acquire(handlers) {
  const token = handlers || {}
  listeners.push(token)
  return function release() {
    const index = listeners.indexOf(token)
    if (index >= 0) listeners.splice(index, 1)
  }
}

module.exports = {
  get: ensure,
  acquire
}
