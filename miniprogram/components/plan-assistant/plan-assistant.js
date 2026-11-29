const api = require('../../utils/api')
const audio = require('../../utils/audio')
const recorderHub = require('../../utils/recorder')

const app = getApp()

const RECORD_SECONDS = 60
const CANCEL_DISTANCE = 60
const MAX_CANDIDATES = 12
const MAX_TEXT = 12000

const METHODS = [
  { id: 'VOICE', name: '语音录入', desc: '说出已有用药说明', icon: 'voice' },
  { id: 'DRUG_PACKAGE', name: '药盒 / 药袋', desc: '拍照或选择图片', icon: 'camera' },
  { id: 'PAPER', name: '纸质扫描', desc: '医嘱与手写纸条', icon: 'scan' },
  { id: 'SCREENSHOT', name: '电子截图', desc: '聊天记录与短信', icon: 'image' },
  { id: 'LONG_TEXT', name: '长文本录入', desc: '粘贴医嘱或聊天原文', icon: 'text' },
  { id: 'MANUAL', name: '表单填写', desc: '逐项手动录入', icon: 'edit' }
]

const IMAGE_TYPES = ['DRUG_PACKAGE', 'PAPER', 'SCREENSHOT']
const TIME_PATTERN = /^([01]\d|2[0-3]):[0-5]\d$/

/** 草稿来源的显示名：列表里不暴露 VOICE / LONG_TEXT 这类代号 */
function methodLabelOf(sourceType) {
  const method = METHODS.find((m) => m.id === sourceType)
  return method ? method.name : '资料录入'
}

/**
 * 用法用量拆成「时机 + 单次剂量」两个可点选的字段：
 * 次数来自服药时间 chips，疗程来自持续天数，避免同一件事三处输入。
 */
const TIMING_LABELS = {
  BEFORE: '饭前服',
  AFTER: '饭后服',
  BEDTIME: '睡前服',
  ANY: '服药时间不限'
}
const DOSE_UNITS = ['片', '粒', '袋', '支', '毫升', '滴', '喷']

/** 从模型/草稿给的自由文本里回填结构化字段；解析不到就保留原文，不猜 */
function parseDosage(text) {
  const raw = String(text || '')
  const timing = /饭前/.test(raw) ? 'BEFORE'
    : /饭后/.test(raw) ? 'AFTER'
      : /睡前/.test(raw) ? 'BEDTIME'
        : ''
  const match = raw.match(/(?:一次|每次)\s*([\d.]+)\s*(片|粒|袋|支|毫升|ml|滴|喷)/i)
  let doseUnit = match ? match[2] : ''
  // 统一成下拉里的写法，否则 picker 找不到当前项
  if (/^ml$/i.test(doseUnit)) doseUnit = '毫升'
  return {
    timing,
    doseAmount: match ? match[1] : '',
    doseUnit
  }
}

let candidateSeq = 0

/**
 * 时间用数组存真值，其他展示字段都由它派生。
 * 直接把 timesText 当唯一真源的话，chips 与输入框会各改一份，迟早对不上。
 */
function normalizeTime(raw) {
  const text = String(raw == null ? '' : raw).trim()
  const match = text.match(/^(\d{1,2}):(\d{2})$/)
  if (!match) return text
  const hour = Number(match[1])
  const minute = Number(match[2])
  if (hour > 23 || minute > 59) return text
  return (hour < 10 ? '0' + hour : String(hour)) + ':' + match[2]
}

/** 去重 + 按 HH:mm 升序：补零后的定长字符串，字典序就是时间序 */
function sortTimes(list) {
  const seen = {}
  const times = []
  ;(list || []).forEach((item) => {
    const time = normalizeTime(item)
    if (!time || seen[time]) return
    seen[time] = true
    times.push(time)
  })
  return times.sort()
}

function withTimes(candidate) {
  const times = sortTimes(candidate.times)
  return Object.assign({}, candidate, {
    times,
    timesText: times.join('、'),
    // 用法用量里的「每日 N 次」直接由时刻数量派生，用户不用再数一遍
    timesPerDay: times.length
  })
}

function blankCandidate() {
  candidateSeq += 1
  return withTimes({
    key: 'c' + candidateSeq + '-' + Date.now(),
    medicineId: '',
    medicineName: '',
    dosageText: '',
    times: [],
    startDate: '',
    durationDays: '',
    intervalDays: '',
    customOtcConfirmed: false,
    uncertainties: '',
    // 库存与有效期：与「新建用药提醒」同口径，选填；不填就不做剩余量与到期预警
    doseAmount: '',
    doseUnit: '',
    doseUnitIndex: 0,
    // 库存：按「每盒/袋规格 × 盒/袋数」换算成最小单位合计，统计只看合计
    packageSize: '',
    packageCount: '',
    totalQuantity: '',
    // 展示用：合计 48 片；未填齐时为空，由界面给提示
    stockTotalText: '',
    // 数量单位与剂量单位共用同一套可选值；留空时展示剂量单位（后端也按此回退）
    quantityUnit: '',
    quantityUnitIndex: 0,
    expiryDate: '',
    stockOpen: false,
    // 结构化用法用量：timing 为空表示用户还没选，此时保留模型给的 dosageText 原文
    timing: '',
    structured: false
  })
}

/** 统计里的剂量必须能落到数字上：空串转 null，格式不对给 NaN 交给保存前校验拦截 */
function numberOrNull(value) {
  const raw = String(value == null ? '' : value).trim()
  if (!raw) return null
  return /^\d+(\.\d{1,2})?$/.test(raw) ? Number(raw) : NaN
}

function textOrNull(value) {
  const raw = String(value == null ? '' : value).trim()
  return raw || null
}

/**
 * 间隔只在「隔天或更久」时才需要：留空代表每天，直接按 1 落库。
 * 后端 intervalDays 是 @NotNull，前端不兜底的话空值会在提交时被拦成 400。
 */
function intervalOrOne(value) {
  const raw = String(value == null ? '' : value).trim()
  return raw === '' ? 1 : Number(raw)
}

/** 规格允许两位小数（如 0.5 克/袋），盒/袋数只能是正整数 */
function positiveNumber(value) {
  const raw = String(value == null ? '' : value).trim()
  if (!/^\d+(\.\d{1,2})?$/.test(raw)) return null
  const number = Number(raw)
  return number > 0 && number <= 100000 ? number : null
}

function positiveInteger(value) {
  const raw = String(value == null ? '' : value).trim()
  if (!/^\d+$/.test(raw)) return null
  const number = Number(raw)
  return number >= 1 && number <= 1000 ? number : null
}

/**
 * 库存合计 = 每盒（袋）规格 × 盒（袋）数。
 * 统计扣减的是最小单位（片/粒/毫升），所以合计必须换算到最小单位，
 * 不能把「2 盒」直接当 2 片记。
 */
function stockTotalOf(item) {
  const size = positiveNumber(item.packageSize)
  const count = positiveInteger(item.packageCount)
  if (size == null || count == null) return null
  const total = Math.round(size * count * 100) / 100
  return total <= 100000 ? total : null
}

/** 去掉多余的 0：48.00 → 48，10.50 → 10.5 */
function amountText(value) {
  return Number.isInteger(value) ? String(value) : String(value).replace(/0+$/, '').replace(/\.$/, '')
}

function todayText() {
  const d = new Date()
  const pad = (n) => (n < 10 ? '0' + n : String(n))
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

Component({
  data: {
    purpose: 'own',
    sourceType: 'LONG_TEXT',
    currentMethod: METHODS[4],
    imageMode: false,
    sourceHint: '',
    text: '',
    textCount: 0,
    filePath: '',
    consent: false,
    profiles: [],
    profileId: '',
    recipientUsername: '',
    draftId: '',
    draftReady: false,
    originalText: '',
    model: '',
    candidates: [],
    stage: 1,
    busy: false,
    methods: METHODS,
    doseUnits: DOSE_UNITS,
    // 药品目录弹层：草稿卡片里点「从目录选择」打开，选中后只回填药名与 medicineId
    pickerOpen: false,
    pickerIndex: 0,
    keyword: '',
    medicines: [],
    searching: false,
    scanBusy: false,
    recording: false,
    recordCancel: false,
    recordSeconds: 0,
    transcribing: false,
    voiceText: '',
    inviteCode: '',
    expiresAt: '',
    today: '',
    scrollInto: '',
    // 未核对完的草稿（服务端 PENDING）：中断录入后回来继续，或删除不要的
    draftsOpen: false,
    draftsLoading: false,
    drafts: [],
    // 保存时是否立即开启提醒：默认开启；不勾选则只保存计划，可稍后在计划列表开启
    startReminder: true,
    // 保存结果：核对区会被清空，结果卡负责说明"刚保存了什么、现在是什么状态"
    savedOpen: false,
    savedPlans: [],
    savedEnabled: true
  },

  lifetimes: {
    attached() {
      this.recordTimer = null
      this.recordStartY = 0
      this.recordCancelled = false
      this.recordBusy = false
      this.pendingStop = false
      this.recordArmed = false
      this.setData({ today: todayText() })
      this.setupRecorder()
      this.applyMethod('LONG_TEXT')
      this.loadProfiles()
      this.loadDrafts()
    },

    detached() {
      this.abortRecording()
      if (this.releaseRecorder) {
        this.releaseRecorder()
        this.releaseRecorder = null
      }
    }
  },

  pageLifetimes: {
    show() {
      this.setData({ busy: false })
    },
    hide() {
      this.abortRecording()
    }
  },

  methods: {

  /* ---------- 档案 ---------- */

  loadProfiles() {
    Promise.all([api.listProfiles(), api.getMe()]).then(([list, me]) => {
      const userId = me && me.id
      const own = (list || []).filter(
        (p) => p.profileType === 'SELF' && (!p.ownerUserId || !userId || p.ownerUserId === userId)
      )
      const wanted = (me && me.currentProfileId) || app.globalData.profileId
      const current = own.some((p) => p.id === wanted) ? wanted : own[0] && own[0].id
      this.setData({ profiles: own, profileId: current || '' })
    }).catch(() => {})
  },

  chooseProfile(e) {
    if (this.data.draftReady || this.data.busy) return
    this.setData({ profileId: e.currentTarget.dataset.id })
  },

  createProfile() {
    wx.navigateTo({ url: '/pages/profiles/profiles' })
  },

  onRecipientInput(e) {
    this.setData({ recipientUsername: e.detail.value })
  },

  /* ---------- 用途与录入方式 ---------- */

  setPurpose(e) {
    if (this.data.busy) return
    if (this.data.draftId) {
      wx.showToast({ title: '已生成草稿，请先提交或换一种录入方式', icon: 'none' })
      return
    }
    const purpose = e.currentTarget.dataset.mode
    if (purpose === this.data.purpose) return
    this.setData({ purpose })
  },

  applyMethod(id) {
    const method = METHODS.find((m) => m.id === id) || METHODS[4]
    const imageMode = IMAGE_TYPES.indexOf(id) >= 0
    let hint = ''
    if (id === 'VOICE') hint = '请复述已有医嘱或非处方药说明。语音先转文字，你核对后再提取计划；缺失的剂量与时间不会自动补全。'
    else if (imageMode) hint = '提交已有医嘱、用药说明或聊天原文的图片。识别结果只作为草稿，模糊或缺失内容需要人工补齐。'
    else hint = '提交已有医嘱、用药说明或聊天原文。识别结果只作为草稿，模糊或缺失内容需要人工补齐。'
    this.setData({
      sourceType: id,
      currentMethod: method,
      imageMode,
      sourceHint: hint,
      consent: false,
      draftId: '',
      draftReady: id === 'MANUAL',
      originalText: '',
      model: '',
      stage: id === 'MANUAL' ? 2 : 1,
      candidates: [blankCandidate()]
    })
  },

  chooseMethod(e) {
    if (this.data.busy) return
    const id = e.currentTarget.dataset.id
    if (id === this.data.sourceType) return
    if (this.data.draftId) {
      wx.showModal({
        title: '切换录入方式',
        content: '切换后当前草稿会被清空，需要重新提取。已生成的草稿会保留在「我的草稿」里 7 天。',
        confirmText: '切换',
        success: (res) => {
          if (res.confirm) this.applyMethod(id)
        }
      })
      return
    }
    this.applyMethod(id)
  },

  /* ---------- 我的草稿：暂存 / 恢复 / 删除 ---------- */

  loadDrafts() {
    return api.listPlanDrafts()
      .then((list) => {
        const drafts = (list || []).map((d) => Object.assign({}, d, {
          sourceName: methodLabelOf(d.sourceType),
          createdText: String(d.createdAt || '').replace('T', ' ').slice(0, 16)
        }))
        this.setData({ drafts })
        return drafts
      })
      .catch(() => {})
  },

  openDrafts() {
    this.setData({ draftsOpen: true, draftsLoading: true })
    this.loadDrafts().then(() => this.setData({ draftsLoading: false }))
  },

  closeDrafts() {
    this.setData({ draftsOpen: false })
  },

  resumeDraft(e) {
    const index = Number(e.currentTarget.dataset.index)
    const draft = this.data.drafts[index]
    if (!draft || this.data.busy) return
    if (this.data.draftId) {
      wx.showToast({ title: '请先处理当前草稿', icon: 'none' })
      return
    }
    this.setData({ draftsOpen: false, busy: true })
    api.getPlanDraft(draft.id)
      .then((detail) => {
        // 先把录入方式切回草稿的来源（语音/拍照/文本/表单），再回填候选内容；
        // MANUAL 草稿没有候选时 applyDraft 会给出一张空白卡，用户接着填即可
        this.applyMethod(
          METHODS.some((m) => m.id === detail.sourceType) ? detail.sourceType : 'LONG_TEXT'
        )
        this.applyDraft(detail)
        this.loadDrafts()
      })
      .catch(() => {})
      .then(() => this.setData({ busy: false }))
  },

  discardDraft(e) {
    const index = Number(e.currentTarget.dataset.index)
    const draft = this.data.drafts[index]
    if (!draft || this.data.busy) return
    wx.showModal({
      title: '删除草稿',
      content: '删除后原始资料与图片会一并清除，不能恢复。确定不要这份草稿了吗？',
      confirmText: '删除',
      confirmColor: '#b23c33',
      success: (res) => {
        if (!res.confirm) return
        api.discardPlanDraft(draft.id)
          .then(() => {
            wx.showToast({ title: '草稿已删除', icon: 'success' })
            this.loadDrafts()
          })
          .catch(() => {})
      }
    })
  },

  /* ---------- 资料输入 ---------- */

  onTextInput(e) {
    const value = String(e.detail.value || '').slice(0, MAX_TEXT)
    this.setData({ text: value, textCount: value.length })
  },

  toggleConsent() {
    if (this.data.busy) return
    this.setData({ consent: !this.data.consent })
  },

  pickImage(e) {
    if (this.data.busy) return
    const source = e.currentTarget.dataset.source === 'camera' ? 'camera' : 'album'
    wx.chooseMedia({
      count: 1,
      mediaType: ['image'],
      sourceType: [source],
      sizeType: ['compressed'],
      success: (res) => {
        const file = res.tempFiles && res.tempFiles[0]
        if (!file) return
        if (file.size && file.size > 6 * 1024 * 1024) {
          wx.showToast({ title: '请选择 6MB 以内的图片', icon: 'none' })
          return
        }
        this.setData({ filePath: file.tempFilePath })
      }
    })
  },

  previewImage() {
    if (!this.data.filePath) return
    wx.previewImage({ urls: [this.data.filePath] })
  },

  removeImage() {
    if (this.data.busy) return
    this.setData({ filePath: '' })
  },

  /* ---------- 语音 ---------- */

  setupRecorder() {
    if (!wx.getRecorderManager) return
    this.recorder = recorderHub.get()
    if (!this.recorder) return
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

  startRecord(e) {
    if (!this.recorder) {
      wx.showToast({ title: '当前环境不支持录音', icon: 'none' })
      return
    }
    if (this.data.transcribing || this.data.busy) return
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
      try { this.recorder.stop() } catch (err) {}
      setTimeout(() => this.beginRecording(retry + 1), 320)
      return
    }
    this.recordBusy = true
    // 只认领本视图发起的录音，切回问答时不会误吞上一段 onStop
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
    try { this.recorder.stop() } catch (e) {}
  },

  cancelRecord() {
    if (!this.data.recording) return
    this.recordCancelled = true
    this.pendingStop = true
    this.setData({ recording: false, recordCancel: false })
    this.clearRecordTimer()
    try { this.recorder.stop() } catch (e) {}
  },

  abortRecording() {
    this.clearRecordTimer()
    if (!this.data.recording) return
    this.recordCancelled = true
    this.pendingStop = true
    this.setData({ recording: false, recordCancel: false, recordSeconds: 0 })
    try { this.recorder.stop() } catch (e) {}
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
    audio.toWav(res.tempFilePath).then((result) => {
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
        const merged = [this.data.text.trim(), text].filter(Boolean).join('\n')
        const clipped = merged.slice(0, MAX_TEXT)
        this.setData({ text: clipped, textCount: clipped.length })
        wx.showToast({ title: '已转成文字，请核对后提取', icon: 'none', duration: 2200 })
      })
      .catch(() => {
        wx.hideLoading()
        this.setData({ transcribing: false })
      })
  },

  /* ---------- 提取 ---------- */

  extract() {
    if (this.data.busy) return
    if (this.data.transcribing) {
      wx.showToast({ title: '正在识别语音，请稍候', icon: 'none' })
      return
    }
    if (this.data.purpose === 'own' && !this.data.profileId) {
      wx.showToast({ title: '请先选择本人用药档案', icon: 'none' })
      return
    }
    if (!this.data.consent) {
      wx.showToast({ title: '请先勾选允许发送到外部模型', icon: 'none' })
      return
    }
    if (this.data.imageMode && !this.data.filePath) {
      wx.showToast({ title: '请拍照或选择图片', icon: 'none' })
      return
    }
    if (!this.data.imageMode && !this.data.text.trim()) {
      wx.showToast({ title: '请粘贴用药资料', icon: 'none' })
      return
    }

    this.setData({ busy: true })
    const profileId = this.data.purpose === 'own' ? this.data.profileId : ''
    const familyMode = this.data.purpose === 'family'
    const task = this.data.imageMode
      ? api.extractPlanImage(this.data.filePath, {
          profileId,
          familyMode: String(familyMode),
          sourceType: this.data.sourceType,
          text: this.data.text,
          consent: 'true'
        })
      : api.extractPlanText({
          profileId: profileId || undefined,
          familyMode,
          sourceType: this.data.sourceType,
          text: this.data.text,
          consent: true
        })

    task
      .then((draft) => this.applyDraft(draft))
      .catch(() => {})
      .then(() => this.setData({ busy: false }))
  },

  applyDraft(draft) {
    const list = (draft && draft.candidates) || []
    const candidates = list.map((p) => {
      const base = blankCandidate()
      base.medicineId = p.medicineId || ''
      base.medicineName = p.medicineName || ''
      base.dosageText = p.dosageText || ''
      // 模型给的是自由文本，能解析出「饭前/饭后」和「一次 N 片」就回填成 chips，
      // 解析不到就保持结构化字段为空，原文仍显示在卡片里，不替用户改写
      const parsedDose = parseDosage(base.dosageText)
      base.timing = parsedDose.timing
      base.doseAmount = p.doseAmount == null ? parsedDose.doseAmount : String(p.doseAmount)
      base.doseUnit = p.doseUnit || parsedDose.doseUnit
      base.doseUnitIndex = Math.max(0, DOSE_UNITS.indexOf(base.doseUnit))
      // 起草时还没有单独的数量单位，先把高亮对齐到剂量单位
      base.quantityUnitIndex = base.doseUnitIndex
      base.structured = false
      base.times = Array.from(new Set(
        (p.times || []).map((t) => String(t).trim()).filter(Boolean)
      ))
      base.startDate = p.startDate || ''
      base.durationDays = p.durationDays == null ? '' : String(p.durationDays)
      base.intervalDays = p.intervalDays == null ? '' : String(p.intervalDays)
      base.customOtcConfirmed = !!p.customOtcConfirmed
      base.uncertainties = (p.uncertainties || []).join('；')
      return withTimes(base)
    })
    if (!candidates.length) {
      candidates.push(blankCandidate())
      wx.showToast({ title: '没有识别到完整计划，请对照资料手动填写', icon: 'none', duration: 2800 })
    } else {
      wx.showToast({ title: '已生成草稿，请逐项核对', icon: 'none' })
    }
    this.setData({
      draftId: draft.id,
      draftReady: true,
      originalText: draft.originalText || '',
      model: draft.model || '',
      candidates,
      stage: 2
    })
    setTimeout(() => this.scrollToId('review-head'), 120)
  },

  /* ---------- 草稿编辑 ---------- */

  onField(e) {
    const index = Number(e.currentTarget.dataset.index)
    const field = e.currentTarget.dataset.field
    const patch = {}
    patch['candidates[' + index + '].' + field] = e.detail.value
    this.setData(patch)
    // 持续天数也是用法用量的一部分（共 N 天），改了要同步拼好的文案
    if (field === 'durationDays') this.syncDosage(index)
  },

  /* ---------- 草稿：用法用量 ---------- */

  /** 饭前 / 饭后 / 睡前 / 不限，再点一次取消 */
  pickTiming(e) {
    const index = Number(e.currentTarget.dataset.index)
    const timing = e.currentTarget.dataset.timing
    const current = this.data.candidates[index].timing
    this.setData({ ['candidates[' + index + '].timing']: current === timing ? '' : timing })
    this.syncDosage(index, true)
  },

  onDoseInput(e) {
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['candidates[' + index + '].doseAmount']: e.detail.value })
    this.syncDosage(index, true)
  },

  onDoseUnitChange(e) {
    const index = Number(e.currentTarget.dataset.index)
    const unitIndex = Number(e.detail.value) || 0
    const unit = this.data.doseUnits[unitIndex] || '片'
    const candidate = this.data.candidates[index]
    const patch = {
      ['candidates[' + index + '].doseUnit']: unit,
      ['candidates[' + index + '].doseUnitIndex']: unitIndex
    }
    // 数量单位还没单独选过时跟着剂量单位走，picker 打开时高亮项也要对得上
    if (candidate && !candidate.quantityUnit) {
      patch['candidates[' + index + '].quantityUnitIndex'] = unitIndex
    }
    this.setData(patch)
    this.syncDosage(index, true)
    this.recalcStock(index)
  },

  /**
   * 数量单位也用 picker：手输「片/盒/袋」既容易写错，也会让统计口径对不上。
   * 未主动选过时保持空值，展示上沿用剂量单位，后端同样按此回退。
   */
  onQuantityUnitChange(e) {
    const index = Number(e.currentTarget.dataset.index)
    const unitIndex = Number(e.detail.value) || 0
    const unit = this.data.doseUnits[unitIndex] || '片'
    this.setData({
      ['candidates[' + index + '].quantityUnit']: unit,
      ['candidates[' + index + '].quantityUnitIndex']: unitIndex
    })
    this.recalcStock(index)
  },

  /* ---------- 草稿：库存 ---------- */

  /** 规格与盒数任一项变化都要重算合计，避免用户自己乘错或漏乘 */
  onStockInput(e) {
    const index = Number(e.currentTarget.dataset.index)
    const field = e.currentTarget.dataset.field
    this.setData({ ['candidates[' + index + '].' + field]: e.detail.value })
    this.recalcStock(index)
  },

  recalcStock(index) {
    const candidate = this.data.candidates[index]
    if (!candidate) return
    const total = stockTotalOf(candidate)
    const unit = candidate.quantityUnit || candidate.doseUnit || '片'
    this.setData({
      ['candidates[' + index + '].totalQuantity']: total == null ? '' : String(total),
      ['candidates[' + index + '].stockTotalText']: total == null ? '' : amountText(total) + ' ' + unit
    })
  },

  /**
   * 把「时机 + 一次剂量 + 每日次数 + 共几天」拼回 dosageText，后端列仍是可读的一句话。
   * force=false 时只在用户已经动过结构化控件后同步，避免把模型原文悄悄覆盖掉。
   */
  syncDosage(index, force) {
    const candidate = this.data.candidates[index]
    if (!candidate || (!candidate.structured && !force)) return
    const parts = []
    if (candidate.timing) parts.push(TIMING_LABELS[candidate.timing])
    if (candidate.doseAmount) parts.push('一次 ' + candidate.doseAmount + ' ' + (candidate.doseUnit || '片'))
    if ((candidate.times || []).length) parts.push('每日 ' + candidate.times.length + ' 次')
    if (candidate.durationDays) parts.push('共 ' + candidate.durationDays + ' 天')
    this.setData({
      ['candidates[' + index + '].dosageText']: parts.join('，'),
      ['candidates[' + index + '].structured']: true
    })
  },

  /* ---------- 草稿：时间 / 疗程 ---------- */

  /** 点已添加的时间即删除；顺序由 withTimes 统一维持，删完自动重排 */
  removeTime(e) {
    const index = Number(e.currentTarget.dataset.index)
    const time = e.currentTarget.dataset.time
    const candidate = this.data.candidates[index]
    if (!candidate) return
    const times = (candidate.times || []).filter((t) => t !== time)
    this.replaceCandidate(index, withTimes(Object.assign({}, candidate, { times })))
    this.syncDosage(index)
  },

  /** 选择器只负责追加，排序与去重交给 withTimes，避免各入口排序规则不一致 */
  addTime(e) {
    const index = Number(e.currentTarget.dataset.index)
    const time = normalizeTime(e.detail.value)
    if (!TIME_PATTERN.test(time)) return
    const candidate = this.data.candidates[index]
    if (!candidate) return
    const times = (candidate.times || []).slice()
    if (times.indexOf(time) >= 0) {
      wx.showToast({ title: time + ' 已在列表里', icon: 'none' })
      return
    }
    if (times.length >= 8) {
      wx.showToast({ title: '每位药品最多 8 个服药时间', icon: 'none' })
      return
    }
    times.push(time)
    this.replaceCandidate(index, withTimes(Object.assign({}, candidate, { times })))
    this.syncDosage(index)
  },

  replaceCandidate(index, next) {
    this.setData({ ['candidates[' + index + ']']: next })
  },

  toggleStock(e) {
    const index = Number(e.currentTarget.dataset.index)
    const open = !this.data.candidates[index].stockOpen
    this.setData({ ['candidates[' + index + '].stockOpen']: open })
  },

  /* ---------- 草稿：从药品目录选择 ---------- */

  openPicker(e) {
    if (this.data.busy) return
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ pickerOpen: true, pickerIndex: index })
    if (!this.data.medicines.length) this.searchMedicine()
  },

  closePicker() {
    this.setData({ pickerOpen: false })
  },

  onKeyword(e) {
    this.setData({ keyword: e.detail.value })
  },

  searchMedicine() {
    const keyword = (this.data.keyword || '').trim()
    this.setData({ searching: true })
    api.listMedicines(keyword)
      .then((list) => this.setData({ medicines: (list || []).slice(0, 30), searching: false }))
      .catch(() => this.setData({ searching: false }))
  },

  pickMedicine(e) {
    const item = e.currentTarget.dataset.item
    if (!item) return
    const index = this.data.pickerIndex
    this.setData({
      ['candidates[' + index + '].medicineId']: item.id,
      ['candidates[' + index + '].medicineName']: item.displayName,
      // 目录内的药不需要再勾"目录外非处方"声明，留着反而让人以为还要补证明
      ['candidates[' + index + '].customOtcConfirmed']: false,
      pickerOpen: false
    })
  },

  /** 扫码只当"查目录的快捷键"：匹配到就回填药名，匹配不到仍可手填 */
  scanBarcode(e) {
    const index = Number(e.currentTarget.dataset.index)
    if (this.data.scanBusy || !wx.scanCode) return
    this.setData({ scanBusy: true })
    wx.scanCode({
      onlyFromCamera: false,
      scanType: ['barCode', 'qrCode'],
      success: (res) => {
        const code = (res.result || '').trim().replace(/\s/g, '').replace(/^\]C1/, '')
        if (!code) {
          this.setData({ scanBusy: false })
          wx.showToast({ title: '没有读到条码，请手动填写', icon: 'none' })
          return
        }
        api.lookupBarcode(code)
          .then((result) => {
            if (result && result.found && result.medicine) {
              this.setData({
                ['candidates[' + index + '].medicineId']: result.medicine.id,
                ['candidates[' + index + '].medicineName']: result.medicine.displayName,
                ['candidates[' + index + '].customOtcConfirmed']: false
              })
              wx.showToast({ title: '已匹配：' + result.medicine.displayName, icon: 'none' })
            } else {
              wx.showToast({ title: '目录未收录该条码，请手动填写', icon: 'none' })
            }
          })
          .catch(() => {})
          .then(() => this.setData({ scanBusy: false }))
      },
      fail: () => this.setData({ scanBusy: false })
    })
  },

  onDate(e) {
    const index = Number(e.currentTarget.dataset.index)
    const patch = {}
    patch['candidates[' + index + '].startDate'] = e.detail.value
    this.setData(patch)
  },

  onExpiry(e) {
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['candidates[' + index + '].expiryDate']: e.detail.value })
  },

  /** 有效期是选填项：选错了或不想登记时必须能清空，否则只能改到另一个日期 */
  clearExpiry(e) {
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['candidates[' + index + '].expiryDate']: '' })
  },

  toggleOtc(e) {
    const index = Number(e.currentTarget.dataset.index)
    const patch = {}
    patch['candidates[' + index + '].customOtcConfirmed'] = !this.data.candidates[index].customOtcConfirmed
    this.setData(patch)
  },

  addCandidate() {
    if (this.data.candidates.length >= MAX_CANDIDATES) {
      wx.showToast({ title: '最多 12 种药品，请分批提交', icon: 'none' })
      return
    }
    this.setData({ candidates: this.data.candidates.concat([blankCandidate()]) })
  },

  removeCandidate(e) {
    const index = Number(e.currentTarget.dataset.index)
    const next = this.data.candidates.slice()
    next.splice(index, 1)
    this.setData({ candidates: next })
  },

  /* ---------- 保存 ---------- */

  /** 保存计划与开启提醒是两件事：允许先存下来，稍后在计划列表里开启 */
  toggleStartReminder() {
    if (this.data.busy) return
    this.setData({ startReminder: !this.data.startReminder })
  },

  save() {
    if (this.data.busy) return
    if (this.data.sourceType !== 'MANUAL' && !this.data.draftId) {
      wx.showToast({ title: '请先提取当前资料并核对草稿', icon: 'none' })
      return
    }
    if (this.data.purpose === 'own' && !this.data.profileId) {
      wx.showToast({ title: '请选择档案', icon: 'none' })
      return
    }

    const plans = this.data.candidates.map((p) => {
      const stockTotal = stockTotalOf(p)
      return {
        medicineId: p.medicineId || null,
        medicineName: String(p.medicineName || '').trim(),
        dosageText: String(p.dosageText || '').trim(),
        times: (p.times || []).slice(),
        startDate: p.startDate,
        durationDays: Number(p.durationDays),
        intervalDays: intervalOrOne(p.intervalDays),
        customOtcConfirmed: !!p.customOtcConfirmed,
        doseAmount: numberOrNull(p.doseAmount),
        doseUnit: textOrNull(p.doseUnit),
        // 规格 × 盒数才是统计要扣减的最小单位总数；旧字段只在兼容旧数据时兜底
        totalQuantity: stockTotal == null ? numberOrNull(p.totalQuantity) : stockTotal,
        // 单位与界面展示保持一致：没单独选过就沿用剂量单位，最后兜底「片」
        quantityUnit: textOrNull(p.quantityUnit || p.doseUnit || '片'),
        expiryDate: p.expiryDate || null
      }
    })

    if (!plans.length) {
      wx.showToast({ title: '请至少填写一种药品', icon: 'none' })
      return
    }
    if (plans.some((p) => !p.medicineName || !p.dosageText || !p.startDate || !p.times.length)) {
      wx.showToast({ title: '请补齐药名、用量、开始日期和具体时刻', icon: 'none', duration: 2600 })
      return
    }
    if (plans.some((p) => p.times.some((t) => !TIME_PATTERN.test(t)))) {
      wx.showToast({ title: '时刻写成 08:00 这种格式，多个用顿号分隔', icon: 'none', duration: 2600 })
      return
    }
    if (plans.some((p) => !Number.isInteger(p.durationDays) || p.durationDays < 1 || p.durationDays > 365)) {
      wx.showToast({ title: '持续天数请填 1 至 365 的整数', icon: 'none' })
      return
    }
    if (plans.some((p) => !Number.isInteger(p.intervalDays) || p.intervalDays < 1 || p.intervalDays > 30)) {
      wx.showToast({ title: '间隔请填 1 至 30 的整数，不填按每天', icon: 'none', duration: 2400 })
      return
    }
    if (plans.some((p) => !p.medicineId && !p.customOtcConfirmed)) {
      wx.showToast({ title: '目录外药品需先确认属于非处方药', icon: 'none', duration: 2600 })
      return
    }
    // 库存是选填的包装换算：规格与盒（袋）数要么都空，要么都填且能算出合计
    const stockIssue = this.data.candidates.reduce((issue, p) => {
      if (issue) return issue
      const hasSize = String(p.packageSize == null ? '' : p.packageSize).trim() !== ''
      const hasCount = String(p.packageCount == null ? '' : p.packageCount).trim() !== ''
      if (!hasSize && !hasCount) return ''
      if (hasSize !== hasCount) return 'partial'
      return stockTotalOf(p) == null ? 'invalid' : ''
    }, '')
    if (stockIssue === 'partial') {
      wx.showToast({ title: '库存请补齐每盒规格和盒（袋）数，或全部留空', icon: 'none', duration: 2800 })
      return
    }
    if (stockIssue === 'invalid') {
      wx.showToast({ title: '规格请填 0 以上数字，盒（袋）数请填 1 至 1000 的整数', icon: 'none', duration: 2800 })
      return
    }
    // 库存两项选填；一旦填了就必须是能参与统计的正数，避免把 "3片" 这类文字塞进 DECIMAL 列
    const badQuantity = plans.some((p) =>
      (p.doseAmount !== null && (!Number.isFinite(p.doseAmount) || p.doseAmount <= 0 || p.doseAmount > 100000)) ||
      (p.totalQuantity !== null && (!Number.isFinite(p.totalQuantity) || p.totalQuantity <= 0 || p.totalQuantity > 100000)))
    if (badQuantity) {
      wx.showToast({ title: '库存数量请填 0 以上的数字，最多两位小数', icon: 'none', duration: 2600 })
      return
    }
    if (this.data.purpose === 'family' && !/^[A-Za-z0-9_]{4,64}$/.test(this.data.recipientUsername.trim())) {
      wx.showToast({ title: '请填写接收人的登录用户名', icon: 'none' })
      return
    }

    const startReminder = this.data.startReminder
    const content = this.data.purpose === 'family'
      ? '将为指定账号生成家庭计划码，共 ' + plans.length + ' 个药品。请确认药名、用量、疗程和时间均与原始资料一致。'
      : startReminder
        ? '将为所选档案创建 ' + plans.length + ' 个药品的用药计划，并立即开启提醒。请确认药名、用量、疗程和时间均与原始资料一致。'
        : '将为所选档案保存 ' + plans.length + ' 个药品的用药计划，但暂不开启提醒；可稍后在计划列表开启。请确认药名、用量、疗程和时间均与原始资料一致。'

    wx.showModal({
      title: '核对并确认',
      content,
      confirmText: this.data.purpose === 'family' ? '生成计划码' : (startReminder ? '确认保存' : '保存计划'),
      success: (res) => {
        if (res.confirm) this.doConfirm(plans)
      }
    })
  },

  doConfirm(plans) {
    this.setData({ busy: true })
    const startReminder = this.data.purpose === 'family' ? true : this.data.startReminder
    const manualText = plans
      .map((p) => p.medicineName + '\n用法用量：' + p.dosageText + '\n时刻：' + p.times.join('、') +
        '\n' + p.startDate + '起，共' + p.durationDays + '天，' +
        (p.intervalDays > 1 ? '每' + p.intervalDays + '天服用。' : '每天服用。'))
      .join('\n\n')

    const prepare = this.data.draftId
      ? Promise.resolve(this.data.draftId)
      : api.createManualPlanDraft({
          profileId: this.data.purpose === 'own' ? this.data.profileId : null,
          doctorMode: false,
          familyMode: this.data.purpose === 'family',
          text: manualText
        }).then((draft) => draft.id)

    prepare
      .then((id) =>
        api.confirmPlanDraft(id, {
          confirmed: true,
          recipientUsername: this.data.purpose === 'family' ? this.data.recipientUsername.trim() : null,
          plans,
          replacesPlanId: null,
          startReminder
        })
      )
      .then((result) => {
        this.setData({ busy: false, stage: 3 })
        // 确认后该草稿已不再是待核对状态，同步刷新列表入口
        this.loadDrafts()
        if (this.data.purpose === 'family') {
          this.setData({
            inviteCode: (result && result.inviteCode) || '',
            expiresAt: (result && result.expiresAt) || ''
          })
          this.scrollToId('pa-top')
          return
        }
        if (this.data.purpose === 'own' && this.data.profileId) {
          app.globalData.profileId = this.data.profileId
          api.switchProfile(this.data.profileId).catch(() => {})
        }
        /*
         * 保存后清空核对区，结果改由结果卡呈现：
         * 用户看到的"表单被清空"必须同时配有"存了什么、状态是什么、去哪里管理"，
         * 否则清空只会被理解为内容丢失。
         */
        this.setData({
          savedOpen: true,
          savedEnabled: startReminder,
          savedPlans: plans.map((p, index) => ({
            key: p.medicineName + '|' + p.startDate + '|' + index,
            name: p.medicineName,
            statusLabel: startReminder ? '提醒中' : '未启用提醒',
            on: startReminder
          })),
          candidates: [blankCandidate()],
          draftReady: false,
          draftId: '',
          originalText: '',
          model: '',
          text: '',
          textCount: 0,
          filePath: '',
          consent: false,
          inviteCode: '',
          expiresAt: ''
        })
        this.scrollToId('saved-head')
      })
      .catch(() => this.setData({ busy: false }))
  },

  /** 结果卡的主动作：计划保存后最需要看到的是列表里的状态，而不是另一个提醒列表 */
  goPlanList() {
    wx.navigateTo({ url: '/pages/plan-list/plan-list' })
  },

  scrollToId(id) {
    // scroll-into-view 设同一个值不会再次触发，先清空再设
    this.setData({ scrollInto: '' }, () => this.setData({ scrollInto: id }))
  },

  copyCode() {
    if (!this.data.inviteCode) return
    wx.setClipboardData({ data: this.data.inviteCode })
  },

  resetAll() {
    this.setData({
      draftId: '',
      draftReady: this.data.sourceType === 'MANUAL',
      originalText: '',
      model: '',
      candidates: [blankCandidate()],
      stage: this.data.sourceType === 'MANUAL' ? 2 : 1,
      text: '',
      textCount: 0,
      filePath: '',
      consent: false,
      inviteCode: '',
      expiresAt: '',
      savedOpen: false,
      savedPlans: []
    })
  },

  /* ---------- 导航 ---------- */

  /** 顶部的「智能问答」是 AI 页内的模式切换，不跳页面 */
  goChat() {
    this.triggerEvent('gochat')
  },

  openPlanList() {
    this.triggerEvent('openplans', { purpose: this.data.purpose })
  },

  noop() {}
  }
})
