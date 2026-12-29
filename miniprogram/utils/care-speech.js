const mode = require('./care-mode')
const focus = require('./speech-focus')

// 仅从随包的固定普通话提示中选取，不拼接用户输入、药名和个人资料。
const labels = ['today', 'manage', 'ask', 'family', 'news']
function sequence(ids, change) {
  let player, timer, localFile, closed = false
  function clear() {
    clearTimeout(timer)
    const old = player
    player = null
    if (old) {
      try { old.stop() } catch (_) {}
      try { old.destroy() } catch (_) {}
    }
    if (localFile) {
      try { wx.getFileSystemManager().unlinkSync(localFile) } catch (_) {}
      localFile = null
    }
  }
  function stop(reason) {
    if (closed) return
    closed = true
    clear()
    focus.release(stop)
    if (change) change('', false)
    if (reason === 'error') wx.showToast({ title: '语音播放失败，请检查设备声音', icon: 'none' })
  }
  function next(i) {
    if (closed) return
    clear()
    if (i === ids.length) return stop()
    if (change) change('', true)
    try {
      const audio = player = wx.createInnerAudioContext()
      const active = () => !closed && player === audio
      audio.onPlay(() => { if (active() && change) change(ids[i], true) })
      audio.onEnded(() => { if (active()) next(i + 1) })
      audio.onError(() => { if (active()) stop('error') })
      audio.onPause(() => { if (active()) stop() })
      audio.onStop(() => { if (active()) stop() })
      timer = setTimeout(() => { if (active()) stop('error') }, 10000)
      const bundled = '/assets/care/' + ids[i] + '.mp3'
      try {
        const fs = wx.getFileSystemManager()
        const path = wx.env.USER_DATA_PATH + '/care-' + ids[i] + '.mp3'
        fs.writeFileSync(path, fs.readFileSync(bundled))
        localFile = path
      } catch (_) { /* 兼容可直接播放包内资源的客户端 */ }
      audio.src = localFile || bundled
      if (!active()) return
      focus.rate(audio)
      audio.play()
    } catch (_) { stop('error') }
  }
  if (!focus.claim(stop)) return false
  next(0)
  return true
}

function modules(items, change) {
  const p = mode.current()
  if (!p.enabled || !p.read) return
  return sequence(items.map(x => x.id).filter(id => labels.includes(id)), change)
}
function preview() {
  if (mode.current().enabled) sequence(['sample'])
}
// 仅在当前页面收到成功回执后调用。无需等待播放才能继续其它业务操作。
function feedback(page, id) {
  const p = mode.current()
  if (!p.enabled || !p.read || !page.careVisible || !['saved', 'accepted'].includes(id)) return false
  return sequence([id])
}

module.exports = { modules, preview, feedback }
