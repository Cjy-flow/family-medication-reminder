const mode = require('../../utils/care-mode')
const focus = require('../../utils/speech-focus')
const speech = require('../../utils/care-page-speech')
const reading = require('../../utils/care-page-reading')

const HOME_ROUTE = 'pages/home/home'
const AI_ROUTE = 'pages/ai/ai'

Component({
  properties: {
    raised: { type: Boolean, value: false }
  },
  data: {
    visible: false,
    reading: false,
    big: false,
    playingId: ''
  },
  lifetimes: {
    attached() {
      this._detached = false
      this._reading = false
      this.sync()
      this._off = mode.subscribe(() => this.sync())
    },
    detached() {
      this._detached = true
      if (this._off) this._off()
      if (this._reading) focus.stop()
    }
  },
  pageLifetimes: {
    show() { this.sync() },
    hide() {
      if (this._reading) focus.stop()
    }
  },
  methods: {
    currentPage() {
      const pages = getCurrentPages()
      return pages.length ? pages[pages.length - 1] : null
    },
    sync() {
      if (this._detached) return
      const page = this.currentPage()
      const route = (page && page.route) || ''
      const p = mode.current()
      const visible = !!(p.enabled && route && route !== HOME_ROUTE && route !== AI_ROUTE)
      const big = p.font === 'large'
      if (this.data.visible !== visible || this.data.big !== big) {
        this.setData({ visible, big })
      }
    },
    toggle() {
      if (this.data.reading) {
        focus.stop()
        return
      }
      const page = this.currentPage()
      const p = mode.current()
      if (!p.enabled) return
      if (!p.read) {
        wx.showToast({ title: '请先在关怀设置中开启功能模块朗读', icon: 'none' })
        return
      }
      if (!page) return
      const entries = reading.itemsFor(page)
      if (!entries.length) {
        wx.showToast({ title: '当前页面暂无可朗读内容', icon: 'none' })
        return
      }
      const started = speech.page(entries, (playingId, on) => {
        this._reading = !!on
        if (this._detached) return
        this.setData({ playingId: playingId || '', reading: !!on })
        if (on && playingId && typeof page.onCareReading === 'function') page.onCareReading(playingId)
      })
      if (!started) {
        wx.showToast({ title: '当前有语音正在播放，请稍后再试', icon: 'none' })
      }
    }
  }
})