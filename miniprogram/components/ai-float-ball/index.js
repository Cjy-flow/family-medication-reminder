const floating = require('../../utils/ai-float')
const geo = require('../../utils/ai-float-geometry')
const api = require('../../utils/api')
const media = require('../../utils/ai-media')
const { stream } = require('./stream')
const { player } = require('./playback')

// 可配置项：触摸判定、动画时长、窗口尺寸（rpx 在 JS 里换算成 px 参与拖动）
const TAP_SLOP = 6
const PANEL_MS = 180
const PAINT_MS = 32
const MAX_TEXT = 500
const PREFERRED_HEIGHT = 320
const PARA_MENU_W = 192
const PARA_MENU_H = 38
const { getBaseUrl } = require('../../utils/config')

const first = list => list && list[0]

/** 与 AI 助手页一致：把 AI 回复按换行拆成可长按的段落 */
function splitParagraphs(content) {
  return String(content || '')
    .split(/\r?\n+/)
    .map(s => s.trim())
    .filter(Boolean)
    .map((text, index) => ({ key: 'p' + index, text }))
}

function decorateAssistant(message) {
  return Object.assign({}, message, {
    paragraphs: splitParagraphs(message.content),
    selectingKey: message.selectingKey || ''
  })
}

/** 悬浮菜单定位在浮窗内部：以窗口左上角为原点，并夹在窗口边界内 */
function paragraphMenuPosition(x, y, rect) {
  const w = Math.max(1, Number(rect && rect.w) || 300)
  const h = Math.max(1, Number(rect && rect.h) || 320)
  const tx = Number.isFinite(x) ? x - (Number(rect && rect.x) || 0) : w / 2
  const ty = Number.isFinite(y) ? y - (Number(rect && rect.y) || 0) : h / 2
  return {
    left: Math.round(Math.max(6, Math.min(w - PARA_MENU_W - 6, tx - PARA_MENU_W / 2))),
    top: Math.round(Math.max(6, Math.min(h - PARA_MENU_H - 6, ty - PARA_MENU_H - 12)))
  }
}

const empty = () => ({
  messages: [], question: '', sending: false, notice: '', retryable: false,
  // 浮窗默认按档案咨询模式，回复写入历史对话；仅当用户主动切换时才退回页面问答。
  consult: true, conversationId: '', voiceMode: false, attachment: null,
  uploading: false, recording: false, transcribing: false,
  historyOpen: false, historyError: '', history: [], historyLoading: false, anchor: '', sound: 'idle',
  paraMenu: null
})

Component({
  properties: {
    careFont: String,
    initialOpen: { type: Boolean, value: false },
    scene: { type: String, value: 'HOME' }, scope: String,
    profileId: String, profileName: String, voiceBusy: Boolean, editing: Boolean
  },
  data: {
    ...empty(), enabled: false, x: 0, y: 0, ballSize: 52, nativeX: 0, nativeY: 0,
    areaX: 0, areaY: 0, areaWidth: 0, areaHeight: 0,
    edges: ['top', 'bottom', 'tl', 'bl', 'br', 'tr'],
    open: false, mounted: false, visible: false, suffix: '',
    winX: 0, winY: 0, winW: 300, winH: PREFERRED_HEIGHT, maxWinH: PREFERRED_HEIGHT,
    keyboard: 0,
    compact: false, expanded: false, ttsEnabled: true
  },
  observers: {
    'careFont'() { if (this.alive && this.active && this.data.enabled) this.position() },
    'scene, scope, profileId'() { if (this.alive) this.refresh() }
  },
  lifetimes: {
    attached() {
      this.alive = true
      this.active = true
      this.seq = 0
      this.conversationId = ''
      this.unsubscribe = floating.subscribe(() => this.refresh())
      this.unsubscribeSpeech = floating.subscribeSpeech(value => this.syncSpeech(value))
      this.unsubscribeBar = floating.subscribeBar(bar => {
        if (this.active && this.data.enabled && !this.gesture && bar === floating.currentBar()) this.position()
      })
      this.keyboardListener = e => this.keyboard(e.height)
      this.audio = player((sound, error) => {
        if (this.alive) this.setData(error ? { sound, notice: error } : { sound })
      })
      this.refresh()
    },
    detached() {
      this.leave()
      this.alive = false
      this.unsubscribe()
      this.unsubscribeSpeech()
      this.unsubscribeBar()
      this.audio.destroy()
      this.context = null
    }
  },
  pageLifetimes: {
    show() {
      this.active = true
      if (this.inMedia) media.returning(this.host)
      this.inMedia = false
      this.refresh()
    },
    hide() {
      if (this.data.open && media.hide(this.host)) {
        // 原生相机、相册和大图预览会暂时隐藏当前页，保留浮窗与输入控件。
        this.inMedia = true
        if (this.turn) this.turn.speak = false
        this.audio.stop()
        this.keyboard(0)
        return
      }
      this.leave()
    },
    resize() { if (this.active && this.data.enabled) this.position() }
  },
  methods: {
    refresh() {
      const id = floating.account()
      const enabled = floating.enabled()
      const { scene, scope, profileId } = this.data
      const key = [id, scene, scope, profileId].join('|')
      if (!enabled || !this.data.enabled || !this.context || this.context.key !== key) {
        this.windowRect = null
        this.closePanel(true)
        this.interrupt()
        this.context = { key, id }
        this.conversationId = ''
        this.failed = null
        this.gesture = null
        this.winDrag = null
        this.setData({ ...empty(), enabled, suffix: (profileId || '').slice(-6),
          consult: !!profileId, expanded: false, ttsEnabled: floating.autoSpeak() })
      }
      if (!enabled) return this.layout(false)
      this.syncSpeech(floating.autoSpeak())
      if (!this.active) return
      this.position()
      if (!this.initialized) {
        this.initialized = true
        if (this.data.initialOpen) this.openPanel()
      }
    },
    leave() {
      this.active = false
      this.gesture = null
      this.winDrag = null
      this.closePanel(true)
      this.interrupt()
    },
    layout(reserve) {
      if (reserve === this.reserved) return
      this.reserved = reserve
      this.triggerEvent('floatlayout', { reserve })
    },
    position() {
      const g = this.bounds = floating.geometry(this.data.scene)
      this.gesture = null
      this.winDrag = null
      const point = g.restore(floating.savedPosition() || g.start)
      // 原生 movable-view 以 movable-area 左上角为原点，持久化时才转成屏幕坐标。
      this.renderBall(point, {
        ballSize: g.ballSize, areaX: g.minX, areaY: g.minY,
        areaWidth: g.maxX - g.minX + g.ballSize, areaHeight: g.maxY - g.minY + g.ballSize
      })
      if (this.data.open) this.keyboard(this.imeHeight || 0)
    },
    renderBall(point, patch) {
      this.point = point
      const next = {
        ...patch, ...point,
        nativeX: point.x - this.bounds.minX,
        nativeY: point.y - this.bounds.minY
      }
      // 切页回来时位置和可用区域常常没变，跳过 setData，避免悬浮球整棵重绘拖慢切页。
      const d = this.data
      if (Object.keys(next).some(key => d[key] !== next[key])) this.setData(next)
      this.layout(this.bounds.needsSpace(point))
    },
    startBall(e) {
      const t = first(e.touches)
      if (!t || e.touches.length !== 1) {
        if (this.gesture) this.gesture.moved = true
        return
      }
      this.gesture = { start: { x: t.clientX, y: t.clientY }, from: this.point, moved: false }
    },
    changeBall(e) {
      const gesture = this.gesture
      const { source, x, y } = e.detail
      if (!gesture || source !== 'touch' || !Number.isFinite(x) || !Number.isFinite(y)) return
      const g = this.bounds
      // 拖动期间只读原生坐标，绝不回写。即使绕一圈回到原点仍算拖动。
      this.point = g.fit({ x: g.minX + x, y: g.minY + y })
      if (!geo.isTap(gesture.from, this.point, TAP_SLOP)) gesture.moved = true
    },
    endBall(e) {
      const gesture = this.gesture
      if (!gesture) return
      this.gesture = null
      const t = first(e.changedTouches) || first(e.touches)
      if (t && !geo.isTap(gesture.start, { x: t.clientX, y: t.clientY }, TAP_SLOP)) gesture.moved = true
      if (gesture.moved) {
        // 某些快速划动先收到 touchend，首个原生 change 还未送达。
        // 只在缺少原生落点时补算一次，不在 touchmove 中驱动位置。
        if (this.point === gesture.from && t) {
          this.point = this.bounds.fit({ x: gesture.from.x + t.clientX - gesture.start.x,
            y: gesture.from.y + t.clientY - gesture.start.y })
        }
        this.renderBall(this.point)
        if (this.point !== gesture.from) floating.rememberPosition(this.context.id,
          { x: this.point.x, y: this.point.y + this.bounds.origin })
        return
      }
      if (this.point !== gesture.from) this.renderBall(gesture.from)
      if (this.data.open) this.closePanel()
      else this.triggerEvent('open')
    },
    cancelBall() {
      if (!this.gesture) return
      this.gesture = null
      this.position()
    },
    openPanel() {
      if (!this.alive || !this.active || this.data.open || !this.data.enabled || !floating.enabled()) return
      if (this.data.voiceBusy) return wx.showToast({ title: '请先结束当前语音输入', icon: 'none' })
      if (wx.hideKeyboard) wx.hideKeyboard()
      clearTimeout(this.panelTimer)
      this.host = media.current()
      this.openHeight = this.bounds ? this.bounds.height : 812
      this.setData({ open: true, mounted: true, visible: false })
      this.keyboard(0)
      if (wx.onKeyboardHeightChange) wx.onKeyboardHeightChange(this.keyboardListener)
      this.panelTimer = setTimeout(() => {
        if (!this.data.open) return
        this.setData({ visible: true })
        this.scrollEnd()
      }, 20)
    },
    closePanel(immediate = false) {
      clearTimeout(this.panelTimer)
      this.historyRequest = null
      if (this.turn) this.turn.speak = false
      this.winDrag = null
      this.confirmation = null
      if (!this.turn && this.data.sending) this.setData({ sending: false })
      this.resetComposer()
      this.inMedia = false
      if (this.audio) this.audio.stop()
      if (this.data.open) {
        if (wx.offKeyboardHeightChange) wx.offKeyboardHeightChange(this.keyboardListener)
        if (this.imeHeight && wx.hideKeyboard) wx.hideKeyboard()
        this.setData({ visible: false, open: false, keyboard: 0, historyOpen: false, history: [], paraMenu: null })
        this.triggerEvent('close')
      }
      if (immediate === true) this.setData({ mounted: false })
      else this.panelTimer = setTimeout(() => this.setData({ mounted: false }), PANEL_MS + 20)
    },
    keyboard(value) {
      if (!this.data.open || !this.bounds) return
      this.imeHeight = Math.max(0, Number(value) || 0)
      const g = this.bounds
      // 部分设备已随键盘缩短 windowHeight，底边只补剩余的遮挡距离。
      const keyboard = Math.max(0, this.imeHeight - Math.max(0, this.openHeight - g.height))
      const bottom = Math.min(g.tabBarTop, g.height - keyboard)
      const bounds = this.windowBounds = { ...g, right: g.maxX + g.ballSize, tabBarTop: bottom }
      const maxWinH = Math.max(1, bottom - g.minY - g.gap)
      const maxW = bounds.right - g.minX
      if (!this.windowRect) this.windowRect = geo.initialWindow(this.point, { ...g, right: bounds.right })
      const preferred = this.windowRect
      const w = this.data.expanded ? maxW : Math.min(Math.max(preferred.w, this.data.careFont ? 304 : 0), maxW)
      const h = this.data.expanded ? maxWinH : Math.min(Math.max(preferred.h, this.data.careFont ? 332 : 0), maxWinH)
      // 键盘和临时变小的视口只影响显示，不改写原窗口尺寸或球的位置。
      const pos = geo.fitWindow(preferred, { w, h }, bounds)
      this.drawWindow({ ...pos, w, h }, { keyboard, maxWinH })
    },
    keyboardChange(e) { this.keyboard(e.detail.height) },
    drawWindow(rect, patch) {
      this.setData({ ...patch, winX: rect.x, winY: rect.y, winW: rect.w, winH: rect.h, compact: rect.h < 300 })
    },
    handleStart(e) {
      const t = first(e.touches)
      if (!t || !this.data.open || e.touches.length !== 1) return
      const { winX, winY, winW, winH } = this.data
      const edge = e.currentTarget && e.currentTarget.dataset.edge || 'move'
      this.winDrag = { edge, x: t.clientX, y: t.clientY, from: { x: winX, y: winY, w: winW, h: winH } }
    },
    handleMove(e) {
      const drag = this.winDrag
      const t = first(e.touches)
      if (!drag || !t) return
      const dx = t.clientX - drag.x
      const dy = t.clientY - drag.y
      const { from, edge } = drag
      const g = this.windowBounds
      const rect = edge === 'move'
        ? { ...from, ...geo.fitWindow({ x: from.x + dx, y: from.y + dy }, from, g) }
        : geo.resizeWindow(from, edge, dx, dy, g)
      this.windowRect = rect
      this.drawWindow(rect, { expanded: false })
    },
    handleEnd() { this.winDrag = null },
    toggleSize() {
      this.setData({ expanded: !this.data.expanded })
      this.keyboard(this.imeHeight || 0)
    },
    resetComposer() {
      const composer = this.selectComponent && this.selectComponent('#composer')
      if (composer) composer.reset()
      this.setData({ recording: false, transcribing: false, uploading: false })
    },
    onDraft(e) {
      if (!this.data.open) return
      const patch = this.data.paraMenu ? Object.assign({}, e.detail, { paraMenu: null }) : e.detail
      if (patch.recording) this.audio.stop()
      this.setData(patch)
    },
    onComposerSubmit(e) { this.submit(e.detail.text, false, this.data.consult, this.data.attachment) },
    previewImage(e) { media.preview(e.currentTarget.dataset.src) },
    onComposerAction(e) {
      if (!this.data.open || this.data.sending) return
      switch (e.detail.key) {
        case 'assistant':
          this.closePanel(true)
          if (this.data.scene === 'PLAN') return
          if (this.data.scene === 'AI') return this.triggerEvent('planentry')
          wx.navigateTo({ url: '/pages/plan-entry/plan-entry',
            fail: () => { this.openPanel(); wx.showToast({ title: '无法打开计划录入，请稍后重试', icon: 'none' }) } })
          break
        case 'history': this.openHistory(); break
        case 'new': this.switchThread(); break
      }
    },
    threadBusy() {
      const d = this.data
      return !d.open || d.sending || d.recording || d.transcribing || d.uploading || this.context.id !== floating.account()
    },
    // 关闭、换档案或另开会话后，旧列表和详情请求都不得更新新窗口。
    historyCurrent(request) {
      return this.alive && this.active && this.data.open && this.data.historyOpen &&
        this.historyRequest === request && this.context.id === floating.account()
    },
    historyFailed(request, error) {
      if (!this.historyCurrent(request)) return
      if (error && (error.status === 403 || error.code === 'NOT_AUTHORIZED')) return this.denied()
      this.setData({ historyLoading: false, historyError: '无法读取历史对话，请重试' })
    },
    openHistory() {
      if (this.threadBusy()) return
      if (this.data.historyOpen) return this.closeHistory()
      if (wx.hideKeyboard) wx.hideKeyboard()
      this.loadHistory()
    },
    loadHistory() {
      const { profileId } = this.data
      const request = this.historyRequest = {}
      this.setData({ historyOpen: true, historyLoading: !!profileId, history: [], historyError: '', paraMenu: null })
      if (!profileId) return
      api.listAiConversations(profileId).then(list => {
        if (!this.historyCurrent(request)) return
        const history = (list || []).filter(row => row.id && row.profileId === profileId)
          .map(row => ({ id: row.id, title: row.title || '未命名会话', pinned: !!row.pinned }))
        this.setData({ history, historyLoading: false })
      }).catch(error => this.historyFailed(request, error))
    },
    closeHistory() {
      this.historyRequest = null
      this.setData({ historyOpen: false, historyLoading: false })
    },
    openConversation(e) {
      const id = e.currentTarget.dataset.id
      const { profileId, history, historyOpen, historyLoading } = this.data
      if (this.threadBusy() || !historyOpen || historyLoading || !profileId || !history.some(row => row.id === id)) return
      const request = this.historyRequest = {}
      this.setData({ historyLoading: true, historyError: '' })
      api.getAiConversation(id, profileId).then(detail => {
        if (!this.historyCurrent(request)) return
        if (detail.id !== id || detail.profileId !== profileId) return this.historyFailed(request)
        const messages = (detail.messages || []).map(m => {
          const role = String(m.role || '').toLowerCase()
          const message = {
            id: m.id, role, content: m.content || '',
            status: 'done', imageId: m.imageId || '', imagePath: ''
          }
          return role === 'assistant' ? decorateAssistant(message) : message
        })
        this.switchThread()
        this.conversationId = id
        this.setData({ messages, conversationId: id })
        this.restorePhotos(messages)
        this.scrollEnd()
      }).catch(error => this.historyFailed(request, error))
    },
    restorePhotos(messages) {
      const session = getApp().getSession()
      if (!session) return
      const context = this.context
      messages.forEach((message, index) => {
        if (!message.imageId) return
        wx.downloadFile({
          url: getBaseUrl() + '/ai/images/' + encodeURIComponent(message.imageId),
          header: { Authorization: 'Bearer ' + session.token },
          success: res => {
            if (!this.alive || this.context !== context || session !== getApp().getSession() ||
                res.statusCode !== 200 || !res.tempFilePath) return
            const current = this.data.messages[index]
            if (current && current.id === message.id) this.setData({ ['messages[' + index + '].imagePath']: res.tempFilePath })
          }
        })
      })
    },
    switchThread() {
      if (this.threadBusy()) return
      this.historyRequest = null
      this.resetComposer()
      this.audio.stop()
      this.conversationId = ''
      this.failed = null
      this.setData({ ...empty(), consult: !!this.data.profileId })
    },
    toggleConsult() {
      if (!this.data.sending && !this.data.recording && !this.data.transcribing && this.data.profileId) {
        this.audio.stop()
        this.setData({ consult: !this.data.consult })
      }
    },
    retry() { if (this.failed) this.submit(this.failed.text, true, this.failed.consult, this.failed.attachment) },
    submit(value, keepDraft, consult, attachment) {
      const text = String(value || '').trim()
      const mode = consult === undefined ? this.data.consult : consult
      if ((!text && !attachment) || text.length > MAX_TEXT || !this.data.open || this.data.sending ||
          this.data.recording || this.data.transcribing || this.data.uploading || this.data.historyOpen ||
          this.context.id !== floating.account()) return
      if (mode && !this.data.profileId) return this.denied()
      if (!mode) return this.startTurn(text, keepDraft, false, attachment)
      const context = this.context
      const token = this.confirmation = {}
      this.setData({ sending: true })
      const confirm = res => {
        if (!this.alive || this.context !== context || token !== this.confirmation) return
        this.confirmation = null
        this.setData({ sending: false })
        if (res.confirm && this.data.open) this.startTurn(text, keepDraft, true, attachment)
      }
      wx.showModal({ title: '本次查询将保存为历史对话',
        content: '问题和已授权的档案资料会发给已配置的 AI 模型，并保存到历史对话；可在浮窗内打开历史并继续提问。',
        confirmText: '确认发送', success: confirm, fail: () => confirm({}) })
    },
    startTurn(text, keepDraft, consult, attachment) {
      const n = this.data.messages.length
      const key = 'turn-' + (++this.seq)
      this.failed = null
      this.turn = { text, consult, attachment, voiceVersion: require('../../utils/speech-focus').version(), speak: this.data.ttsEnabled, index: n + 1, content: '', context: this.context }
      this.setData({
        ['messages[' + n + ']']: { id: key, role: 'user', content: text, status: 'done', ...(attachment ? { imagePath: attachment.path } : {}) },
        ['messages[' + (n + 1) + ']']: { id: key + '-ai', role: 'assistant', content: '', status: 'loading', paragraphs: [], selectingKey: '' },
        ...(!keepDraft ? { question: '', attachment: null, voiceMode: false } : {}),
        notice: '', retryable: false, sending: true, paraMenu: null
      })
      this.scrollEnd()
      this.triggerEvent('send', { text })
      if (this.turn) this.sendToAI(text)
    },
    scrollEnd() {
      if (this.data.open) this.setData({ anchor: this.data.anchor === 'end-a' ? 'end-b' : 'end-a' })
    },
    sendToAI(text) {
      const turn = this.turn
      const { scene, profileId } = this.data
      const body = turn.consult
        ? { question: text, profileId, ...(this.conversationId ? { conversationId: this.conversationId } : {}) }
        : { question: text, page: scene, profileId: profileId || undefined }
      if (turn.attachment) body.imageId = turn.attachment.id
      const active = () => this.alive && this.active && this.turn === turn &&
        turn.context === this.context && this.context.id === floating.account()
      const path = 'messages[' + turn.index + ']'
      const fail = err => {
        if (!active()) return
        if (['NOT_AUTHORIZED', 'PROFILE_NOT_FOUND'].includes(err.code)) return this.denied()
        this.interrupt(err.code === 'UNAUTHORIZED' ? '登录状态已过期，请重新登录' : '回复未完成，可重试')
      }
      try {
        turn.abort = stream(body, turn.consult, content => {
          if (!active()) return
          turn.content += content
          if (this.paintTimer) return
          this.paintTimer = setTimeout(() => {
            this.paintTimer = null
            if (!active()) return
            this.setData({ [path + '.content']: turn.content })
            this.scrollEnd()
          }, PAINT_MS)
        }, result => {
          if (!active()) return
          const answer = turn.content.trim()
          if (!answer) return fail({})
          clearTimeout(this.paintTimer)
          this.paintTimer = this.turn = null
          this.setData({
            [path + '.content']: answer,
            [path + '.status']: 'done',
            [path + '.paragraphs']: splitParagraphs(answer),
            [path + '.selectingKey']: '',
            sending: false
          })
          if (result && result.conversationId) {
            this.conversationId = result.conversationId
            this.setData({ conversationId: result.conversationId })
          }
          this.scrollEnd()
          if (turn.speak && turn.voiceVersion === require('../../utils/speech-focus').version() && this.data.open && !this.inMedia && this.data.ttsEnabled) this.audio.add(answer)
        }, fail)
      } catch (err) { fail(err) }
    },
    interrupt(notice = '回复已中断，可重试') {
      clearTimeout(this.paintTimer)
      this.paintTimer = null
      const turn = this.turn
      if (!turn) return
      this.turn = null
      if (turn.abort) turn.abort()
      this.failed = { text: turn.text, consult: turn.consult, attachment: turn.attachment }
      const path = 'messages[' + turn.index + ']'
      this.setData({
        [path + '.content']: '未取得完整回复',
        [path + '.status']: 'done',
        [path + '.paragraphs']: splitParagraphs('未取得完整回复'),
        [path + '.selectingKey']: '',
        sending: false, retryable: true, notice, paraMenu: null
      })
    },
    denied() {
      this.historyRequest = null
      this.interrupt()
      this.audio.stop()
      this.conversationId = ''
      this.resetComposer()
      this.failed = null
      this.setData({ ...empty(), notice: '档案不可用或授权已失效，请收起后重新选择档案。' })
    },
    syncSpeech(enabled) {
      if (this.data.ttsEnabled === enabled) return
      if (!enabled) {
        if (this.turn) this.turn.speak = false
        this.audio.stop()
      }
      this.setData({ ttsEnabled: enabled })
    },
    toggleSound() {
      if (this.longPressed) { this.longPressed = false; return }
      const next = !this.data.ttsEnabled
      try { floating.setAutoSpeak(next) }
      catch (_) { wx.showToast({ title: '播报设置保存失败，请重试', icon: 'none' }); return }
      wx.showToast({ title: next ? '已开启自动朗读' : '已关闭自动朗读', icon: 'none' })
    },
    soundStart() { this.longPressed = false },
    stopSound() { this.longPressed = true; this.audio.stop() },
    playback() {
      if (this.data.sound === 'playing') this.audio.pause()
      else this.audio.play()
    },

    /* ---------- 与 AI 助手页一致的段落长按悬浮菜单 ---------- */

    noop() {},
    closeParaMenu() {
      if (this.data.paraMenu) this.setData({ paraMenu: null })
    },
    onParaTap(e) {
      const msgId = e.currentTarget.dataset.id
      const message = this.data.messages.find(m => String(m.id) === String(msgId))
      if (!message || !message.selectingKey) return
      const messages = this.data.messages.map(m => (
        String(m.id) === String(msgId) ? Object.assign({}, m, { selectingKey: '' }) : m
      ))
      this.setData({ messages })
    },
    onParaLongPress(e) {
      const ds = e.currentTarget.dataset
      const message = this.data.messages.find(m => String(m.id) === String(ds.id))
      if (!message || message.role !== 'assistant' || message.status === 'loading') return
      const index = Number(ds.index)
      const paragraph = (message.paragraphs || [])[index]
      if (!paragraph) return
      // 该段已经进入「选择文字」模式：交给系统原生文字选择
      if (message.selectingKey === paragraph.key) return
      const t = (e.touches && e.touches[0]) || (e.changedTouches && e.changedTouches[0]) || e.detail || {}
      const pos = paragraphMenuPosition(Number(t.clientX), Number(t.clientY),
        { x: this.data.winX, y: this.data.winY, w: this.data.winW, h: this.data.winH })
      if (wx.vibrateShort) wx.vibrateShort({ type: 'light' })
      const messages = this.data.messages.map(m => (
        m.selectingKey ? Object.assign({}, m, { selectingKey: '' }) : m
      ))
      this.setData({
        messages,
        paraMenu: {
          msgId: message.id, index, paraKey: paragraph.key, text: paragraph.text,
          speechUnavailable: !!message.speechUnavailable, left: pos.left, top: pos.top
        }
      })
    },
    onParaMenuAction(e) {
      const action = e.currentTarget.dataset.action
      const menu = this.data.paraMenu
      if (!menu) return
      if (action === 'speak') {
        this.setData({ paraMenu: null })
        if (menu.speechUnavailable) {
          wx.showToast({ title: '该段暂不支持朗读', icon: 'none' })
          return
        }
        // 先停掉旧播报再只读这一段：可反复点击重听，也会打断正在排队的长回复
        if (this.turn) this.turn.speak = false
        this.audio.stop()
        this.audio.add(menu.text)
        return
      }
      if (action === 'copy') {
        this.setData({ paraMenu: null })
        wx.setClipboardData({ data: menu.text })
        return
      }
      if (action === 'followup') {
        const quote = menu.text.length > 60 ? menu.text.slice(0, 60) + '…' : menu.text
        if (this.turn) this.turn.speak = false
        this.audio.stop()
        this.setData({ paraMenu: null, question: '关于「' + quote + '」，', voiceMode: false })
        wx.showToast({ title: '已引用该段，请继续输入追问', icon: 'none' })
        return
      }
      if (action === 'select') {
        const messages = this.data.messages.map(m => {
          if (String(m.id) === String(menu.msgId)) return Object.assign({}, m, { selectingKey: menu.paraKey })
          return m.selectingKey ? Object.assign({}, m, { selectingKey: '' }) : m
        })
        this.setData({ paraMenu: null, messages })
        wx.showToast({ title: '长按该段文字即可选择部分内容', icon: 'none' })
      }
    }
  }
})
