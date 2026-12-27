// components/ai-widget/ai-widget.js
// 纯前端 AI 用药助手悬浮窗：AI 接口用 TODO 桩函数（send() 内的 setTimeout）。
//
// 可调常量（尺寸全部用 px，与 movable-view 的 x/y 坐标系一致，避免 rpx 换算偏差）：
const BALL = 52          // 球直径 px（约 104rpx @375 宽屏）
const EDGE = 12          // 距 safeArea 边缘留白 px
const DEF_W = 300        // 小窗默认宽 px
const DEF_H = 420        // 小窗默认高 px
const MIN_W = 260        // 小窗最小宽 px
const MIN_H = 320        // 小窗最小高 px
const CLICK_GAP = 6      // 拖拽/点击判定阈值 px：位移 < 6 视为点击

const K = {              // storage key，统一前缀，避免与项目其它缓存冲突
  convs: 'ai_widget_convs',
  active: 'ai_widget_active_conv',
  selected: 'ai_widget_selected_profile',
  ball: 'ai_widget_ball_pos',
  win: 'ai_widget_win_geom'
}

const clamp = (n, lo, hi) => Math.max(lo, Math.min(n, hi))
const app = () => getApp()
const read = key => { try { return wx.getStorageSync(key) } catch (e) { return null } }
const write = (key, value) => { try { wx.setStorageSync(key, value) } catch (e) {} }

Component({
  properties: {},

  data: {
    open: false,          // false=球，true=小窗（wx:if 互斥，两个独立节点）
    ballSize: BALL,
    ballX: 0,
    ballY: 0,
    winX: 0,
    winY: 0,
    winW: DEF_W,
    winH: DEF_H,
    // safeArea 换算成「相对 area 左上角」的局部坐标
    safeLeft: 0,
    safeTop: 0,
    safeW: 320,
    safeH: 480,
    selected: null,       // 已选档案 {id,name,plan,remind}
    profiles: [],         // getApp().globalData.profiles
    showProfiles: false,  // ＋号动作面板
    showHistory: false,   // 历史会话浮层
    convList: [],         // globalData.convList 的镜像
    convTitle: 'AI 用药助手',
    messages: [],
    draft: '',
    thinking: false,
    scrollTo: ''
  },

  lifetimes: {
    attached() {
      this._initGeometry()
      this._restoreState()
    },
    detached() {
      if (this._movedTimer) clearTimeout(this._movedTimer)
    }
  },

  methods: {
    /* ---------------- 初始化 / 恢复 ---------------- */

    // 用 wx.getWindowInfo() 取 safeArea；movable-area 只铺在 safeArea 内，
    // 因此球和小窗天然不会进入顶部状态栏/导航栏，也不会进入底部 tabBar。
    _initGeometry() {
      let info = {}
      try {
        info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync()
      } catch (e) {
        info = wx.getSystemInfoSync ? wx.getSystemInfoSync() : {}
      }
      const W = info.windowWidth || 375
      const H = info.windowHeight || 667
      const s = info.safeArea || { top: 0, left: 0, right: W, bottom: H, width: W, height: H }
      const safeLeft = Number.isFinite(s.left) ? s.left : 0
      const safeTop = Number.isFinite(s.top) ? s.top : 0
      const safeR = Number.isFinite(s.right) ? s.right : W
      const safeB = Number.isFinite(s.bottom) ? s.bottom : H
      const safeW = Math.max(0, safeR - safeLeft)
      const safeH = Math.max(0, safeB - safeTop)
      this._g = { W, H, safeLeft, safeTop, safeR, safeB, safeW, safeH }

      // 默认：球在右下角；小窗尺寸按小屏收敛
      const ballX = Math.max(0, safeW - BALL - EDGE)
      const ballY = Math.max(0, safeH - BALL - EDGE)
      const winW = Math.max(MIN_W, Math.min(DEF_W, safeW - EDGE * 2))
      const winH = Math.max(MIN_H, Math.min(DEF_H, safeH - EDGE * 2))
      this.setData({
        safeLeft, safeTop, safeW, safeH, ballX, ballY, winW, winH,
        winX: clamp(ballX - winW + BALL, 0, Math.max(0, safeW - winW)),
        winY: clamp(ballY - winH + BALL, 0, Math.max(0, safeH - winH))
      })
    },

    // attached 时读 storage 恢复：位置、档案、会话，实现跨页共享
    _restoreState() {
      const g = this._g
      const bp = read(K.ball)
      if (bp && Number.isFinite(bp.x) && Number.isFinite(bp.y)) {
        this.setData({
          ballX: clamp(bp.x, 0, Math.max(0, g.safeW - BALL)),
          ballY: clamp(bp.y, 0, Math.max(0, g.safeH - BALL))
        })
      }
      const wg = read(K.win)
      if (wg && Number.isFinite(wg.w) && Number.isFinite(wg.h)) {
        const winW = clamp(wg.w, MIN_W, Math.max(MIN_W, g.safeW))
        const winH = clamp(wg.h, MIN_H, Math.max(MIN_H, g.safeH))
        this.setData({
          winW, winH,
          winX: clamp(Number(wg.x) || 0, 0, Math.max(0, g.safeW - winW)),
          winY: clamp(Number(wg.y) || 0, 0, Math.max(0, g.safeH - winH))
        })
      }

      const profiles = Array.isArray(app().globalData.profiles) ? app().globalData.profiles.slice() : []
      this.setData({ profiles })

      let convs = app().globalData.convList
      if (!Array.isArray(convs) || convs.length === 0) convs = read(K.convs)
      if (!Array.isArray(convs) || convs.length === 0) convs = [this._newConv('AI 用药助手')]
      this.setData({ convList: convs })

      const active = app().globalData.activeConvId || read(K.active)
      const target = convs.find(c => c.id === active) || convs[0]
      this._syncConv(target.id)

      const sel = read(K.selected)
      if (sel && profiles.some(p => p.id === sel.id)) this.setData({ selected: sel })
    },

    _persistWin() {
      write(K.win, { x: this.data.winX, y: this.data.winY, w: this.data.winW, h: this.data.winH })
    },

    _persistConvs() {
      app().globalData.convList = this.data.convList
      write(K.convs, this.data.convList)
    },

    _newConv(title) {
      return {
        id: 'c_' + Date.now() + '_' + Math.floor(Math.random() * 10000),
        title: title || '新会话',
        messages: []
      }
    },

    // 切到某个会话：同步消息、标题、activeId，并滚动到底部
    _syncConv(id) {
      const conv = this.data.convList.find(c => c.id === id)
      if (!conv) return
      app().globalData.activeConvId = id
      write(K.active, id)
      this.setData({
        messages: (conv.messages || []).map((m, i) => ({
          id: m.id || (id + '_' + i), role: m.role, content: m.content
        })),
        convTitle: conv.title,
        showHistory: false
      }, () => this._scrollBottom())
    },

    // scroll-into-view 传同一个值不会再次滚动，先清空再设置
    _scrollBottom() {
      this.setData({ scrollTo: '' }, () => this.setData({ scrollTo: 'aiw-bottom' }))
    },

    /* ---------------- 悬浮球：拖动 / 吸附 / 点击 ---------------- */

    onBallChange(e) {
      const d = e.detail || {}
      if (Number.isFinite(d.x)) this._ballX = d.x
      if (Number.isFinite(d.y)) this._ballY = d.y
      // bindchange 里 source==='touch' 表示用户手指拖动，标记 _moved
      if (d.source === 'touch') this._moved = true
    },

    onBallTouchEnd() {
      if (!this._moved) return
      const g = this._g
      const x = Number.isFinite(this._ballX) ? this._ballX : this.data.ballX
      const y = Number.isFinite(this._ballY) ? this._ballY : this.data.ballY
      // 松手吸附左右边缘（按球中心判定）
      const snapX = (x + BALL / 2 < g.safeW / 2) ? 0 : Math.max(0, g.safeW - BALL)
      const snapY = clamp(y, 0, Math.max(0, g.safeH - BALL))
      this.setData({ ballX: snapX, ballY: snapY })
      write(K.ball, { x: snapX, y: snapY })
      // 保留标记直到 tap 判定完成；没有 tap 时由定时器兜底清除
      if (this._movedTimer) clearTimeout(this._movedTimer)
      this._movedTimer = setTimeout(() => { this._moved = false }, 120)
    },

    onBallTap() {
      // 拖动过则不触发点击，避免拖球误开小窗
      if (this._moved) {
        this._moved = false
        if (this._movedTimer) clearTimeout(this._movedTimer)
        return
      }
      this.openWindow()
    },

    openWindow() {
      const g = this._g
      const w = this.data.winW
      const h = this.data.winH
      // 在球的原位附近展开：小窗右下角贴近球
      const x = clamp(this.data.ballX - w + BALL, 0, Math.max(0, g.safeW - w))
      const y = clamp(this.data.ballY - h + BALL, 0, Math.max(0, g.safeH - h))
      this.setData({ open: true, winX: x, winY: y }, () => this._scrollBottom())
      this._persistWin()
    },

    closeWindow() {
      this.setData({ open: false, showProfiles: false, showHistory: false })
    },

    noop() {}, // 阻断标题栏按钮的 touch 冒泡，避免点按钮时误拖窗口

    /* ---------------- 小窗标题栏拖动（只有标题栏可拖） ---------------- */

    onTitleStart(e) {
      const t = e.touches && e.touches[0]
      if (!t) return
      this._drag = {
        sx: t.clientX, sy: t.clientY,
        ox: this.data.winX, oy: this.data.winY,
        moved: false
      }
    },

    onTitleMove(e) {
      if (!this._drag) return
      const t = e.touches && e.touches[0]
      if (!t) return
      const g = this._g
      const dx = t.clientX - this._drag.sx
      const dy = t.clientY - this._drag.sy
      if (Math.abs(dx) >= CLICK_GAP || Math.abs(dy) >= CLICK_GAP) this._drag.moved = true
      // clamp 在 safeArea 内：窗口整体不出安全区，因此不会压住 tabBar
      const x = clamp(this._drag.ox + dx, 0, Math.max(0, g.safeW - this.data.winW))
      const y = clamp(this._drag.oy + dy, 0, Math.max(0, g.safeH - this.data.winH))
      this.setData({ winX: x, winY: y })
    },

    onTitleEnd() {
      if (!this._drag) return
      this._drag = null
      this._persistWin()
    },

    /* ---------------- 右下角缩放（同样 clamp 在安全区内） ---------------- */

    onResizeStart(e) {
      const t = e.touches && e.touches[0]
      if (!t) return
      this._resize = { sx: t.clientX, sy: t.clientY, ow: this.data.winW, oh: this.data.winH }
    },

    onResizeMove(e) {
      if (!this._resize) return
      const t = e.touches && e.touches[0]
      if (!t) return
      const g = this._g
      // 最大宽高由「窗口当前位置到安全区右下角」决定，保证缩放后不越界
      const maxW = Math.max(MIN_W, g.safeW - this.data.winX)
      const maxH = Math.max(MIN_H, g.safeH - this.data.winY)
      const w = clamp(this._resize.ow + (t.clientX - this._resize.sx), MIN_W, maxW)
      const h = clamp(this._resize.oh + (t.clientY - this._resize.sy), MIN_H, maxH)
      this.setData({ winW: w, winH: h })
    },

    onResizeEnd() {
      if (!this._resize) return
      this._resize = null
      this._persistWin()
    },

    /* ---------------- ＋号：档案动作面板 ---------------- */

    openProfiles() {
      const profiles = Array.isArray(app().globalData.profiles) ? app().globalData.profiles : []
      this.setData({ profiles: profiles.slice(), showProfiles: true, showHistory: false })
    },

    closeProfiles() {
      this.setData({ showProfiles: false })
    },

    pickProfile(e) {
      const id = e.currentTarget.dataset.id
      const p = this.data.profiles.find(x => x.id === id)
      if (!p) return
      const selected = { id: p.id, name: p.name, plan: p.plan, remind: p.remind }
      this.setData({ selected, showProfiles: false })
      write(K.selected, selected) // 选中后作为问答上下文，且跨页保留
    },

    /* ---------------- 历史 / 新建会话 ---------------- */

    openHistory() {
      this.setData({ showHistory: true, showProfiles: false })
    },

    closeHistory() {
      this.setData({ showHistory: false })
    },

    switchConversation(e) {
      this.setData({ thinking: false })
      this._syncConv(e.currentTarget.dataset.id)
    },

    newConversation() {
      const conv = this._newConv('新会话')
      const convs = this.data.convList.concat([conv])
      this.setData({ convList: convs }, () => {
        this._persistConvs()
        this._syncConv(conv.id)
      })
    },

    /* ---------------- 输入 / 键盘避让 / 发送 ---------------- */

    onInput(e) {
      this.setData({ draft: e.detail.value })
    },

    onFocus(e) {
      const h = (e.detail && e.detail.height) || 0
      if (!h) return
      const g = this._g
      this._origWinY = this.data.winY
      // 键盘上沿换算为相对 movable-area 的局部坐标
      const keyboardLocalTop = (g.H - h) - g.safeTop
      const maxY = Math.max(0, g.safeH - this.data.winH)
      // 上移窗口，使窗口底边不进入键盘区域，同时不越过 safeArea.top
      const target = clamp(keyboardLocalTop - this.data.winH, 0, maxY)
      this.setData({ winY: target })
    },

    onBlur() {
      if (this._origWinY == null) return
      const y = clamp(this._origWinY, 0, Math.max(0, this._g.safeH - this.data.winH))
      this.setData({ winY: y })
      this._origWinY = null
      this._persistWin()
    },

    send() {
      const text = (this.data.draft || '').trim()
      if (!text || this.data.thinking) return

      // 1) 把用户消息写入当前会话（首问作为会话标题）
      const convs = this.data.convList.map(c => ({ id: c.id, title: c.title, messages: (c.messages || []).slice() }))
      let conv = convs.find(c => c.id === app().globalData.activeConvId) || convs[0]
      if (!conv) { conv = this._newConv('AI 用药助手'); convs.push(conv) }
      conv.messages.push({ id: 'm_' + Date.now() + '_u', role: 'user', content: text })
      if (conv.messages.filter(m => m.role === 'user').length === 1) conv.title = text.slice(0, 12)
      this.setData({ convList: convs, draft: '', thinking: true })
      this._persistConvs()
      this._syncConv(conv.id)

      // 2) TODO: 接入真实 AI 接口，把 selected 档案作为上下文传后端。示例：
      //    const ctx = this.data.selected
      //    api.askAI({ question: text, profileId: ctx ? ctx.id : null,
      //                profile: ctx }).then(reply => appendAi(reply))
      //    注意：4xx 不重试、5xx 最多重试 3 次，错误映射为可读文案。
      const selected = this.data.selected
      const convId = conv.id
      setTimeout(() => {
        const reply = this._mockReply(text, selected)
        const list = this.data.convList.map(c => ({
          id: c.id, title: c.title, messages: (c.messages || []).slice()
        }))
        const target = list.find(c => c.id === convId)
        if (!target) { this.setData({ thinking: false }); return }
        target.messages.push({ id: 'm_' + Date.now() + '_a', role: 'ai', content: reply })
        this.setData({ convList: list, thinking: false })
        this._persistConvs()
        this._syncConv(convId)
      }, 700)
    },

    // 桩函数：模拟 AI 回复，接入真实接口后删除
    _mockReply(text, selected) {
      const who = selected
        ? '根据已选档案「' + selected.name + '」的授权资料（' + (selected.plan || '用药计划') + '）'
        : '当前未选择档案，仅作通用说明'
      return who + '：\n关于「' + text.slice(0, 20) + '」，请遵医嘱按时服药，如有不适及时联系医生。\n（前端桩回复，待接入真实 AI 接口。）'
    },

    onVoice() {
      // TODO: 接入语音输入（录音 + 后端转写），可复用项目的 ai-composer/voice.js
      wx.showToast && wx.showToast({ title: '语音输入待接入', icon: 'none' })
    },

    onCamera() {
      // TODO: 接入拍照/相册识别，作为问答附件
      wx.showToast && wx.showToast({ title: '拍照识别待接入', icon: 'none' })
    }
  }
})
