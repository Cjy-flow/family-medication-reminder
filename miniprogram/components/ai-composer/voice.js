const audio = require('../../utils/audio')
const api = require('../../utils/api')
const recorderHub = require('../../utils/recorder')

const MIN_HOLD = 600
const RECORD_LIMIT = 60000
const TRANSCRIBE_TIMEOUT = 95000
const RECOGNITION_TIMEOUT = 8000
const ERROR = '识别失败，请重试'
const SHORT = '说话时间太短'
const NO_PRIVACY = '麦克风未授权，请允许后重试或直接打字'

// RecorderManager 是小程序级单例。仅在按下时取得租约，停止通知到达前不交给其他页面。
// 不走第三方插件：录音走 utils/audio.js（PCM→WAV），转写走后端 /ai/transcriptions，
// 与智能问答页、计划录入助手同一套链路，也不需要小程序后台审批插件。
let recorder, owner

function permissionMessage(err) {
  const raw = String((err && (err.errMsg || err.message)) || '')
  if (/auth|deny|denied|permission|未授权|麦克风/i.test(raw)) return NO_PRIVACY
  return ''
}

function begin(state, done, wantsCancel) {
  if (owner) { state('', '正在结束上次录音，请稍后重试'); return null }
  const focus = require('../../utils/speech-focus')
  focus.microphone(true)
  const job = owner = {}
  const active = () => owner === job && !job.cancelled
  let releaseRecorder = null

  function cleanup() {
    focus.microphone(false)
    clearTimeout(job.timer)
    if (releaseRecorder) { releaseRecorder(); releaseRecorder = null }
  }

  function finish(result, message) {
    if (owner !== job) return
    owner = null
    cleanup()
    if (job.cancelled) return
    state('', message || '')
    if (result) done(result)
  }

  function watchdog(delay, run) {
    clearTimeout(job.timer)
    job.timer = setTimeout(() => { if (owner === job) run() }, delay)
  }

  function transcribe(filePath) {
    audio.toWav(filePath).then(async (result) => {
      if (owner !== job || job.cancelled) return
      // EBML(webm)：开发者工具基于 Chromium，format:'PCM' 会被忽略，后端只收 WAV
      if (result.kind === 'webm') { finish('', '开发者工具不支持录音，请用手机预览'); return }
      const allowed = await require('../../utils/media-approval')('voice')
      if (!active()) return
      if (!allowed) return finish('')
      api.transcribeAudio(result.path).then((res) => {
        if (owner !== job || job.cancelled) return
        const text = String((res && res.text) || '').trim()
        if (!text) { finish('', '没有听清，请再说一次'); return }
        if (text.length > 500) { finish('', '识别文字超过 500 字，请分段提问'); return }
        finish(text)
      }).catch(() => { if (owner === job) finish('', ERROR) })
    }).catch(() => { if (owner === job) finish('', ERROR) })
  }

  function handleStop(res) {
    if (owner !== job) return
    if (job.cancelled) { cleanup(); if (owner === job) owner = null; return }
    // 同一次录音的重复停止通知只认第一条（转写是异步的，owner 要等结果回来才释放）
    if (job.stopped) return
    job.stopped = true
    if (!job.released && wantsCancel && wantsCancel()) return finish('')
    // 达到 60 秒时 RecorderManager 自动停止，也只转写到输入框。
    if (!job.released) job.eligible = job.started && (res && res.duration >= RECORD_LIMIT - 500 || Date.now() - job.startedAt >= RECORD_LIMIT - 500)
    if (!job.eligible) { finish('', SHORT); return }
    if (!res || !res.tempFilePath) { finish('', '没有录到声音，请重试'); return }
    if (res.duration && res.duration < MIN_HOLD) { finish('', SHORT); return }
    if (res.fileSize && res.fileSize > 8 * 1024 * 1024) { finish('', '录音太大，请缩短到 60 秒以内'); return }
    state('waiting', '')
    cleanup()
    watchdog(TRANSCRIBE_TIMEOUT, () => finish('', ERROR))
    transcribe(res.tempFilePath)
  }

  function release(cancel) {
    if (!active()) return
    if (cancel) {
      job.cancelled = true
      clearTimeout(job.timer)
      state('', '')
      // 等待释放的只有全局录音租约，不保留页面实例。
      state = done = () => {}
      wantsCancel = null
      if (!job.requested || job.stopped) return finish('')
      try { if (!job.released) recorder.stop() } catch (_) {}
      if (owner !== job) return
      // 若 onStop 丢失，到期后自动归还租约，避免后续永远无法说话
      job.timer = setTimeout(() => {
        if (owner !== job) return
        cleanup()
        owner = null
      }, RECOGNITION_TIMEOUT)
      return
    }
    if (job.released) return
    job.released = true
    job.eligible = !!(job.started && job.startedAt != null && Date.now() - job.startedAt >= MIN_HOLD)
    if (!job.requested) { finish(''); return }
    state('waiting', '')
    watchdog(RECORD_LIMIT + RECOGNITION_TIMEOUT, () => finish('', ERROR))
    if (job.started) {
      try { recorder.stop() } catch (_) { finish('', ERROR) }
    }
    // 还没收到 onStart：等 onStart 看到 job.released 后立刻 stop，再走 onStop
  }

  state('asking', '')
  audio.ensureRecordReady().then(() => {
    if (!active() || job.released) return
    recorder = recorderHub.get()
    if (!recorder) { finish('', '当前环境不支持录音'); return }
    releaseRecorder = recorderHub.acquire({
      onStart: () => {
        if (owner !== job) return
        if (!active() || job.released) { try { recorder.stop() } catch (_) {}; return }
        job.started = true
        job.startedAt = Date.now()
        state('listening', '')
        watchdog(RECORD_LIMIT + RECOGNITION_TIMEOUT, () => {
          try { recorder.stop() } catch (_) {}
          finish('', ERROR)
        })
      },
      onStop: (res) => {
        if (owner !== job) return
        handleStop(res)
      },
      onError: (err) => {
        if (owner !== job) return
        if (job.cancelled) return finish('')
        finish('', permissionMessage(err) || ERROR)
      }
    })
    watchdog(RECOGNITION_TIMEOUT, () => finish('', ERROR))
    job.requested = true
    try {
      recorder.start(audio.recordOptions(RECORD_LIMIT))
    } catch (err) {
      finish('', permissionMessage(err) || ERROR)
    }
  }).catch((err) => {
    if (owner !== job) return
    if (job.cancelled) return
    finish('', permissionMessage(err) || NO_PRIVACY)
  })

  return release
}

module.exports = { begin }
