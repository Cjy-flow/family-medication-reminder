const api = require('../../utils/api')
const { createReplySpeech } = require('../../utils/reply-speech')
const tabBar = require('../../utils/tab-bar')
const media = require('../../utils/ai-media')
const floating = require('../../utils/ai-float')
const { getBaseUrl } = require('../../utils/config')

const app = getApp()
let seq = 0

const QUICK = [
  { key: 'today', icon: 'clock', text: '今天我需要吃哪些药？' },
  { key: 'source', icon: 'doc', text: '这条提醒来自哪里？' },
  { key: 'recent', icon: 'list', text: '最近的服药记录有哪些？' }
]

const CARE_QUICK = [
  { key: 'today', icon: 'clock', text: '今天有哪些用药安排？' },
  { key: 'source', icon: 'doc', text: '这些用药计划来自哪里？' },
  { key: 'plans', icon: 'list', text: '正在执行的用药计划有哪些？' }
]

// 与问答接口的读取条件一致。代录计划权限不参与问答，提问时服务端会再次鉴权。
function chatProfiles(me, profiles) {
  const options = new Map()
  const canRead = (codes) => Array.isArray(codes) && codes.includes('VIEW_PROFILE') && codes.includes('VIEW_REMINDERS')
  // 只决定同一个 profile_id 的显示身份，不合并授权码或同名档案。
  const priority = { '本人': 3, '我维护': 2, '家人授权': 1 }
  const add = (id, name, role, type) => {
    if (!id) return
    const previous = options.get(id)
    if (previous && priority[previous.role] >= priority[role]) return
    const displayName = name || '用药档案'
    const personal = role === '本人'
    const kind = !personal ? '照护型档案' : type === 'DEPENDENT' ? '被照护型档案'
      : type === 'SELF' ? (personal ? '我的本人档案' : '家属的本人档案') : '用药档案'
    options.set(id, { id, displayName, role, personal, kind, shortId: id.slice(-6),
      label: displayName + ' · ' + role })
  }
  for (const p of profiles) {
    if (p.status !== 'ACTIVE') continue
    const name = p.displayName || p.personName
    if (p.isOwner) add(p.id, name, '本人', p.profileType)
    else if (me.id && p.primaryContactUserId === me.id) add(p.id, name, '我维护', p.profileType)
    else if (canRead(p.authorizations)) add(p.id, name, '家人授权', p.profileType)
  }
  return Array.from(options.values())
}

/** 把 AI 回复按空行/换行拆成可长按的段落 */
function splitParagraphs(content) {
  let display = String(content || '')
  // 仅在完整中文句末增加段落，不改模型原文、剂量、引用或朗读内容。
  if (require('../../utils/care-mode').current().enabled) display = display.replace(/([。！？])(?=[^\n])/g, '$1\n')
  return display
    .split(/\r?\n+/)
    .map((s) => s.trim())
    .filter(Boolean)
    .map((text, index) => ({ key: 'p' + index, text }))
}

function decorateAssistant(message) {
  return Object.assign({}, message, {
    paragraphs: splitParagraphs(message.content),
    selectingKey: message.selectingKey || ''
  })
}

/** 悬浮菜单锚点：跟随长按位置，同时保证不出屏幕 */
function paragraphMenuPosition(x, y) {
  let info = {}
  try { if (wx.getWindowInfo) info = wx.getWindowInfo() || {} } catch (_) {}
  if (!info.windowWidth) {
    try { info = wx.getSystemInfoSync() || {} } catch (_) { info = {} }
  }
  const width = info.windowWidth || 375
  const height = info.windowHeight || 667
  const menuWidth = 212
  const menuHeight = 46
  const tx = Number.isFinite(x) ? x : width / 2
  const ty = Number.isFinite(y) ? y : height / 2
  return {
    left: Math.round(Math.max(10, Math.min(width - menuWidth - 10, tx - menuWidth / 2))),
    top: Math.round(Math.max(60, Math.min(height - menuHeight - 30, ty - menuHeight - 16)))
  }
}

const GROUP_ORDER = ['置顶', '今天', '昨天', '更早']

const pad2 = (n) => (n < 10 ? '0' + n : String(n))

/** 后端返回的是不带时区的 "yyyy-MM-ddTHH:mm:ss"；按本地时间解析，避免 iOS 对格式挑剔 */
function parseTime(value) {
  if (!value) return null
  const m = String(value).match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2}))?/)
  if (!m) return null
  return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5]), Number(m[6] || 0))
}

function dateTimeText(d) {
  if (!d) return ''
  return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate())
    + ' ' + pad2(d.getHours()) + ':' + pad2(d.getMinutes())
}

function groupLabel(d) {
  if (!d) return '更早'
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  const day = new Date(d.getFullYear(), d.getMonth(), d.getDate())
  const diff = Math.round((today.getTime() - day.getTime()) / 86400000)
  if (diff <= 0) return '今天'
  if (diff === 1) return '昨天'
  return '更早'
}

function buildGroups(items) {
  const map = {}
  items.forEach((item) => {
    const key = item.group
    if (!map[key]) map[key] = []
    map[key].push(item)
  })
  return GROUP_ORDER
    .filter((key) => map[key] && map[key].length)
    .map((key) => ({ name: key, items: map[key] }))
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    // 'chat'：智能问答；'assistant'：计划录入助手（同一个页面内切换，不 push 新页面）
    mode: 'chat',
    navStatusHeight: 0,
    navRowHeight: 44,
    showBack: false,
    profileName: '',
    profileRole: '',
    profileOptions: [],
    profilePickerOpen: false,
    selectedProfileId: '',
    profileLoading: true,
    profileError: false,
    caring: false,
    avatarChar: '我',
    messages: [],
    speakingId: '',
    // 右上角喇叭：自动朗读 AI 回复（与设置页、悬浮窗共用同一开关）
    autoSpeak: true,
    // 长按某段 AI 回复后弹出的悬浮菜单
    paraMenu: null,
    quick: QUICK,
    question: '',
    sending: false,
    conversationId: '',
    scrollTo: '',

    historyOpen: false,
    historyLoading: false,
    groups: [],
    managing: false,
    selectedCount: 0,

    voiceMode: false,
    recording: false,
    uploading: false,
    transcribing: false,

    attachment: null,
    // 底部输入条右侧「+」展开的更多操作
    moreOpen: false
  },

  onLoad() {
    this.setupNavBar()
    this.chatProfileId = null
    this.profileSeq = 0
    this.flatConversations = []
    this.imageCache = {}
    // 每次提问/切换对话分配一个序号；迟到的回答只认最后一次请求
    this.requestSeq = 0
    this.longPressedAt = 0
    this.replySpeech = createReplySpeech(speakingId => this.setData({ speakingId }),
      title => wx.showToast({ title, icon: 'none' }))
    this.stopReplySpeech = () => this.replySpeech.stop()
    this.setData({ autoSpeak: floating.autoSpeak() })
    if (this.unsubscribeSpeech) this.unsubscribeSpeech()
    this.unsubscribeSpeech = floating.subscribeSpeech((value) => this.setData({ autoSpeak: !!value }))
  },

  /** 自定义蓝色导航栏尺寸：状态栏 + 与胶囊等高的标题行 */
  setupNavBar() {
    let info = {}
    let capsule = null
    try { info = wx.getWindowInfo ? wx.getWindowInfo() : wx.getSystemInfoSync() } catch (_) { info = {} }
    try { capsule = wx.getMenuButtonBoundingClientRect ? wx.getMenuButtonBoundingClientRect() : null } catch (_) { capsule = null }
    const statusBarHeight = info.statusBarHeight || 0
    const rowHeight = capsule && capsule.height
      ? Math.max(44, (capsule.top - statusBarHeight) * 2 + capsule.height)
      : 44
    this.setData({ navStatusHeight: statusBarHeight, navRowHeight: rowHeight })
  },

  onShow() {
    if (!app.requireSession()) return
    this.replyPageVisible = true
    app.stopAiSpeech = this.stopReplySpeech
    this.setData({ autoSpeak: floating.autoSpeak() })
    tabBar.sync(this, 2, false)
    if (media.returning(this)) return
    this.loadAccount()

    /*
     * 从「档案详情 → 录入用药计划」进来：tabBar 页不能带 query 参数，
     * 用一次性标记交接。读完立刻清掉，避免下次切回 AI 页又被拉进助手模式。
     */
    const aiEntryMode = app.globalData.aiEntryMode || ''
    const fromReminder = aiEntryMode === 'assistant' && !!app.globalData.aiEntryFromReminder
    app.globalData.aiEntryFromReminder = false
    if (aiEntryMode === 'chat') {
      app.globalData.aiEntryMode = ''
      this.switchToChat()
    }
    const pendingQuestion = app.globalData.aiPendingQuestion || ''
    if (pendingQuestion) {
      app.globalData.aiPendingQuestion = ''
      this.switchToChat()
      this.setData({ question: pendingQuestion, voiceMode: false })
      wx.showToast({ title: '已转成文字，请核对后发送', icon: 'none' })
    }
    if (aiEntryMode === 'assistant') {
      app.globalData.aiEntryMode = ''
      const careTarget = app.globalData.carePlanTarget || ''
      app.globalData.carePlanTarget = ''
      const publication = app.globalData.planPublication
      app.globalData.planPublication = null
      this.setData({ showBack: fromReminder })
      this.openAssistant(publication ? '' : careTarget)
      if (publication) this.beginPublication(publication, 0)
    } else if (this.data.showBack) {
      this.setData({ showBack: false })
    }
    if (aiEntryMode !== 'assistant' || !fromReminder) app.globalData.aiBackTo = ''
    /*
     * 从「我的用药计划 → 待核对草稿」进来：切到助手后把草稿恢复成可编辑状态。
     * 组件可能这次才首次渲染，所以要等它挂载后再交棒（见 resumeDraftInAssistant）。
     */
    const draftId = app.globalData.pendingDraftId || ''
    if (draftId) {
      app.globalData.pendingDraftId = ''
      this.openAssistant()
      this.resumeDraftInAssistant(draftId, 0)
    }
  },

  onHide() {
    this.replyPageVisible = false
    if (this.data.profilePickerOpen) this.closeProfilePicker()
    if (this.data.paraMenu) this.setData({ paraMenu: null })
    if (this.replySpeech) this.replySpeech.stop()
    media.hide(this)
    if (this.data.historyOpen) this.closeHistory()
  },

  onUnload() {
    this.replyPageVisible = false
    if (this.unsubscribeSpeech) { this.unsubscribeSpeech(); this.unsubscribeSpeech = null }
    if (this.replySpeech) this.replySpeech.stop()
    if (app.stopAiSpeech === this.stopReplySpeech) delete app.stopAiSpeech
    this.profileSeq += 1
    this.requestSeq += 1
    this.resetComposer()
    this.setTabHidden(false)
  },

  /* ---------- 账号与档案 ---------- */

  loadAccount() {
    const seq = ++this.profileSeq
    this.setData({ profileLoading: true, profileError: false })
    // 档案接口按当前账号和来源关系隐藏已转交的副本，并已包含其余授权档案。
    // 家庭关系仍指向接收人的本人档案，不能再把关系行追加进问答选择器。
    return Promise.all([api.getMe(), api.listProfiles()])
      .then(([me, profiles]) => {
        if (seq !== this.profileSeq) return
        const options = chatProfiles(me, profiles || [])
        const previous = options.find((p) => p.id === this.chatProfileId)
        const current = previous || options.find((p) => p.id === me.currentProfileId)
          || options.find((p) => p.personal) || options[0]
        if (this.chatProfileId && !previous) {
          wx.showToast({ title: '原问答档案已不可用，请核对当前档案', icon: 'none' })
        }
        this.applyChatProfile(current)
        this.setData({
          profileOptions: options,
          profileLoading: false
        })
      })
      .catch(() => {
        if (seq === this.profileSeq) this.setData({ profileLoading: false, profileError: true })
      })
  },

  // 只切换智能问答，不改首页、本人提醒或计划录入助手的目标。
  applyChatProfile(profile) {
    const id = profile ? profile.id : ''
    if (this.chatProfileId !== null && id !== this.chatProfileId) this.newChat()
    this.chatProfileId = id
    const caring = !!profile && !profile.personal
    this.setData({
      selectedProfileId: id,
      profileName: profile ? profile.displayName : '',
      profileRole: (profile && profile.role) || '',
      avatarChar: profile ? profile.displayName.slice(0, 1) : '我',
      caring,
      quick: caring ? CARE_QUICK : QUICK
    })
  },

  openProfilePicker() {
    if (!this.profilesReady() || this.data.profileOptions.length < 2) return
    if (wx.hideKeyboard) wx.hideKeyboard()
    this.setTabHidden(true)
    this.setData({ profilePickerOpen: true, moreOpen: false })
  },

  closeProfilePicker() {
    this.setData({ profilePickerOpen: false })
    this.setTabHidden(false)
  },

  chooseProfile(e) {
    const id = e.currentTarget.dataset.profileId
    this.closeProfilePicker()
    if (!this.profilesReady() || id === this.chatProfileId) return
    const target = this.data.profileOptions.find(p => p.id === id)
    if (!target) return
    this.applyChatProfile(target)
    wx.showToast({ title: '已切换到' + target.kind, icon: 'none' })
  },

  profilesReady() {
    if (!this.data.profileLoading && !this.data.profileError) return true
    wx.showToast({ title: this.data.profileError ? '请先重试加载问答档案' : '正在加载问答档案，请稍候', icon: 'none' })
    return false
  },

  /* ---------- 消息 ---------- */

  onDraft(e) {
    const patch = e.detail
    if (patch.attachment) this.imageCache[patch.attachment.id] = patch.attachment.path
    if (patch.recording && this.replySpeech) this.replySpeech.stop()
    this.setData(patch)
  },
  onComposerSubmit(e) { this.submit(e.detail.text) },
  onComposerMenu(e) {
    this.setTabHidden(e.detail.open)
    this.setData({ moreOpen: e.detail.open })
  },
  onComposerAction(e) {
    const key = e.detail.key
    if (key === 'assistant') this.openAssistant()
    else if (key === 'history') this.openHistory()
    else if (key === 'new') this.newChat()
  },
  resetComposer() {
    const composer = this.selectComponent && this.selectComponent('#composer')
    if (composer) composer.reset()
    this.setData({ recording: false, transcribing: false, uploading: false, moreOpen: false, paraMenu: null })
  },

  useQuick(e) {
    this.submit(e.currentTarget.dataset.text)
  },

  submit(textArg) {
    const text = (typeof textArg === 'string' ? textArg : this.data.question || '').trim()
    const attachment = this.data.attachment
    if (this.data.sending || this.data.recording || this.data.transcribing || this.data.uploading || !this.profilesReady()) return
    if (!text && !attachment) {
      wx.showToast({ title: '先说说你想查什么', icon: 'none' })
      return
    }

    const userMsg = {
      id: 'm' + ++seq,
      role: 'user',
      content: text,
      citations: [],
      imageId: attachment ? attachment.id : '',
      imagePath: attachment ? attachment.path : ''
    }
    const loadingMsg = {
      id: 'm' + ++seq,
      role: 'assistant',
      content: '正在检索已授权的药品资料…',
      citations: [],
      loading: true
    }

    if (this.data.moreOpen) this.setTabHidden(false)
    this.setData({
      messages: this.data.messages.concat([userMsg, loadingMsg]),
      question: '',
      attachment: null,
      sending: true,
      voiceMode: false,
      moreOpen: false,
      paraMenu: null,
      scrollTo: 'msg-' + loadingMsg.id
    })

    const requestId = ++this.requestSeq

    const focus = require('../../utils/speech-focus')
    const speakAt = this.data.autoSpeak ? focus.version() : -1
    api.askAi({
      question: text,
      profileId: this.chatProfileId || undefined,
      conversationId: this.data.conversationId || undefined,
      imageId: attachment ? attachment.id : undefined
    })
      .then((res) => {
        if (requestId !== this.requestSeq) return
        if (res && res.conversationId) this.setData({ conversationId: res.conversationId })
        this.replace(loadingMsg.id, {
          id: loadingMsg.id,
          role: 'assistant',
          content: (res && res.answer) || '这次没有生成回答。',
          refusal: !!(res && res.refusal),
          refusalReason: (res && res.refusalReason) || '',
          citations: (res && res.citations) || [],
          citationsOpen: false
        })
        // 自动朗读开启时，AI 刚一生成完回复就开始朗读整段内容
        if (res && res.answer && this.replyPageVisible && this.data.mode === 'chat'
          && this.data.autoSpeak && speakAt === focus.version()) {
          this.replySpeech.play(loadingMsg.id, res.answer)
        }
        if (res && res.refusalReason === 'NOT_AUTHORIZED') this.loadAccount()
      })
      .catch((err) => {
        if (requestId !== this.requestSeq) return
        const raw = err && err.message ? String(err.message) : ''
        const friendly = raw && !/request:fail|timeout|登录已过期|连不上后端/.test(raw)
          ? raw
          : '这次没有连上问答服务。请确认后端已启动，或稍后再试。'
        this.replace(loadingMsg.id, {
          id: loadingMsg.id,
          role: 'assistant',
          content: friendly,
          speechUnavailable: true,
          citations: [],
          citationsOpen: false
        })
      })
      .then(() => {
        if (requestId === this.requestSeq) this.setData({ sending: false })
      })
  },

  toggleReplySpeech(e) {
    const id = e.currentTarget.dataset.id
    if (String(this.data.speakingId) === String(id)) {
      this.replySpeech.stop()
      return
    }
    const message = this.data.messages.find(item => String(item.id) === String(id))
    if (message && message.role === 'assistant' && !message.loading && message.content) {
      this.replySpeech.play(message.id, message.content)
    }
  },

  replace(id, next) {
    const message = next && next.role === 'assistant' && next.content ? decorateAssistant(next) : next
    this.setData({
      messages: this.data.messages.map((m) => (m.id === id ? message : m)),
      scrollTo: 'msg-' + id
    })
  },

  /* ---------- 右上角喇叭：自动朗读 ---------- */

  toggleAutoSpeak() {
    const next = !this.data.autoSpeak
    try { floating.setAutoSpeak(next) } catch (_) {}
    this.setData({ autoSpeak: next })
    wx.showToast({ title: next ? '已开启自动朗读' : '已关闭自动朗读', icon: 'none' })
  },

  /* ---------- 段落长按悬浮菜单：朗读 / 复制 / 追问 / 选择文字 ---------- */

  onBodyScroll() {
    if (this.data.paraMenu) this.setData({ paraMenu: null })
  },

  closeParaMenu() {
    if (this.data.paraMenu) this.setData({ paraMenu: null })
  },

  // 退出「选择文字」高亮，恢复长按弹自定义菜单
  onParagraphTap(e) {
    const msgId = e.currentTarget.dataset.msgId
    const message = this.data.messages.find(m => String(m.id) === String(msgId))
    if (!message || !message.selectingKey) return
    this.setData({
      messages: this.data.messages.map(m => (
        String(m.id) === String(msgId) ? Object.assign({}, m, { selectingKey: '' }) : m
      ))
    })
  },

  onParagraphLongPress(e) {
    const ds = e.currentTarget.dataset
    const message = this.data.messages.find(m => String(m.id) === String(ds.msgId))
    if (!message || message.role !== 'assistant' || message.loading) return
    const index = Number(ds.index)
    const paragraph = (message.paragraphs || [])[index]
    if (!paragraph) return
    // 该段已经进入「选择文字」模式：交给系统原生的文字选择，不再弹自定义菜单
    if (message.selectingKey === paragraph.key) return
    const touch = (e.touches && e.touches[0]) || (e.changedTouches && e.changedTouches[0]) || e.detail || {}
    const pos = paragraphMenuPosition(
      Number.isFinite(touch.clientX) ? touch.clientX : touch.x,
      Number.isFinite(touch.clientY) ? touch.clientY : touch.y
    )
    if (wx.vibrateShort) wx.vibrateShort({ type: 'light' })
    // 长按其他段落时清掉旧的选择文字高亮
    const messages = this.data.messages.map(m => (
      m.selectingKey ? Object.assign({}, m, { selectingKey: '' }) : m
    ))
    this.setData({
      messages,
      paraMenu: {
        msgId: message.id,
        index,
        paraKey: paragraph.key,
        text: paragraph.text,
        speechUnavailable: !!message.speechUnavailable,
        left: pos.left,
        top: pos.top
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
      // 每次都从头朗读这一段；正在播其他内容时自动切换，可反复点击重听
      this.replySpeech.play('p:' + menu.msgId + ':' + menu.index, menu.text)
      return
    }
    if (action === 'copy') {
      this.setData({ paraMenu: null })
      wx.setClipboardData({ data: menu.text })
      return
    }
    if (action === 'followup') {
      const quote = menu.text.length > 60 ? menu.text.slice(0, 60) + '…' : menu.text
      if (this.replySpeech) this.replySpeech.stop()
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
  },

  // 资料来源默认折叠；每条回答各自记忆展开状态，互不影响
  toggleCitations(e) {
    const id = e.currentTarget.dataset.id
    const index = this.data.messages.findIndex((m) => String(m.id) === String(id))
    if (index < 0) return
    this.setData({
      ['messages[' + index + '].citationsOpen']: !this.data.messages[index].citationsOpen
    })
  },

  copyAnswer(e) {
    wx.setClipboardData({ data: e.currentTarget.dataset.content })
  },

  previewImage(e) { media.preview(e.currentTarget.dataset.src) },

  /**
   * 历史消息里的图片需要带 Bearer 才能读，<image> 不能自定义请求头，
   * 所以先用 wx.downloadFile 换成临时文件，再把临时路径挂到消息上。
   */
  hydrateImages(messages) {
    const session = app.requireSession()
    if (!session) return
    messages.forEach((message, index) => {
      if (!message.imageId) return
      const cached = this.imageCache[message.imageId]
      if (cached) {
        this.setData({ ['messages[' + index + '].imagePath']: cached })
        return
      }
      wx.downloadFile({
        url: getBaseUrl() + '/ai/images/' + encodeURIComponent(message.imageId),
        header: { Authorization: 'Bearer ' + session.token },
        success: (res) => {
          if (app.getSession() !== session) return
          if (res.statusCode === 401) {
            app.redirectToLogin()
            return
          }
          if (res.statusCode !== 200 || !res.tempFilePath) return
          this.imageCache[message.imageId] = res.tempFilePath
          const current = this.data.messages[index]
          if (current && current.id === message.id) {
            this.setData({ ['messages[' + index + '].imagePath']: res.tempFilePath })
          }
        }
      })
    })
  },

  /* ---------- 历史对话 ---------- */

  openHistory() {
    if (!this.profilesReady()) return
    this.resetComposer()
    this.setData({ historyOpen: true, managing: false, groups: [], paraMenu: null })
    this.setTabHidden(true)
    this.loadConversations(false)
  },

  closeHistory() {
    this.setData({ historyOpen: false, managing: false, selectedCount: 0 })
    this.setTabHidden(false)
  },

  onFloatLayout: require('../../utils/ai-float').onFloatLayout,

  setTabHidden(hidden) {
    tabBar.sync(this, undefined, hidden)
  },

  loadConversations(silent) {
    const requestId = this.requestSeq
    if (!silent) this.setData({ historyLoading: true })
    api.listAiConversations()
      .then((list) => {
        if (requestId !== this.requestSeq) return
        const labels = new Map(this.data.profileOptions.map((p) => [p.id, p.label]))
        this.flatConversations = (list || []).filter((item) => labels.has(item.profileId)).map((item) => {
          const at = parseTime(item.createdAt)
          return {
            id: item.id,
            title: item.title || '新对话',
            profileLabel: labels.get(item.profileId),
            group: item.pinned ? '置顶' : groupLabel(at),
            dateText: dateTimeText(at),
            countText: (item.messageCount || 0) + ' 条',
            pinned: !!item.pinned,
            checked: false
          }
        })
        this.setData({
          groups: buildGroups(this.flatConversations),
          historyLoading: false,
          selectedCount: 0
        })
      })
      .catch(() => this.setData({ historyLoading: false }))
  },

  onConversationTap(e) {
    // 长按菜单关闭后系统还可能补发一次 tap，别让它顺手打开对话
    if (Date.now() - this.longPressedAt < 700) return
    const id = e.currentTarget.dataset.id
    if (this.data.managing) {
      this.toggleChecked(id)
      return
    }
    if (this.data.sending) {
      wx.showToast({ title: '正在等待回答，请稍候', icon: 'none' })
      return
    }
    this.openConversation(id)
  },

  openConversation(id) {
    if (!this.profilesReady()) return
    require('../../utils/speech-focus').stop()
    const requestId = ++this.requestSeq
    wx.showLoading({ title: '加载对话…', mask: true })
    api.getAiConversation(id)
      .then((detail) => {
        wx.hideLoading()
        if (requestId !== this.requestSeq) return
        const profile = this.data.profileOptions.find((p) => p.id === detail.profileId)
        if (!profile) {
          wx.showToast({ title: '该对话的档案已不可用', icon: 'none' })
          return
        }
        this.applyChatProfile(profile)
        if (this.replySpeech) this.replySpeech.stop()
        const messages = (detail.messages || []).map((m) => {
          const message = {
            id: m.id,
            role: String(m.role || '').toLowerCase(),
            content: m.content || '',
            refusal: !!m.refusalReason,
            refusalReason: m.refusalReason || '',
            citations: m.citations || [],
            citationsOpen: false,
            imageId: m.imageId || '',
            imagePath: '',
            loading: false,
            selectingKey: ''
          }
          return message.role === 'assistant' && message.content ? decorateAssistant(message) : message
        })
        this.setData({
          messages,
          conversationId: detail.id,
          question: '',
          attachment: null,
          voiceMode: false,
          sending: false,
          paraMenu: null,
          scrollTo: messages.length ? 'msg-' + messages[messages.length - 1].id : ''
        })
        this.closeHistory()
        this.hydrateImages(messages)
      })
      .catch(() => wx.hideLoading())
  },

  newChat() {
    require('../../utils/speech-focus').stop()
    if (this.replySpeech) this.replySpeech.stop()
    // 清空的同时让仍在路上的回答失效，避免它回填到新对话里
    this.requestSeq += 1
    this.resetComposer()
    this.setData({
      messages: [],
      conversationId: '',
      question: '',
      attachment: null,
      voiceMode: false,
      transcribing: false,
      sending: false,
      paraMenu: null,
      scrollTo: ''
    })
    if (this.data.historyOpen) this.closeHistory()
  },

  /* ---------- 模式切换 ---------- */

  /** 计划录入助手在本页内切换：不 push 新页面，也不覆盖底部标签栏 */
  openAssistant(careTarget) {
    if (typeof careTarget === 'string' && careTarget) {
      const assistant = this.selectComponent && this.selectComponent('#assistant')
      if (assistant && assistant.enterProfile) assistant.enterProfile(careTarget)
      else this.setData({ careTarget })
    } else if (this.data.careTarget) {
      this.setData({ careTarget: '' })
    }
    if (this.data.mode === 'assistant') return
    if (this.replySpeech) this.replySpeech.stop()
    this.resetComposer()
    if (this.data.historyOpen) this.closeHistory()
    this.setTabHidden(false)
    if (wx.hideKeyboard) wx.hideKeyboard()
    this.setData({ mode: 'assistant', voiceMode: false, moreOpen: false, paraMenu: null })
    wx.setNavigationBarTitle({ title: '计划录入助手' })
  },

  /**
   * 把「继续编辑某份草稿」交给助手组件。
   *
   * 首次切到助手时组件还没挂载，selectComponent 会返回 null；
   * 轮询几次等它出现，比在页面里猜渲染时机可靠。
   */
  beginPublication(publication, attempt) {
    const assistant = this.selectComponent('#assistant')
    if (assistant) return assistant.beginPublication(publication)
    if (attempt < 12) return setTimeout(() => this.beginPublication(publication, attempt + 1), 60)
    wx.showToast({ title: '录入助手未就绪，请从原计划重试', icon: 'none' })
  },

  resumeDraftInAssistant(id, attempt) {
    const assistant = this.selectComponent('#assistant')
    if (assistant && typeof assistant.resumeDraftById === 'function') {
      assistant.resumeDraftById(id)
      return
    }
    if (attempt < 12) {
      setTimeout(() => this.resumeDraftInAssistant(id, attempt + 1), 60)
    }
  },

  onNavBack() {
    if (!this.data.showBack || this.data.mode !== 'assistant') return
    const assistant = this.selectComponent('#assistant')
    if (assistant && typeof assistant.goBack === 'function') assistant.goBack()
    else this.leaveAssistant()
  },

  leaveAssistant() {
    const target = app.globalData.aiBackTo || '/pages/reminders/reminders'
    app.globalData.aiBackTo = ''
    app.globalData.aiEntryFromReminder = false
    this.setData({ showBack: false })
    wx.switchTab({ url: target })
  },

  switchToChat() {
    app.globalData.aiBackTo = ''
    app.globalData.aiEntryFromReminder = false
    if (this.data.mode === 'chat') {
      if (this.data.showBack) this.setData({ showBack: false })
      return
    }
    this.setData({ mode: 'chat', keepAssistant: this.data.care.enabled, showBack: false })
    wx.setNavigationBarTitle({ title: '智能问答' })
    this.setTabHidden(false)
  },

  openPlanList: require('../../utils/open-plan-list'),

  /* ---------- 管理 ---------- */

  toggleManage() {
    const next = !this.data.managing
    this.flatConversations.forEach((item) => { item.checked = false })
    this.setData({
      managing: next,
      selectedCount: 0,
      groups: buildGroups(this.flatConversations)
    })
  },

  toggleChecked(id) {
    const item = this.flatConversations.find((c) => c.id === id)
    if (!item) return
    item.checked = !item.checked
    const count = this.flatConversations.filter((c) => c.checked).length
    this.setData({ groups: buildGroups(this.flatConversations), selectedCount: count })
  },

  deleteSelected() {
    const ids = this.flatConversations.filter((item) => item.checked).map((item) => item.id)
    if (!ids.length) {
      wx.showToast({ title: '先选择要删除的对话', icon: 'none' })
      return
    }
    this.confirmDelete(ids)
  },

  confirmDelete(ids) {
    wx.showModal({
      title: '删除对话',
      content: '将永久删除选中的 ' + ids.length + ' 段对话，删除后无法恢复。',
      confirmText: '删除',
      confirmColor: '#e5484d',
      success: (res) => {
        if (!res.confirm) return
        api.deleteAiConversations(ids)
          .then((result) => {
            const deleted = (result && result.deletedIds) || ids
            if (deleted.indexOf(this.data.conversationId) >= 0) this.newChat()
            if (this.flatConversations.length - deleted.length <= 0) {
              this.setData({ managing: false, selectedCount: 0 })
            }
            wx.showToast({ title: '已删除 ' + deleted.length + ' 段对话', icon: 'none' })
            this.loadConversations(true)
          })
          .catch(() => {})
      }
    })
  },

  onConversationLongPress(e) {
    if (this.data.managing) return
    this.longPressedAt = Date.now()
    const id = e.currentTarget.dataset.id
    const item = this.flatConversations.find((c) => c.id === id)
    if (!item) return
    wx.showActionSheet({
      itemList: ['重命名', item.pinned ? '取消置顶' : '置顶', '删除'],
      success: (res) => {
        if (res.tapIndex === 0) this.renameConversation(item)
        if (res.tapIndex === 1) this.togglePin(item)
        if (res.tapIndex === 2) this.confirmDelete([item.id])
      }
    })
  },

  renameConversation(item) {
    wx.showModal({
      title: '重命名对话',
      editable: true,
      placeholderText: '输入对话名称',
      content: item.title,
      success: (res) => {
        if (!res.confirm) return
        const title = String(res.content || '').trim()
        if (!title) {
          wx.showToast({ title: '名称不能为空', icon: 'none' })
          return
        }
        if (title.length > 60) {
          wx.showToast({ title: '名称不能超过 60 字', icon: 'none' })
          return
        }
        api.renameAiConversation(item.id, title)
          .then(() => this.loadConversations(true))
          .catch(() => {})
      }
    })
  },

  togglePin(item) {
    api.pinAiConversation(item.id, !item.pinned)
      .then(() => this.loadConversations(true))
      .catch(() => {})
  },

  /* ---------- 其他 ---------- */

  showSafety() {
    wx.showModal({
      title: '安全边界',
      content: '只检索你有权访问的用药档案、提醒与记录，回答会附可核对的资料来源。\n\n不会诊断、开方或调整剂量，也不会创建或修改任何用药计划；资料不足时会直接说明。',
      showCancel: false,
      confirmText: '知道了'
    })
  },

  noop() {}
})
