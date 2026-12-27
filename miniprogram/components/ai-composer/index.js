const api = require('../../utils/api')
const media = require('../../utils/ai-media')
const voice = require('./voice')
const MAX_CHARS = 500
const MAX_PHOTO = 6 * 1024 * 1024
const CANCEL_DISTANCE = 60
const tip = title => wx.showToast({ title, icon: 'none' })

Component({
  properties: {
    question: String, uploading: Boolean, attachment: Object, voiceMode: Boolean, sending: Boolean,
    floating: Boolean, compact: Boolean, reserveOrb: Boolean
  },
  data: { moreOpen: false, recording: false, recordCancel: false, recordSeconds: 0, transcribing: false },
  lifetimes: {
    attached() { this.live = true },
    detached() { this.live = false; this.reset() }
  },
  pageLifetimes: {
    hide() {
      this.cancelRecord()
      this.closeMore()
    }
  },
  methods: {
    noop() {},
    reset() {
      this.cancelRecord()
      if (this.photo) {
        this.photo = null
        if (this.live) this.triggerEvent('draft', { uploading: false })
      }
      if (this.live) this.closeMore()
    },
    onInput(e) {
      this.triggerEvent('draft', { question: e.detail.value })
    },
    keyboardChange(e) { this.triggerEvent('keyboardchange', { height: e.detail.height }) },
    busy() { return !!(this.data.sending || this.data.recording || this.data.transcribing || this.photo) },
    submit(e) {
      if (this.busy()) return
      const value = e && e.detail && e.detail.value
      const text = (typeof value === 'string' ? value : this.data.question).trim()
      if (!text && !this.data.attachment) return tip('先说说你想查什么')
      if (text.length > MAX_CHARS) return tip('问题长度不能超过 500 字')
      this.triggerEvent('submit', { text })
    },
    toggleVoice() {
      if (this.busy()) return
      this.closeMore()
      if (wx.hideKeyboard) wx.hideKeyboard()
      this.triggerEvent('draft', { voiceMode: !this.data.voiceMode })
    },
    startRecordFromBar(e) {
      if (!this.data.voiceMode) this.startRecord(e)
    },
    startRecord(e) {
      if (this.busy() || this.press) return
      const touch = e.touches && e.touches[0]
      this.startY = touch ? touch.clientY : 0
      if (wx.hideKeyboard) wx.hideKeyboard()
      this.setData({ recordSeconds: 0, recordCancel: false })
      this.press = voice.begin((state, message) => {
        clearInterval(this.clock)
        if (!state) this.press = null
        if (!this.live) return
        const recording = state === 'asking' || state === 'listening'
        const transcribing = state === 'waiting'
        this.setData({ recording, transcribing, recordCancel: recording && this.data.recordCancel })
        this.triggerEvent('draft', { recording, transcribing })
        if (message) tip(message)
        if (state === 'listening') {
          this.clock = setInterval(() => this.setData({ recordSeconds: Math.min(this.data.recordSeconds + 1, 60) }), 1000)
        }
      }, text => {
        if (!this.live) return
        const question = this.data.question + text
        if (question.length > MAX_CHARS) return tip('合并后超过 500 字，请缩短后重试')
        this.triggerEvent('draft', { question, voiceMode: false })
        tip('已转成文字，请核对后发送')
      }, () => this.data.recordCancel)
    },
    onRecordMove(e) {
      if (!this.data.recording || !e.touches || !e.touches[0]) return
      const cancel = this.startY - e.touches[0].clientY > CANCEL_DISTANCE
      if (cancel !== this.data.recordCancel) this.setData({ recordCancel: cancel })
    },
    stopRecord() {
      if (this.press && this.data.recording) this.press(this.data.recordCancel)
    },
    cancelRecord() {
      clearInterval(this.clock)
      if (this.press) this.press(true)
      this.press = null
    },
    toggleMore() {
      if (this.busy()) return
      if (this.data.moreOpen) return this.closeMore()
      if (wx.hideKeyboard) wx.hideKeyboard()
      this.setData({ moreOpen: true })
      this.triggerEvent('menu', { open: true })
    },
    closeMore() {
      if (!this.data.moreOpen) return
      this.setData({ moreOpen: false })
      this.triggerEvent('menu', { open: false })
    },
    moreAction(e) {
      if (!this.data.moreOpen || this.busy()) return
      const key = e.currentTarget.dataset.key
      this.closeMore()
      if (key === 'camera') return this.pickImage()
      if (['assistant', 'history', 'new'].includes(key)) this.triggerEvent('action', { key })
    },
    previewImage(e) { media.preview(e.currentTarget.dataset.src) },
    removeAttachment() {
      if (!this.photo) this.triggerEvent('draft', { attachment: null })
    },
    pickImage() {
      if (this.busy()) return
      const session = getApp().getSession()
      if (!session) return tip('登录已过期，请重新登录')
      const token = this.photo = {}
      const valid = () => this.live && this.photo === token && getApp().getSession() === session
      const finish = (patch = {}) => {
        if (this.photo !== token) return
        this.photo = null
        if (this.live) this.triggerEvent('draft', { uploading: false, ...patch })
      }
      this.triggerEvent('draft', { uploading: true })
      if (wx.hideKeyboard) wx.hideKeyboard()
      media.launch('chooseMedia', {
        count: 1, mediaType: ['image'], sourceType: ['camera', 'album'], sizeType: ['compressed'],
        fail: err => {
          if (valid() && !/cancel/i.test(err.errMsg || '')) tip('无法打开相机或相册，请检查权限')
          finish()
        },
        success: async res => {
          if (!valid()) return finish()
          const file = res.tempFiles && res.tempFiles[0]
          if (!file || !file.tempFilePath) return finish()
          if (file.size > MAX_PHOTO) {
            tip('图片不能超过 6MB，请压缩后重试')
            return finish()
          }
          try {
            const body = await api.uploadAiImage(file.tempFilePath)
            if (!valid()) return finish()
            if (!body || !body.id) throw new Error('缺少图片 ID')
            finish({ attachment: { id: body.id, path: file.tempFilePath }, voiceMode: false })
          } catch (_) {
            if (valid()) tip('图片上传失败，请重试')
            finish()
          }
        }
      })
    }
  }
})
