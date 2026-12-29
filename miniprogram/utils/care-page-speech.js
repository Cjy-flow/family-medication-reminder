const mode = require('./care-mode')
const focus = require('./speech-focus')
const api = require('./api')

// 整页朗读同时支持随包固定提示音和按当前页面内容即时合成的语音。
// 文本只包含界面按钮、当前账号称呼和当前可见的用药提醒摘要，不读取其他账号数据。
function page(entries, change) {
  const p = mode.current()
  if (!p.enabled || !p.read) return false
  const items = (entries || []).filter(item => item && (item.asset || String(item.text || '').trim()))
  if (!items.length) return false

  let player
  let timer
  let localFile = ''
  let closed = false
  let failed = false
  let job = 0

  function removeFile(path) {
    if (!path) return
    try {
      const fs = wx.getFileSystemManager()
      if (fs.unlinkSync) fs.unlinkSync(path)
      else if (fs.unlink) fs.unlink({ filePath: path, fail: () => {} })
    } catch (_) {}
  }

  function clearCurrent() {
    clearTimeout(timer)
    timer = null
    const old = player
    player = null
    if (old) {
      try { old.stop() } catch (_) {}
      try { old.destroy() } catch (_) {}
    }
    removeFile(localFile)
    localFile = ''
  }

  function stop(reason) {
    if (closed) return
    closed = true
    job++
    clearCurrent()
    focus.release(stop)
    if (change) change('', false)
    if (reason === 'error') wx.showToast({ title: '语音播放失败，请检查设备声音', icon: 'none' })
  }

  function skipText(message, index) {
    if (closed) return
    clearCurrent()
    if (!failed) {
      failed = true
      if (wx.showToast) wx.showToast({ title: message || '部分内容语音暂不可用，已跳过', icon: 'none' })
    }
    next(index + 1)
  }

  function playFile(src, item, index) {
    try {
      const audio = player = wx.createInnerAudioContext()
      const active = () => !closed && player === audio
      const dynamic = !item.asset
      audio.onPlay(() => { if (active() && change) change(item.id || '', true) })
      audio.onEnded(() => { if (active()) next(index + 1) })
      audio.onError(() => {
        if (!active()) return
        if (dynamic) skipText('部分内容语音暂不可用，已跳过', index)
        else stop('error')
      })
      audio.onPause(() => { if (active()) stop() })
      audio.onStop(() => { if (active()) stop() })
      timer = setTimeout(() => {
        if (!active()) return
        if (dynamic) skipText('部分内容语音暂不可用，已跳过', index)
        else stop('error')
      }, dynamic ? 30000 : 10000)
      audio.src = src
      if (!active()) return
      focus.rate(audio)
      audio.play()
    } catch (_) { stop('error') }
  }

  function next(index) {
    if (closed) return
    clearCurrent()
    if (index >= items.length) return stop()
    const item = items[index]
    if (change) change('', true)

    if (item.asset) {
      const bundled = '/assets/care/' + item.asset + '.wav'
      let src = bundled
      try {
        const fs = wx.getFileSystemManager()
        const path = wx.env.USER_DATA_PATH + '/care-page-' + item.asset + '-' + Date.now() + '.wav'
        fs.writeFileSync(path, fs.readFileSync(bundled))
        localFile = path
        src = path
      } catch (_) { /* 兼容可直接播放包内资源的客户端 */ }
      playFile(src, item, index)
      return
    }

    const token = job
    const dynamicMessage = '部分内容语音暂不可用，已跳过'
    try {
      timer = setTimeout(() => {
        if (!closed && token === job) skipText(dynamicMessage, index)
      }, 25000)
      Promise.resolve(api.synthesizeAiReply(String(item.text).trim())).then(audio => {
        if (closed || token !== job) return
        clearTimeout(timer)
        timer = null
        if (!(audio instanceof ArrayBuffer) || audio.byteLength <= 44) throw new Error('语音文件无效')
        const path = wx.env.USER_DATA_PATH + '/care-page-' + Date.now() + '-' + Math.random().toString(36).slice(2) + '.wav'
        wx.getFileSystemManager().writeFile({
          filePath: path,
          data: audio,
          success: () => {
            if (closed || token !== job) {
              removeFile(path)
              return
            }
            localFile = path
            playFile(path, item, index)
          },
          fail: () => {
            if (!closed && token === job) skipText(dynamicMessage, index)
          }
        })
      }).catch(() => {
        if (!closed && token === job) skipText(dynamicMessage, index)
      })
    } catch (_) { skipText(dynamicMessage, index) }
  }

  if (!focus.claim(stop)) return false
  next(0)
  return true
}

module.exports = { page }