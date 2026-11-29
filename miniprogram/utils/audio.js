/**
 * 小程序录音的公共逻辑：授权预检、PCM→WAV 封装、错误翻译。
 *
 * 背景：RecorderManager 文档写了 format:'wav'，但多数 Android 机型会静默降级成
 * webm 或直接 start 失败；开发者工具基于 Chromium 同理只能录出 webm。
 * 所以这里统一录裸 PCM（16 kHz / 单声道 / 16 bit），再由前端补 44 字节 WAV 头，
 * 后端拿到的仍是标准 WAV，DeepSeek ASR 可以直接吃。
 */

const SAMPLE_RATE = 16000
const CHANNELS = 1
const BIT_DEPTH = 16

/** 录音参数只用文档里最基础的一组：audioMode 需要 3.17.3+，老基础库会整段 start 失败 */
function recordOptions(durationMs) {
  return {
    duration: durationMs || 60000,
    sampleRate: SAMPLE_RATE,
    numberOfChannels: CHANNELS,
    encodeBitRate: 48000,
    format: 'PCM',
    audioSource: 'auto'
  }
}

function pcmToWav(pcm, sampleRate, channels, bitDepth) {
  const blockAlign = channels * bitDepth / 8
  const header = new ArrayBuffer(44)
  const view = new DataView(header)
  const ascii = (offset, text) => {
    for (let i = 0; i < text.length; i += 1) view.setUint8(offset + i, text.charCodeAt(i))
  }
  ascii(0, 'RIFF')
  view.setUint32(4, 36 + pcm.byteLength, true)
  ascii(8, 'WAVE')
  ascii(12, 'fmt ')
  view.setUint32(16, 16, true)
  view.setUint16(20, 1, true)
  view.setUint16(22, channels, true)
  view.setUint32(24, sampleRate, true)
  view.setUint32(28, sampleRate * blockAlign, true)
  view.setUint16(32, blockAlign, true)
  view.setUint16(34, bitDepth, true)
  ascii(36, 'data')
  view.setUint32(40, pcm.byteLength, true)

  const out = new Uint8Array(44 + pcm.byteLength)
  out.set(new Uint8Array(header), 0)
  out.set(new Uint8Array(pcm), 44)
  return out.buffer
}

function magicOf(buffer) {
  if (!buffer || buffer.byteLength < 4) return ''
  const head = new Uint8Array(buffer, 0, 4)
  return [head[0], head[1], head[2], head[3]].map((n) => n.toString(16).padStart(2, '0')).join('')
}

/**
 * 把录音临时文件转成可直接上传的 WAV。
 * resolve({ path, kind })：kind 为 'wav' | 'webm' | 'raw'
 * 'webm' 说明当前环境（开发者工具）不支持 PCM 录音，需要换真机。
 */
function toWav(filePath) {
  return new Promise((resolve) => {
    const fs = wx.getFileSystemManager()
    const fallback = () => resolve({ path: filePath, kind: 'raw' })

    fs.readFile({
      filePath,
      success: (r) => {
        const magic = magicOf(r.data)
        if (magic === '52494646') {
          resolve({ path: filePath, kind: 'wav' })
          return
        }
        if (magic === '1a45dfa3') {
          resolve({ path: filePath, kind: 'webm' })
          return
        }
        let wav
        try {
          wav = pcmToWav(r.data, SAMPLE_RATE, CHANNELS, BIT_DEPTH)
        } catch (e) {
          fallback()
          return
        }
        const target = wx.env.USER_DATA_PATH + '/voice-' + Date.now() + '-' + Math.floor(Math.random() * 1000) + '.wav'
        fs.writeFile({
          filePath: target,
          data: wav,
          success: () => resolve({ path: target, kind: 'wav' }),
          fail: fallback
        })
      },
      fail: fallback
    })
  })
}

/** 录音属于隐私接口：未同意《隐私保护指引》时，任何录音调用都会直接失败 */
function ensurePrivacy() {
  return new Promise((resolve, reject) => {
    if (!wx.getPrivacySetting) {
      resolve()
      return
    }
    wx.getPrivacySetting({
      success: (res) => {
        if (!res || !res.needAuthorization) {
          resolve()
          return
        }
        if (!wx.requirePrivacyAuthorize) {
          reject(new Error('privacy-needed'))
          return
        }
        wx.requirePrivacyAuthorize({
          success: () => resolve(),
          fail: () => {
            wx.showModal({
              title: '需要同意隐私保护指引',
              content: '语音输入属于隐私接口，需要先同意《用户隐私保护指引》才能使用。同意后才能把语音转成文字。',
              showCancel: false,
              confirmText: '知道了'
            })
            reject(new Error('privacy-declined'))
          }
        })
      },
      fail: () => resolve()
    })
  })
}

/** scope.record：没问过就主动申请，拒过就引导去设置 */
function ensureScope() {
  return new Promise((resolve, reject) => {
    wx.getSetting({
      success: (res) => {
        const state = res.authSetting && res.authSetting['scope.record']
        if (state === true) {
          resolve()
          return
        }
        if (state === false) {
          promptSetting()
          reject(new Error('record-denied'))
          return
        }
        wx.authorize({
          scope: 'scope.record',
          success: () => resolve(),
          fail: () => {
            promptSetting()
            reject(new Error('record-denied'))
          }
        })
      },
      // 拿不到授权状态就交给录音接口自己判断，不挡住用户
      fail: () => resolve()
    })
  })
}

function promptSetting() {
  wx.showModal({
    title: '需要麦克风权限',
    content: '语音输入要使用麦克风。录音只用于本次转写，不会保存，也不会用于其他用途。',
    confirmText: '去设置',
    success: (res) => {
      if (res.confirm) wx.openSetting({})
    }
  })
}

function ensureRecordReady() {
  return ensurePrivacy().then(ensureScope)
}

/**
 * 把底层 errMsg 翻成可展示的提示。
 * 返回 { type, title, content }，type 为 modal 时用 showModal，否则用 showToast。
 */
function describeError(err) {
  const raw = (err && (err.errMsg || err.message)) || ''
  const lower = String(raw).toLowerCase()

  if (/banned/.test(lower)) {
    return {
      type: 'modal',
      title: '录音能力未开通',
      content: '小程序后台的《用户隐私保护指引》还没有声明麦克风。请到公众平台「设置 → 服务内容声明 → 用户隐私保护指引」补充“麦克风”用途，重新提交后再生效。'
    }
  }
  if (/privacy/.test(lower)) {
    return {
      type: 'modal',
      title: '需要同意隐私保护指引',
      content: '语音输入属于隐私接口，需要先同意《用户隐私保护指引》。如果刚才取消了，请重新点一次并选择同意。'
    }
  }
  if (/recording|paused/.test(lower)) {
    return { type: 'toast', title: '上一次录音还没结束，请稍候' }
  }
  if (/auth|deny|denied|permission/.test(lower)) {
    return { type: 'setting', title: '需要麦克风权限' }
  }
  const short = String(raw)
    .replace(/^operateRecorder:fail:?/i, '')
    .replace(/^startRecord:fail:?/i, '')
    .trim()
  return { type: 'toast', title: '录音失败：' + (short || '未知错误').slice(0, 24) }
}

function showError(err) {
  const info = describeError(err)
  if (info.type === 'modal') {
    wx.showModal({ title: info.title, content: info.content, showCancel: false })
    return
  }
  if (info.type === 'setting') {
    promptSetting()
    return
  }
  console.error('[record]', (err && (err.errMsg || err.message)) || err)
  wx.showToast({ title: info.title, icon: 'none', duration: 3000 })
}

module.exports = {
  SAMPLE_RATE,
  recordOptions,
  pcmToWav,
  magicOf,
  toWav,
  ensureRecordReady,
  describeError,
  showError,
  promptSetting
}
