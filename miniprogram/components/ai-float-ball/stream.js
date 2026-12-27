const { getBaseUrl } = require('../../utils/config')
const TIMEOUT = 65000
const MAX_BUFFER = 128 * 1024
const failure = code => Object.assign(new Error(code), { code })

// 2.20 的 JSCore 不一定提供 TextDecoder。跨包保留未完成的 UTF-8 序列，截断或非法编码按失败处理。
function decoder() {
  let need = 0, point = 0, minimum = 0
  return (chunk, final) => {
    let out = ''
    for (const b of new Uint8Array(chunk || 0)) {
      if (!need) {
        if (b < 128) { out += String.fromCharCode(b); continue }
        if (b < 194 || b > 244) throw failure('BAD_UTF8')
        need = b < 224 ? 1 : b < 240 ? 2 : 3
        minimum = [0, 128, 2048, 65536][need]
        point = b & (63 >> need)
      } else {
        if ((b & 192) !== 128) throw failure('BAD_UTF8')
        point = point * 64 + (b & 63)
        if (!--need) {
          if (point < minimum || point > 0x10ffff || (point >= 0xd800 && point <= 0xdfff)) throw failure('BAD_UTF8')
          out += String.fromCodePoint(point)
        }
      }
    }
    if (final && need) throw failure('TRUNCATED')
    return out
  }
}

function parser(delta) {
  const decode = decoder()
  let line = '', event = '', data = [], done, skipLF = false, size = 0
  function consume() {
    if (line === '') {
      if (data.length) {
        if (done) throw failure('UNEXPECTED_EVENT')
        const body = JSON.parse(data.join('\n'))
        if (event === 'error') throw failure(body.code || 'AI_ERROR')
        if (event === 'delta' && typeof body.content === 'string') delta(body.content)
        else if (event === 'done') done = body
        else throw failure('BAD_EVENT')
      }
      event = ''
      data = []
    } else if (line.startsWith('event:')) event = line.slice(6).trim()
    else if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, ''))
    line = ''
  }
  return (chunk, final = false) => {
    const part = typeof chunk === 'string' ? chunk : decode(chunk, final)
    size += part.length
    if (size > MAX_BUFFER) throw failure('TOO_LONG')
    for (const char of part) {
      if (skipLF && char === '\n') { skipLF = false; continue }
      skipLF = char === '\r'
      if (skipLF || char === '\n') consume()
      else line += char
    }
    if (final && (!done || line || data.length || event)) throw failure('TRUNCATED')
    return done
  }
}

function stream(data, consult, delta, finish, fail) {
  const session = getApp().getSession()
  if (!session) throw failure('UNAUTHORIZED')
  const parse = parser(delta)
  let task, stopped = false, chunks = false, status = 0
  const end = (abort = false) => {
    if (stopped) return
    stopped = true
    if (!task) return
    if (task.offChunkReceived) task.offChunkReceived(receive)
    if (task.offHeadersReceived) task.offHeadersReceived(headers)
    if (abort) task.abort()
  }
  const reject = err => {
    if (stopped) return
    end(true)
    fail(err)
  }
  const headers = res => { status = res.statusCode }
  const receive = res => {
    if (stopped || status >= 400) return
    chunks = true
    try { parse(res.data) } catch (err) { reject(err) }
  }
  task = wx.request({
    url: getBaseUrl() + (consult ? '/ai/ask/stream' : '/ai/ask/page/stream'),
    method: 'POST', data, enableChunked: true, responseType: 'arraybuffer', timeout: TIMEOUT,
    header: { Authorization: 'Bearer ' + session.token, 'Content-Type': 'application/json', Accept: 'text/event-stream, application/json' },
    success(res) {
      if (stopped) return
      if (res.statusCode !== 200) return reject(failure(res.statusCode === 403 ? 'NOT_AUTHORIZED' :
        res.statusCode === 401 ? 'UNAUTHORIZED' : 'HTTP_ERROR'))
      if (getApp().getSession() !== session) return reject(failure('UNAUTHORIZED'))
      try {
        // 旧版基础库可能只在 success 返回完整响应体，不再发起第二次请求。
        const result = parse(chunks ? null : res.data, true)
        end()
        finish(result)
      } catch (err) { reject(err) }
    },
    fail: reject
  })
  if (task.onHeadersReceived) task.onHeadersReceived(headers)
  if (task.onChunkReceived) task.onChunkReceived(receive)
  return () => end(true)
}

module.exports = { stream, parser }
