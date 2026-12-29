// 用同一把播放权协调 WAV、MP3、固定提示和录音。失去播放权时由原播放器撤销自己的异步任务。
let active
let recording = false
let serial = 0
function stop() {
  serial++
  const previous = active
  active = null
  if (previous) previous()
}
function claim(cancel) {
  if (recording) return false
  if (active !== cancel) {
    stop()
    active = cancel
  }
  return true
}
function release(cancel) {
  if (active === cancel) active = null
}
function microphone(value) {
  recording = value
  if (value) stop()
}
function reset() { recording = false; stop() }
// InnerAudioContext.playbackRate 自 2.11.0 提供。逐个音源赋值并读回，避免只改偏好文案。
function rate(player) {
  const prefs = require('./care-mode').current()
  const value = prefs.enabled ? prefs.rate : 1
  try {
    if ('playbackRate' in player) {
      player.playbackRate = value
      if (Math.abs(player.playbackRate - value) < 0.01) return true
    }
  } catch (_) {}
  if (value !== 1) {
    try { player.playbackRate = 1 } catch (_) {}
    wx.showToast({ title: '当前设备不支持调速，将使用正常语速', icon: 'none' })
  }
  return value === 1
}
module.exports = { rate, stop, claim, release, microphone, reset, version: () => serial }
