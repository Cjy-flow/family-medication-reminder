const mode = require('../../utils/care-mode')
const floating = require('../../utils/ai-float')
const focus = require('../../utils/speech-focus')

Component({
  properties: { prefs: Object, home: Boolean, readingKey: String, offsetTop: { type: Number, value: 0 } },
  data: { inset: 0, back: false, opened: false, autoSpeak: true },
  lifetimes: {
    attached() {
      this.refresh()
      this.off = floating.subscribeSpeech(autoSpeak => this.setData({ autoSpeak }))
    },
    detached() { if (this.off) this.off() }
  },
  pageLifetimes: {
    show() { this.refresh() },
    resize() { this.refresh() },
    hide() { this.setData({ opened: false }) }
  },
  methods: {
    refresh() {
      let inset = 0
      if (this.data.home) {
        const info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync()
        let capsule
        try { capsule = wx.getMenuButtonBoundingClientRect() } catch (_) {}
        inset = Math.max((info.statusBarHeight || 0) + 44, (info.safeArea || {}).top || 0, capsule && capsule.bottom || 0)
      }
      this.setData({ inset, back: getCurrentPages().length > 1, autoSpeak: floating.autoSpeak() })
    },
    goBack() {
      if (getCurrentPages().length > 1) wx.navigateBack()
      else wx.switchTab({ url: '/pages/home/home' })
    },
    settings() {
      if (wx.hideKeyboard) wx.hideKeyboard()
      focus.stop()
      this.setData({ opened: true, autoSpeak: floating.autoSpeak() })
    },
    close() {
      focus.stop()
      this.setData({ opened: false })
    },
    exit() {
      const owner = mode.account()
      wx.showModal({ title: '确定退出关怀模式？', cancelText: '取消', confirmText: '确定',
        success: res => {
          if (res.confirm && mode.account() === owner) this.save({ enabled: false })
        } })
    },
    save(patch) {
      try { mode.update(patch) }
      catch (_) { wx.showToast({ title: '设置未保存，请重试', icon: 'none' }) }
    },
    font(e) { this.save({ font: e.currentTarget.dataset.value }) },
    rate(e) { this.save({ rate: Number(e.currentTarget.dataset.value) }) },
    toggleRead(e) { this.save({ read: e.detail.value }) },
    toggleSpeech(e) {
      try { floating.setAutoSpeak(e.detail.value) }
      catch (_) { wx.showToast({ title: '朗读设置未保存', icon: 'none' }) }
    },
    preview() { require('../../utils/care-speech').preview() },
    noop() {}
  }
})
