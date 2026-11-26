const errors = {
  'not-allowed': '麦克风权限未开启，请允许访问后重新按住说话',
  'service-not-allowed': '浏览器语音服务不可用，请切换浏览器或使用键盘输入',
  'audio-capture': '未检测到可用麦克风，请检查设备连接',
  network: '语音识别网络连接失败，请检查网络后重试',
  'no-speech': '没有听清，请靠近麦克风重新说一次',
  'language-not-supported': '当前语音服务不支持中文，请使用键盘输入'
}

/** A hold-to-talk session. Only final results from an explicitly released session are returned. */
export function createSpeechInput({ Recognition, onState = () => {}, onResult = () => {}, onError = () => {},
  setTimer = setTimeout, clearTimer = clearTimeout }) {
  let current = null, version = 0, limitTimer = null, finishTimer = null
  const state = (phase, text = '') => onState({ phase, text })
  const clearTimers = () => { clearTimer(limitTimer); clearTimer(finishTimer); limitTimer = finishTimer = null }
  const detach = rec => { rec.onstart = rec.onresult = rec.onerror = rec.onend = null }
  const cancel = () => {
    const session = current
    current = null; version++; clearTimers()
    if (session) { detach(session.rec); try { session.rec.abort() } catch { /* already ended */ } }
    state('idle')
  }
  const fail = message => { cancel(); onError(message) }
  const complete = session => {
    if (current !== session) return
    const text = session.finalText.trim()
    current = null; version++; clearTimers(); detach(session.rec); state('idle')
    if (text) onResult(text)
    else onError('没有识别到完整语音，请重新按住说话')
  }
  const finish = () => {
    const session = current
    if (!session || session.released) return
    if (!session.started) { fail('语音尚未开始，请完成麦克风授权后重新按住说话'); return }
    session.released = true; clearTimer(limitTimer)
    state('processing', session.finalText + session.interimText)
    if (session.ended) { complete(session); return }
    finishTimer = setTimer(() => { if (current === session) fail('语音识别超时，请检查网络后重试') }, 8000)
    try { session.rec.stop() } catch { fail('暂时无法完成语音识别，请重新尝试') }
  }
  const start = () => {
    if (current) return false
    if (!Recognition) { onError('当前浏览器不支持语音识别，请使用系统键盘的语音输入或更换浏览器'); return false }
    let rec
    try { rec = new Recognition() } catch { onError('无法启动浏览器语音服务，请使用键盘输入'); return false }
    const id = ++version
    const session = { rec, started:false, released:false, ended:false, finalText:'', interimText:'' }
    current = session
    const valid = () => current === session && version === id
    rec.lang = 'zh-CN'; rec.continuous = true; rec.interimResults = true; rec.maxAlternatives = 1
    rec.onstart = () => { if (valid()) { session.started = true; state('listening') } }
    rec.onresult = event => {
      if (!valid()) return
      let finalText = '', interimText = ''
      for (let i=0; i<event.results.length; i++) {
        const result = event.results[i], text = result[0]?.transcript || ''
        if (result.isFinal) finalText += text
        else interimText += text
      }
      session.finalText = finalText.slice(0, 2000); session.interimText = interimText.slice(0, 2000)
      state(session.released ? 'processing' : session.ended ? 'ready' : 'listening', (finalText + interimText).slice(0, 2000))
    }
    rec.onerror = event => {
      if (!valid()) return
      fail(errors[event.error] || '语音识别失败，请重新尝试或使用键盘输入')
    }
    rec.onend = () => {
      if (!valid()) return
      session.ended = true
      if (session.released) complete(session)
      else state('ready', session.finalText + session.interimText)
    }
    state('starting')
    // Also bounds permission prompts that never produce a start/error event.
    limitTimer = setTimer(() => {
      if (!valid()) return
      if (!session.started) fail('麦克风未能启动，请检查浏览器权限后重试')
      else finish()
    }, 60000)
    try { rec.start(); return true } catch { fail('无法启动语音识别，请检查麦克风权限后重试'); return false }
  }
  return { start, finish, cancel }
}
