const api = require('../../utils/api')
const audio = require('../../utils/audio')
const recorderHub = require('../../utils/recorder')
const { getBaseUrl } = require('../../utils/config')

const app = getApp()
let seq = 0

const QUICK = [
  { key: 'today', icon: 'clock', text: '今天我需要吃哪些药？' },
  { key: 'source', icon: 'doc', text: '这条提醒来自哪里？' },
  { key: 'recent', icon: 'list', text: '最近的服药记录有哪些？' }
]

const GROUP_ORDER = ['置顶', '今天', '昨天', '更早']
const RECORD_SECONDS = 60
const CANCEL_DISTANCE = 60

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

Page({
  data: {
    // 'chat'：智能问答；'assistant'：计划录入助手（同一个页面内切换，不 push 新页面）
    mode: 'chat',
    profileName: '',
    avatarChar: '我',
    messages: [],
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
    recordCancel: false,
    recordSeconds: 0,
    transcribing: false,

    attachment: null
  },

  onLoad() {
    this.profiles = []
    this.flatConversations = []
    this.imageCache = {}
    this.recordTimer = null
    this.recordStartY = 0
    this.recordCancelled = false
    // 底层已 start、但还没收到 onStop/onError 时为 true，用来避免重复 start
    this.recordBusy = false
    // 授权弹窗期间用户已经松手，起录前要放弃
    this.pendingStop = false
    // 本视图是否真的发起过录音，用来认领 onStop
    this.recordArmed = false
    // 每次提问/切换对话分配一个序号；迟到的回答只认最后一次请求
    this.requestSeq = 0
    this.longPressedAt = 0
    this.setupRecorder()
  },

  onShow() {
    if (!wx.getStorageSync('token')) {
      wx.reLaunch({ url: '/pages/login/login' })
      return
    }
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      this.getTabBar().setData({ selected: 2, hidden: false })
    }
    this.loadAccount()

    /*
     * 从「档案详情 → 录入用药计划」进来：tabBar 页不能带 query 参数，
     * 用一次性标记交接。读完立刻清掉，避免下次切回 AI 页又被拉进助手模式。
     */
    if (app.globalData.aiEntryMode === 'assistant') {
      app.globalData.aiEntryMode = ''
      this.openAssistant()
    }
  },

  onHide() {
    this.abortRecording()
    if (this.data.historyOpen) this.closeHistory()
  },

  onUnload() {
    this.abortRecording()
    if (this.releaseRecorder) {
      this.releaseRecorder()
      this.releaseRecorder = null
    }
    this.setTabHidden(false)
  },

  /* ---------- 账号与档案 ---------- */

  loadAccount() {
    Promise.all([api.getMe(), api.listProfiles()])
      .then(([me, profiles]) => {
        this.profiles = profiles || []
        const wanted = app.globalData.profileId || (me && me.currentProfileId) || ''
        const current = this.profiles.find((p) => p.id === wanted) || this.profiles[0]
        if (current) app.globalData.profileId = current.id
        const name = current ? current.displayName : '尚未创建档案'
        const changed = this.lastProfileId && current && current.id !== this.lastProfileId
        this.lastProfileId = current ? current.id : ''
        if (changed && this.data.conversationId) this.newChat()
        this.setData({
          profileName: name,
          avatarChar: String(name || '我').slice(0, 1)
        })
      })
      .catch(() => {})
  },

  chooseProfile() {
    if (!this.profiles.length) {
      wx.showToast({ title: '还没有可用的用药档案', icon: 'none' })
      return
    }
    const names = this.profiles.slice(0, 6).map((p) => p.displayName)
    if (names.length === 1) {
      wx.showToast({ title: '当前只有一个档案', icon: 'none' })
      return
    }
    wx.showActionSheet({
      itemList: names,
      success: (res) => {
        const target = this.profiles[res.tapIndex]
        if (!target || target.id === app.globalData.profileId) return
        api.switchProfile(target.id)
          .then(() => {
            app.globalData.profileId = target.id
            this.setData({
              profileName: target.displayName,
              avatarChar: String(target.displayName || '我').slice(0, 1)
            })
            this.newChat()
            wx.showToast({ title: '已切换到 ' + target.displayName, icon: 'none' })
          })
          .catch(() => {})
      }
    })
  },

  /* ---------- 消息 ---------- */

  onInput(e) {
    this.setData({ question: e.detail.value })
  },

  useQuick(e) {
    this.submit(e.currentTarget.dataset.text)
  },

  submit(textArg) {
    const text = (typeof textArg === 'string' ? textArg : this.data.question || '').trim()
    const attachment = this.data.attachment
    if (this.data.sending || this.data.transcribing) return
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

    this.setData({
      messages: this.data.messages.concat([userMsg, loadingMsg]),
      question: '',
      attachment: null,
      sending: true,
      voiceMode: false,
      scrollTo: 'msg-' + loadingMsg.id
    })

    const requestId = ++this.requestSeq

    api.askAi({
      question: text,
      profileId: app.globalData.profileId || undefined,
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
          citations: (res && res.citations) || []
        })
        this.loadConversations(true)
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
          citations: []
        })
      })
      .then(() => {
        if (requestId === this.requestSeq) this.setData({ sending: false })
      })
  },

  replace(id, next) {
    this.setData({
      messages: this.data.messages.map((m) => (m.id === id ? next : m)),
      scrollTo: 'msg-' + id
    })
  },

  copyAnswer(e) {
    wx.setClipboardData({ data: e.currentTarget.dataset.content })
  },

  previewImage(e) {
    const src = e.currentTarget.dataset.src
    if (src) wx.previewImage({ current: src, urls: [src] })
  },

  /* ---------- 拍照 / 相册 ---------- */

  pickImage() {
    if (this.data.sending || this.data.transcribing) return
    wx.chooseMedia({
      count: 1,
      mediaType: ['image'],
      sourceType: ['camera', 'album'],
      sizeType: ['compressed'],
      success: (res) => {
        const file = res.tempFiles && res.tempFiles[0]
        if (!file) return
        if (file.size && file.size > 6 * 1024 * 1024) {
          wx.showToast({ title: '图片不能超过 6MB，请压缩后重试', icon: 'none' })
          return
        }
        wx.showLoading({ title: '上传图片…', mask: true })
        api.uploadAiImage(file.tempFilePath)
          .then((body) => {
            wx.hideLoading()
            if (!body || !body.id) throw new Error('上传未返回图片 id')
            this.imageCache[body.id] = file.tempFilePath
            this.setData({ attachment: { id: body.id, path: file.tempFilePath }, voiceMode: false })
          })
          .catch(() => wx.hideLoading())
      }
    })
  },

  removeAttachment() {
    this.setData({ attachment: null })
  },

  /**
   * 历史消息里的图片需要带 Bearer 才能读，<image> 不能自定义请求头，
   * 所以先用 wx.downloadFile 换成临时文件，再把临时路径挂到消息上。
   */
  hydrateImages(messages) {
    messages.forEach((message, index) => {
      if (!message.imageId) return
      const cached = this.imageCache[message.imageId]
      if (cached) {
        this.setData({ ['messages[' + index + '].imagePath']: cached })
        return
      }
      wx.downloadFile({
        url: getBaseUrl() + '/ai/images/' + encodeURIComponent(message.imageId),
        header: { Authorization: 'Bearer ' + wx.getStorageSync('token') },
        success: (res) => {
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
    this.setData({ historyOpen: true, managing: false })
    this.setTabHidden(true)
    this.loadConversations(false)
  },

  closeHistory() {
    this.setData({ historyOpen: false, managing: false, selectedCount: 0 })
    this.setTabHidden(false)
  },

  setTabHidden(hidden) {
    const bar = typeof this.getTabBar === 'function' ? this.getTabBar() : null
    if (bar) bar.setData({ hidden })
  },

  loadConversations(silent) {
    if (!silent) this.setData({ historyLoading: true })
    api.listAiConversations()
      .then((list) => {
        this.flatConversations = (list || []).map((item) => {
          const at = parseTime(item.createdAt)
          return {
            id: item.id,
            title: item.title || '新对话',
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
    wx.showLoading({ title: '加载对话…', mask: true })
    api.getAiConversation(id)
      .then((detail) => {
        wx.hideLoading()
        /*
         * 历史对话可能属于另一个档案。打开它就等于切换档案上下文，
         * 否则继续提问时后端会因 profileId 与对话不一致而返回 409。
         */
        if (detail.profileId && detail.profileId !== app.globalData.profileId) {
          app.globalData.profileId = detail.profileId
          this.lastProfileId = detail.profileId
          const profile = this.profiles.find((p) => p.id === detail.profileId)
          const name = profile ? profile.displayName : detail.profileName
          if (name) {
            this.setData({ profileName: name, avatarChar: String(name).slice(0, 1) })
          }
          api.switchProfile(detail.profileId).catch(() => {})
        }
        const messages = (detail.messages || []).map((m) => ({
          id: m.id,
          role: String(m.role || '').toLowerCase(),
          content: m.content || '',
          refusal: !!m.refusalReason,
          refusalReason: m.refusalReason || '',
          citations: m.citations || [],
          imageId: m.imageId || '',
          imagePath: '',
          loading: false
        }))
        this.setData({
          messages,
          conversationId: detail.id,
          question: '',
          attachment: null,
          voiceMode: false,
          sending: false,
          scrollTo: messages.length ? 'msg-' + messages[messages.length - 1].id : ''
        })
        this.closeHistory()
        this.hydrateImages(messages)
      })
      .catch(() => wx.hideLoading())
  },

  newChat() {
    // 清空的同时让仍在路上的回答失效，避免它回填到新对话里
    this.requestSeq += 1
    this.setData({
      messages: [],
      conversationId: '',
      question: '',
      attachment: null,
      voiceMode: false,
      sending: false,
      scrollTo: ''
    })
    if (this.data.historyOpen) this.closeHistory()
  },

  /* ---------- 模式切换 ---------- */

  /** 计划录入助手在本页内切换：不 push 新页面，也不覆盖底部标签栏 */
  openAssistant() {
    if (this.data.mode === 'assistant') return
    this.abortRecording()
    if (this.data.historyOpen) this.closeHistory()
    this.setTabHidden(false)
    if (wx.hideKeyboard) wx.hideKeyboard()
    this.setData({ mode: 'assistant', voiceMode: false })
    wx.setNavigationBarTitle({ title: '计划录入助手' })
  },

  switchToChat() {
    if (this.data.mode === 'chat') return
    this.setData({ mode: 'chat' })
    wx.setNavigationBarTitle({ title: '智能问答' })
    this.setTabHidden(false)
  },

  openPlanList(e) {
    const purpose = (e && e.detail && e.detail.purpose) || 'own'
    if (purpose === 'family') {
      wx.navigateTo({ url: '/pages/plan-code/plan-code' })
      return
    }
    // 计划列表是保存结果与开启提醒的落脚点，不再跳到以"今日待办"为主的提醒页
    wx.navigateTo({ url: '/pages/plan-list/plan-list' })
  },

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

  /* ---------- 语音输入 ---------- */

  setupRecorder() {
    if (!wx.getRecorderManager) return
    this.recorder = recorderHub.get()
    if (!this.recorder) return
    // 计划录入助手与问答页共用同一个 RecorderManager，交给 hub 按可见视图分发
    if (this.releaseRecorder) this.releaseRecorder()
    this.releaseRecorder = recorderHub.acquire({
      onStart: () => {
        this.recordBusy = true
      },
      onStop: (res) => this.afterRecord(res),
      onError: (err) => {
        this.clearRecordTimer()
        this.recordBusy = false
        this.recordArmed = false
        // onError 之后可能还会触发 onStop，标记为已取消，避免再弹一次"没有录到声音"
        this.recordCancelled = true
        this.setData({ recording: false, recordCancel: false })
        audio.showError(err)
      }
    })
  },

  toggleVoice() {
    if (this.data.recording) return
    if (this.data.transcribing) {
      wx.showToast({ title: '正在识别上一段语音…', icon: 'none' })
      return
    }
    this.setData({ voiceMode: !this.data.voiceMode })
  },

  startRecord(e) {
    if (!this.recorder) {
      wx.showToast({ title: '当前环境不支持录音', icon: 'none' })
      return
    }
    if (this.data.transcribing) return
    if (this.data.sending) {
      wx.showToast({ title: '正在等待回答，请稍候', icon: 'none' })
      return
    }
    const touch = e.touches && e.touches[0]
    this.recordStartY = touch ? touch.clientY : 0
    this.recordCancelled = false
    this.pendingStop = false
    this.setData({ recording: true, recordCancel: false, recordSeconds: 0 })
    this.startRecordTimer()

    audio.ensureRecordReady()
      .then(() => this.beginRecording(0))
      .catch(() => {
        this.clearRecordTimer()
        this.setData({ recording: false, recordCancel: false })
      })
  },

  beginRecording(retry) {
    // 手指在授权弹窗期间已经松开了，就不要再起录，否则会一直录到 60 秒
    if (this.pendingStop || !this.data.recording) {
      this.pendingStop = false
      this.clearRecordTimer()
      this.setData({ recording: false })
      return
    }
    if (this.recordBusy) {
      if (retry >= 2) {
        this.clearRecordTimer()
        this.setData({ recording: false })
        wx.showToast({ title: '麦克风被占用，请稍后再试', icon: 'none' })
        return
      }
      // 上一段还没收到 onStop，先停掉再重排一次
      try { this.recorder.stop() } catch (err) {}
      setTimeout(() => this.beginRecording(retry + 1), 320)
      return
    }

    this.recordBusy = true
    // 只有本视图真正 start 过，才认领随后的 onStop；避免切模式时把上一段录音算到自己头上
    this.recordArmed = true
    try {
      this.recorder.start(audio.recordOptions(RECORD_SECONDS * 1000))
    } catch (err) {
      this.recordArmed = false
      this.recordBusy = false
      this.clearRecordTimer()
      this.setData({ recording: false, recordCancel: false })
      audio.showError({ errMsg: (err && err.message) || 'start failed' })
    }
  },

  onRecordMove(e) {
    if (!this.data.recording) return
    const touch = e.touches && e.touches[0]
    if (!touch) return
    const cancel = this.recordStartY - touch.clientY > CANCEL_DISTANCE
    if (cancel !== this.data.recordCancel) this.setData({ recordCancel: cancel })
  },

  stopRecord() {
    if (!this.data.recording) return
    this.recordCancelled = this.data.recordCancel
    this.pendingStop = true
    this.setData({ recording: false, recordCancel: false })
    this.clearRecordTimer()
    try {
      this.recorder.stop()
    } catch (e) {
      // 已经开始自动停止时再调用 stop 会抛错，忽略即可
    }
  },

  cancelRecord() {
    if (!this.data.recording) return
    this.recordCancelled = true
    this.pendingStop = true
    this.setData({ recording: false, recordCancel: false })
    this.clearRecordTimer()
    try {
      this.recorder.stop()
    } catch (e) {}
  },

  abortRecording() {
    this.clearRecordTimer()
    if (!this.data.recording) return
    this.recordCancelled = true
    this.pendingStop = true
    this.setData({ recording: false, recordCancel: false, recordSeconds: 0 })
    try {
      this.recorder.stop()
    } catch (e) {}
  },

  startRecordTimer() {
    this.clearRecordTimer()
    this.recordTimer = setInterval(() => {
      this.setData({ recordSeconds: Math.min(this.data.recordSeconds + 1, RECORD_SECONDS) })
    }, 1000)
  },

  clearRecordTimer() {
    if (this.recordTimer) {
      clearInterval(this.recordTimer)
      this.recordTimer = null
    }
  },

  afterRecord(res) {
    if (!this.recordArmed) return
    this.recordArmed = false
    this.clearRecordTimer()
    this.recordBusy = false
    const cancelled = this.recordCancelled
    this.recordCancelled = false
    this.setData({ recording: false, recordCancel: false })
    if (cancelled) return
    if (!res || !res.tempFilePath) {
      wx.showToast({ title: '没有录到声音，请重试', icon: 'none' })
      return
    }
    if (res.duration && res.duration < 600) {
      wx.showToast({ title: '说话时间太短', icon: 'none' })
      return
    }
    if (res.fileSize && res.fileSize > 8 * 1024 * 1024) {
      wx.showToast({ title: '录音太大，请缩短到 60 秒以内', icon: 'none' })
      return
    }
    this.prepareAudio(res.tempFilePath)
  },

  /** 裸 PCM 补 WAV 头后再上传；已经是 WAV 就直接用 */
  prepareAudio(filePath) {
    audio.toWav(filePath).then((result) => {
      // EBML(webm)：开发者工具基于 Chromium，format 被忽略，后端不收这种容器
      if (result.kind === 'webm') {
        wx.showToast({ title: '开发者工具不支持录音，请用手机预览', icon: 'none', duration: 2600 })
        return
      }
      this.transcribe(result.path)
    })
  },

  transcribe(filePath) {
    this.setData({ transcribing: true })
    wx.showLoading({ title: '正在转成文字', mask: true })
    api.transcribeAudio(filePath)
      .then((res) => {
        wx.hideLoading()
        const text = String((res && res.text) || '').trim()
        this.setData({ transcribing: false })
        if (!text) {
          wx.showToast({ title: '没有听清，请再说一次', icon: 'none' })
          return
        }
        const merged = this.data.question ? this.data.question + text : text
        this.setData({ question: merged, voiceMode: false })
        wx.showToast({ title: '已转成文字，请核对后发送', icon: 'none', duration: 2200 })
      })
      .catch(() => {
        wx.hideLoading()
        this.setData({ transcribing: false })
      })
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
