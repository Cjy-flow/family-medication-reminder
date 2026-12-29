const focus = require('../../utils/speech-focus')
const { getBaseUrl } = require('../../utils/config')
const TIMEOUT = 32000
const GESTURE_DELAY = 1800
const MAX_SPEECH = 4500
const MP3 = /^\/ai\/reply-speech\/[a-f0-9-]{36}\.mp3$/

function discard(filePath) {
  if (filePath) try { wx.getFileSystemManager().unlink({ filePath, fail() {} }) } catch (_) {}
}

function player(update) {
  let audio, current, timer
  const queue = []
  function init() {
    if (audio) return
    audio = wx.createInnerAudioContext()
    audio.obeyMuteSwitch = false
    audio.onPlay(() => {
      if (!current || !current.file) return
      clearTimeout(timer)
      update('playing')
    })
    audio.onEnded(() => { if (current && current.file) next() })
    audio.onError(error => {
      if (!current || !current.file) return
      clearTimeout(timer)
      // 部分 iOS 环境会主动拒绝首次非手势播放，允许在同一个音源上重试一次。
      if (!current.attempted && /gesture|not.allowed|autoplay|permission/i.test(error && error.errMsg || '')) {
        current.attempted = true
        update('ready')
      } else next(true)
    })
  }
  function clear() {
    const old = current
    current = null
    clearTimeout(timer)
    if (!old) return
    if (old.task) old.task.abort()
    if (old.file) {
      try { audio.stop() } catch (_) {}
      discard(old.file)
    }
  }
  function play() {
    if (!current || !current.file) return
    clearTimeout(timer)
    update('starting')
    // iOS 若未给自动播放手势，保留音源，让用户直接点击播放。
    const job = current
    timer = setTimeout(() => { if (job === current) update('ready') }, GESTURE_DELAY)
    try { audio.play() } catch (_) { clearTimeout(timer); update('ready') }
  }
  function next(failed = false) {
    clear()
    update('idle', failed ? '播报失败，请检查语音服务或网络' : '')
    if (!queue.length) return focus.release(stop)
    const session = getApp().getSession()
    if (!session) { queue.length = 0; focus.release(stop); return }
    const job = current = { text: queue.shift() }
    const base = getBaseUrl()
    const header = { Authorization: 'Bearer ' + session.token }
    const valid = () => job === current && session === getApp().getSession()
    const fail = () => { if (job === current) next(true) }
    update('loading')
    try {
      init()
      job.task = wx.request({
        url: base + '/ai/reply-speech/mp3', method: 'POST', header, timeout: TIMEOUT,
        data: { text: job.text }, fail,
        success(res) {
          if (!valid() || res.statusCode !== 200 || !res.data || !MP3.test(res.data.url)) return fail()
          // 只下载同一后端的短时、鉴权 MP3，临时文件在停止或播放结束后清除。
          try {
            job.task = wx.downloadFile({
              url: base + res.data.url, header, timeout: TIMEOUT, fail,
              success(file) {
                job.task = null
                if (!valid() || file.statusCode !== 200 || !file.tempFilePath) {
                  discard(file.tempFilePath)
                  return fail()
                }
                job.file = file.tempFilePath
                try { audio.src = job.file; focus.rate(audio); play() } catch (_) { fail() }
              }
            })
          } catch (_) { fail() }
        }
      })
    } catch (_) { fail() }
  }
  function stop() {
    focus.release(stop)
    queue.length = 0
    clear()
    update('idle')
  }
  return {
    add(text) {
      if (!text || !focus.claim(stop)) return
      while (text) {
        let end = MAX_SPEECH
        if (text.length > end && /[\uD800-\uDBFF]/.test(text[end - 1])) end--
        queue.push(text.slice(0, end))
        text = text.slice(end)
      }
      if (!current && queue.length) next()
    },
    pause() {
      if (!current || !current.file) return
      clearTimeout(timer)
      audio.pause()
      update('paused')
    },
    play, stop,
    destroy() {
      stop()
      if (audio) audio.destroy()
      audio = null
    }
  }
}
module.exports = { player }
