const focus = require('./speech-focus')
const api = require('./api')

function createReplySpeech(onChange, onError) {
  let generation = 0
  let context
  let filePath
  const unlink = path => {
    if (path) wx.getFileSystemManager().unlink({ filePath: path, fail: () => {} })
  }
  function stop() {
    focus.release(stop)
    generation++
    if (context) {
      context.stop()
      context.destroy()
      context = null
    }
    unlink(filePath)
    filePath = ''
    onChange('')
  }
  async function play(id, text) {
    stop()
    if (!focus.claim(stop)) return
    const current = generation
    onChange(id)
    const characters = Array.from(String(text || '').trim())
    const paragraphs = []
    for (let offset = 0; offset < characters.length; offset += 450) {
      paragraphs.push(characters.slice(offset, offset + 450).join(''))
    }

    async function playPart(index) {
      if (generation !== current) return
      try {
        const audio = await api.synthesizeAiReply(paragraphs[index])
        if (generation !== current) return
        if (!(audio instanceof ArrayBuffer) || audio.byteLength <= 44) throw new Error('语音文件无效')
        const path = wx.env.USER_DATA_PATH + '/reply-' + Date.now() + '-' + Math.random().toString(36).slice(2) + '.wav'
        await new Promise((resolve, reject) => wx.getFileSystemManager().writeFile({
          filePath: path, data: audio, success: resolve, fail: reject
        }))
        if (generation !== current) {
          unlink(path)
          return
        }
        filePath = path
        const player = wx.createInnerAudioContext()
        context = player
        player.onEnded(() => {
          if (generation !== current || context !== player) return
          if (index + 1 === paragraphs.length) {
            stop()
            return
          }
          context = null
          player.destroy()
          unlink(filePath)
          filePath = ''
          playPart(index + 1)
        })
        player.onError(() => {
          if (generation !== current || context !== player) return
          stop()
          onError('语音播放失败，请重试')
        })
        player.src = path
        focus.rate(player)
        player.play()
      } catch (error) {
        if (generation !== current) return
        stop()
        onError('本地语音服务暂不可用，请稍后重试')
      }
    }

    if (paragraphs.length) await playPart(0)
    else stop()
  }
  return { play, stop }
}

module.exports = { createReplySpeech }
