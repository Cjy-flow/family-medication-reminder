const api = require('../../utils/api')
const audio = require('../../utils/audio')
const recorderHub = require('../../utils/recorder')
const planConflict = require('../../utils/plan-conflict')

const app = getApp()

const RECORD_SECONDS = 60
const CANCEL_DISTANCE = 60
const MAX_CANDIDATES = 12
const MAX_TEXT = 12000

const METHODS = [
  { id: 'MANUAL', name: '表单填写', icon: 'edit' },
  { id: 'VOICE', name: '语音录入', icon: 'voice', hint: '按已有说明，一种药说一段。不确定的内容可以稍后补充。' },
  { id: 'DRUG_PACKAGE', name: '药盒药袋', icon: 'camera', hint: '拍清药名、规格和用法。个人用量和时间请根据原始资料核对。' },
  { id: 'PAPER', name: '纸质扫描', icon: 'scan', hint: '将纸张放平，拍清药名和用法。请遮挡姓名、手机号等无关信息。' },
  { id: 'SCREENSHOT', name: '电子截图', icon: 'image', hint: '选一张用药说明截图，先裁掉无关聊天和个人信息。' },
  { id: 'LONG_TEXT', name: '粘贴文字', icon: 'text', hint: '粘贴药名、每次用量、服药时间和用药日期。多种药请分行填写。' }
]
const FREQUENCIES = Array.from({ length: 30 }, (_, i) =>
  i === 0 ? '每天' : i === 1 ? '隔天（每 2 天）' : '每 ' + (i + 1) + ' 天')
const COUNTS = ['请选择次数', ...Array.from({ length: 8 }, (_, i) => (i + 1) + ' 次')]

const IMAGE_TYPES = ['DRUG_PACKAGE', 'PAPER', 'SCREENSHOT']
const TIME_PATTERN = /^([01]\d|2[0-3]):[0-5]\d$/

/** 草稿来源的显示名：列表里不暴露 VOICE / LONG_TEXT 这类代号 */
function methodLabelOf(sourceType) {
  const method = METHODS.find((m) => m.id === sourceType)
  return method ? method.name : '资料录入'
}

/**
 * 用法用量拆成「时机 + 单次剂量」两个可点选的字段：
 * 次数来自具体时刻，疗程来自持续天数，避免同一件事三处输入。
 */
const TIMING_LABELS = {
  BEFORE: '饭前服',
  AFTER: '饭后服',
  BEDTIME: '睡前服',
  ANY: '服药时间不限'
}
const DOSE_UNITS = ['片', '粒', '袋', '支', '毫升', '滴', '喷']
const STOCK_UNITS = ['请选择', ...DOSE_UNITS]

/** 从模型/草稿给的自由文本里回填结构化字段；解析不到就保留原文，不猜 */
function parseDosage(text) {
  const raw = String(text || '')
  const timing = /饭前/.test(raw) ? 'BEFORE'
    : /饭后/.test(raw) ? 'AFTER'
      : /睡前/.test(raw) ? 'BEDTIME'
        : /服药时间不限/.test(raw) ? 'ANY'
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

// 空位只用于引导逐次选时间，不向后端提交占位值或猜测的时间。
function withTimes(candidate, slots) {
  const times = sortTimes(slots || candidate.times)
  return Object.assign({}, candidate, {
    times,
    timesText: times.join('、'),
    slots: (slots && slots.includes('') ? slots : times).map((time, id) => ({ id, time })),
    frequencyIndex: intervalOrOne(candidate.intervalDays) - 1,
    endDate: endDateOf(candidate.startDate, candidate.durationDays)
  })
}

function endDateOf(start, duration) {
  const days = Number(duration)
  if (!/^\d{4}-\d\d-\d\d$/.test(start) || !Number.isInteger(days) || days < 1 || days > 365) return ''
  const date = new Date(start + 'T00:00:00Z')
  if (isNaN(date.getTime()) || date.toISOString().slice(0, 10) !== start) return ''
  date.setUTCDate(date.getUTCDate() + days - 1)
  return date.toISOString().slice(0, 10)
}

// 同名档案仍按 ID 选择，只在确有重名时显示能区分它们的档案号尾码。
function profileOptions(rows) {
  rows = Array.from(new Map(rows.map(p => [p.id, p])).values())
  return rows.map(profile => {
    const same = rows.filter(p => p.displayName === profile.displayName && p.id !== profile.id)
    let width = 6
    const id = String(profile.id)
    while (width < id.length && same.some(p => String(p.id).slice(-width) === id.slice(-width))) width++
    const label = profile.displayName + (same.length ? ' · 档案号 ' + id.slice(-width) : '')
    return { ...profile, label }
  })
}

function hasInput(data) {
  return !!(data.text || data.filePath || data.draftId || data.candidates.length > 1 ||
    data.candidates.some(p => p.medicineName || p.dosageText || p.doseAmount || p.doseUnit || p.timing ||
      (p.slots || p.times || []).length || p.startDate || p.packageSize || p.packageCount ||
      p.quantityUnit || p.expiryDate || p.durationDays || p.intervalDays))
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
    // 正式确认前补齐库存，草稿允许保留未填项。
    doseAmount: '',
    doseUnit: '',
    doseUnitIndex: 0,
    // 库存：按「每盒/袋规格 × 盒/袋数」换算成最小单位合计，统计只看合计
    packageSize: '',
    packageCount: '',
    totalQuantity: '',
    // 展示用：合计 48 片；未填齐时为空，由界面给提示
    stockTotalText: '',
    // 库存单位需单独确认，不推断换算关系。
    quantityUnit: '',
    quantityUnitIndex: 0,
    expiryDate: '',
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

function lastStart(today) {
  const future = String(Number(today.slice(0, 4)) + 2) + today.slice(4)
  return endDateOf(future, 1) || future.slice(0, 8) + '28'
}

function todayText() {
  const d = new Date()
  const pad = (n) => (n < 10 ? '0' + n : String(n))
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

Component({
  properties: {
    careFont: String, suspended: Boolean,
    standalone: Boolean,
    careTarget: {
      type: String,
      value: '',
      observer(target) {
        if (target && this.attachedReady) this.enterProfile(target)
      }
    }
  },

  data: {
    purpose: 'own',
    sourceType: 'MANUAL',
    currentMethod: METHODS[0],
    timings: Object.keys(TIMING_LABELS).map(id => ({ id, label: id === 'ANY' ? '不限' : TIMING_LABELS[id] })),
    frequencies: FREQUENCIES,
    counts: COUNTS,
    ownIndex: 0,
    ownLabel: '',
    familyLabel: '',
    familyIndex: 0,
    profilesLoading: true,
    profilesError: false,
    familyError: false,
    showOriginal: false,
    formError: '',
    errorId: '',
    imageMode: false,
    sourceHint: '',
    text: '',
    textCount: 0,
    filePath: '',
    consent: false,
    profiles: [],
    profileId: '',
    ownProfileName: '',
    reserveOrb: false,
    // 已授权「代为建立用药计划」的家人档案：优先按授权关系直发，不必手输用户名
    careProfiles: [],
    familyPlanProfiles: [],
    choosingPlanProfile: false,
    targetProfileId: '',
    targetProfileName: '',
    targetManaged: false,
    replacement: null,
    boundTargetId: '',
    sent: false,
    sentToName: '',
    draftId: '',
    draftReady: false,
    draftSaving: false,
    draftFeedback: '',
    draftFailed: false,
    originalText: '',
    model: '',
    candidates: [],
    stage: 1,
    busy: false,
    methods: METHODS,
    doseUnits: STOCK_UNITS,
    stockUnits: STOCK_UNITS,
    inventoryErrorIndex: -1,
    inventoryError: '',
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
    today: '',
    scrollInto: '',
    // 未核对完的草稿（服务端 PENDING）：中断录入后回来继续，或删除不要的
    draftsOpen: false,
    draftsLoading: false,
    drafts: [],
    // 按计划提醒默认开启，发送给家人时仍需对方确认。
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
      const today = todayText()
      this.setData({ today, latestStart: lastStart(today) })
      this.setupRecorder()
      this.applyMethod('MANUAL')
      this.attachedReady = true
      if (this.data.careTarget) this.enterProfile(this.data.careTarget)
      else this.loadProfiles()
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
      if (this.data.suspended) return
      const media = require('../../utils/ai-media')
      if (media.returning(media.current())) return
      const today = todayText()
      this.setData({ today, latestStart: lastStart(today) })
      if (this.data.busy) return
      // 从「家庭与照护」授权回来时刷新一次可代建的家人，避免拿到授权后仍看不到
      if (this.data.purpose === 'family' || !this.data.profileId) this.loadProfiles()
    },
    hide() {
      this.abortRecording()
    }
  },

  methods: {
    onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,

  onFloatLayout: require('../../utils/ai-float').onFloatLayout,

  /* ---------- 档案 ---------- */

  async enterProfile(id) {
    const seq = this.entrySeq = (this.entrySeq || 0) + 1
    await this.loadProfiles()
    while (seq === this.entrySeq && this.profileRequest) await this.profileRequest
    if (seq !== this.entrySeq) return
    const d = this.data
    const own = d.profiles.find(p => p.id === id)
    const target = own || d.careProfiles.find(p => p.id === id)
    if (this.profileLoadFailed || !target || target.canAddPlan === false) {
      return wx.showModal({ title: '无法录入', content: '该档案不可用或未授权，请重新选择用药人。', showCancel: false })
    }
    if ((d.purpose === 'own' ? d.profileId : d.targetProfileId) === id && !d.sent && !d.savedOpen) return
    if (d.sent || d.savedOpen) this.resetAll()
    this.changeRecipient(own
      ? { purpose: 'own', profileId: id, ownLabel: own.label, ownProfileName: own.displayName, ownIndex: d.profiles.indexOf(own) }
      : { purpose: 'family', targetProfileId: id, targetProfileName: target.displayName, familyLabel: target.label,
          targetManaged: !!target.managed, familyIndex: d.careProfiles.indexOf(target) })
  },

  loadProfiles() {
    const seq = this.profileLoadSeq = (this.profileLoadSeq || 0) + 1
    this.setData({ profilesLoading: true })
    this.profileLoadFailed = false
    this.relationsFailed = false
    // 用有效关系补充家人入口，按档案 ID 去重并检查服务端权限。
    this.profileRequest = Promise.all([
      api.listProfiles(),
      api.getMe(),
      api.listFamilyRelations().catch(() => {
        if (seq === this.profileLoadSeq) this.relationsFailed = true
        return []
      })
    ]).then(([list, me, relations]) => {
      if (seq !== this.profileLoadSeq) return
      const byId = new Map((list || []).map(p => [p.id, p]))
      const own = profileOptions((list || []).filter(p => p.isOwner))
      /*
       * 可以代建计划的家人：我是照护人，且授权里有 ADD_OTC_REMINDER。
       * 权限码由服务端下发（RelationView.authorizations），前端只做筛选、不做判定——
       * 即使这里筛错，发送时后端仍会再校验一次。
       */
      const managed = (list || []).filter((p) => p.profileType === 'DEPENDENT' && me
        && p.primaryContactUserId === me.id && !p.ownerUserId)
        .map((p) => ({ id: p.id, displayName: p.personName || p.displayName, managed: true }))
      const authorized = (relations || []).filter((r) => r.status === 'ACTIVE'
        && r.myRole === 'CAREGIVER'
        && r.profileId
        && !own.some((p) => p.id === r.profileId) && !managed.some((p) => p.id === r.profileId)
      )
      // 查看与代录是两项独立授权，不把只读档案加入录入目标。
      const targetsFor = code => managed.concat(authorized
        .filter(r => (r.authorizations || []).includes(code))
        .map(r => ({ id: r.profileId, displayName: r.profilePersonName || r.profileName || '被照护人' })))
        .filter(p => {
          const source = byId.get(p.id)
          return !source || (code === 'VIEW_REMINDERS' ? source.canViewReminders : source.canAddPlan) !== false
        })
      const care = profileOptions(targetsFor('ADD_OTC_REMINDER')).map(p => ({
        ...p, option: p.label + (p.managed ? ' · 由我管理' : ' · 发给本人确认')
      }))
      const wanted = this.data.profileId || (me && me.currentProfileId)
      // 有输入时，即使原档案已撤权也不能把当前表单改绑到另一份本人档案。
      const current = own.some((p) => p.id === wanted) ? wanted
        : this.data.profileId && hasInput(this.data) ? this.data.profileId : own[0] && own[0].id
      // 重新拉取时保留已选中的家人，别让"切回来一趟"就把选择清掉
      const selectedId = this.data.boundTargetId || this.data.targetProfileId
      const picked = care.find((p) => p.id === selectedId) || (!selectedId && care.length === 1 ? care[0] : null)
      this.setData({
        profiles: own,
        ownLabel: (own.find(p => p.id === current) || {}).label || '',
        familyLabel: picked ? picked.label : '',
        ownIndex: Math.max(0, own.findIndex(p => p.id === current)),
        familyIndex: Math.max(0, care.indexOf(picked)),
        profileId: current || '',
        ownProfileName: (own.find(p => p.id === current) || {}).displayName || '',
        careProfiles: care,
        familyPlanProfiles: profileOptions(targetsFor('VIEW_REMINDERS')),
        // 只有一位可代建的家人时直接选中：这是最常见的场景，不该再让用户点一次
        targetProfileId: picked ? picked.id : selectedId,
        targetProfileName: picked ? picked.displayName : '',
        targetManaged: !!(picked && picked.managed)
      })
    }).catch(() => {
      if (seq === this.profileLoadSeq) this.profileLoadFailed = true
    }).finally(() => {
      if (seq === this.profileLoadSeq) {
        this.profileRequest = null
        this.setData({ profilesLoading: false, profilesError: this.profileLoadFailed, familyError: this.relationsFailed })
      }
    })
    return this.profileRequest
  },

  selectRecipient(e) {
    if (this.data.busy) return
    const index = Number(e.detail.value)
    if (this.data.purpose === 'family') {
      const target = this.data.careProfiles[index]
      if (target) this.setRecipient(target)
    } else {
      const own = this.data.profiles[index]
      if (own && own.id !== this.data.profileId) this.changeRecipient({ profileId: own.id, ownProfileName: own.displayName, ownLabel: own.label, ownIndex: index })
    }
  },

  beginPublication({ profileId, replace }) {
    if (this.data.busy || !profileId) return wx.showToast({ title: '请稍后从原计划重试', icon: 'none' })
    const start = () => {
      this.resetAll()
      this.setData({ purpose: 'family', targetProfileId: profileId, boundTargetId: replace ? profileId : '',
        targetProfileName: '', targetManaged: false, replacement: replace || null })
      this.loadProfiles()
      this.scrollToId('pa-top')
    }
    const dirty = hasInput(this.data)
    if (!dirty || this.data.sent || this.data.savedOpen) return start()
    wx.showModal({ title: '开始录入新计划？', content: '继续会清空当前未保存的输入。取消可先保存草稿。',
      confirmText: '继续录入', success: r => { if (r.confirm) start() } })
  },

  chooseCareProfile(e) {
    this.setRecipient(this.data.careProfiles.find(p => p.id === e.currentTarget.dataset.id))
  },

  changeRecipient(patch) {
    const d = this.data
    if (d.busy || d.scanBusy || d.recording || d.transcribing || d.replacement || d.sent || d.savedOpen) return
    const apply = () => {
      this.clearFeedback()
      this.setData({ ...patch, choosingPlanProfile: false, boundTargetId: '' })
      if (patch.purpose === 'family') this.loadProfiles()
    }
    if (!hasInput(d)) return apply()
    const original = d.purpose === 'family' ? d.targetProfileId : d.profileId
    wx.showModal({ title: '更换用药人？',
      content: '切换会放弃未保存的内容。已保存的草稿仍归原档案，可取消并先保存草稿。',
      confirmText: '放弃修改', success: res => {
        if (!res.confirm || this.data.busy || original !== (this.data.purpose === 'family'
          ? this.data.targetProfileId : this.data.profileId)) return
        this.resetAll()
        this.applyMethod('MANUAL')
        apply()
      } })
  },

  setRecipient(target) {
    const profile = target && this.data.careProfiles.find(p => p.id === target.id)
    if (!profile || profile.id === this.data.targetProfileId) return
    this.changeRecipient({
      familyIndex: this.data.careProfiles.indexOf(profile),
      familyLabel: profile.label,
      targetProfileId: profile.id,
      targetProfileName: profile.displayName,
      targetManaged: !!profile.managed
    })
  },

  goFamilyAuth() {
    wx.navigateTo({ url: '/pages/family/family' })
  },

  createProfile() {
    wx.navigateTo({ url: '/pages/profiles/profiles' })
  },

  /* ---------- 用途与录入方式 ---------- */

  setPurpose(e) {
    if (this.data.busy || e.currentTarget.dataset.mode === this.data.purpose) return
    if (this.data.replacement) return wx.showToast({ title: '替换计划时不能更换用药人', icon: 'none' })
    this.changeRecipient({ purpose: e.currentTarget.dataset.mode })
  },

  applyMethod(id, candidates = [blankCandidate()]) {
    const method = METHODS.find(m => m.id === id) || METHODS[0]
    this.setData({
      sourceType: method.id,
      currentMethod: method,
      imageMode: IMAGE_TYPES.includes(method.id),
      sourceHint: method.hint || '',
      text: '', textCount: 0, filePath: '', showOriginal: false,
      formError: '', errorId: '', inventoryError: '', inventoryErrorIndex: -1,
      consent: false,
      draftId: '',
      draftFeedback: '',
      draftFailed: false,
      draftReady: id === 'MANUAL',
      originalText: '',
      model: '',
      stage: id === 'MANUAL' ? 2 : 1,
      candidates
    })
  },

  chooseMethod(e) {
    const id = e.currentTarget.dataset.id
    if (this.data.busy || this.data.scanBusy || this.data.transcribing || this.data.recording || id === this.data.sourceType) return
    const switchTo = () => {
      if (this.data.draftId && !this.data.replacement) this.setData({ boundTargetId: '' })
      this.applyMethod(id)
    }
    if (!hasInput(this.data)) return switchTo()
    wx.showModal({
      title: '切换录入方式？',
      content: '切换会清空本次未保存的内容。已保存的草稿仍可在「我的草稿」中查看。',
      confirmText: '切换',
      success: res => { if (res.confirm) switchTo() }
    })
  },

  locateMedicine(e) {
    this.scrollToId('name-' + e.currentTarget.dataset.index)
  },

  reviseSource() {
    if (this.data.busy) return
    wx.showModal({
      title: '重新提取？', content: '未保存的修改会丢失，已提取的草稿仍可在「我的草稿」中查看。',
      confirmText: '继续', success: res => {
        if (!res.confirm) return
        this.setData({ draftReady: false, draftId: '', consent: false, stage: 1,
          candidates: [blankCandidate()], originalText: '', showOriginal: false, draftFeedback: '' })
        this.loadDrafts()
        this.scrollToId('source-entry')
      }
    })
  },

  toggleOriginal() {
    this.setData({ showOriginal: !this.data.showOriginal })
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
    this.resumeDraftById(draft.id)
  },

  /**
   * 从「我的用药计划 → 待核对草稿」恢复草稿。
   *
   * 入口在另一个页面，拿不到组件的 drafts 下标，因此按 id 取；
   * 当前正在编辑另一份时仍保留「先处理当前草稿」的保护，避免未保存的修改被静默覆盖。
   */
  resumeDraftById(id) {
    if (!id || this.data.busy) return
    if (this.data.draftId === id) {
      // 同一份草稿：保存后组件里仍保留着它，滚回核对区即可继续
      if (this.scrollToId) this.scrollToId('review-head')
      return
    }
    if (this.data.draftId) {
      wx.showToast({ title: '请先处理当前草稿', icon: 'none' })
      return
    }
    if (!hasInput(this.data) && !this.data.replacement) return this.restoreDraft(id)
    wx.showModal({
      title: '打开另一份草稿？', content: '当前未保存的内容会丢失。', confirmText: '打开',
      success: res => { if (res.confirm) this.restoreDraft(id) }
    })
  },

  /** 按草稿 id 拉取详情并回填成可编辑状态；家人代录要先确保授权档案已加载 */
  restoreDraft(id) {
    this.setData({ draftsOpen: false, busy: true })
    return this.loadProfiles()
      .then(() => api.getPlanDraft(id))
      .then((detail) => {
        // 先把录入方式切回草稿的来源（语音/拍照/文本/表单），再回填候选内容；
        // MANUAL 草稿没有候选时 applyDraft 会给出一张空白卡，用户接着填即可
        this.applyMethod(
          METHODS.some((m) => m.id === detail.sourceType) ? detail.sourceType : 'LONG_TEXT'
        )
        this.setData({ replacement: null })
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
        require('../../utils/speech-focus').microphone(false)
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

    require('../../utils/speech-focus').stop()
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
    require('../../utils/speech-focus').microphone(true)
    this.recordArmed = true
    try {
      this.recorder.start(audio.recordOptions(RECORD_SECONDS * 1000))
    } catch (err) {
      require('../../utils/speech-focus').microphone(false)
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
    this.approval = null
    if (this.recordArmed) require('../../utils/speech-focus').microphone(false)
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
    require('../../utils/speech-focus').microphone(false)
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
    const approval = this.approval = {}
    audio.toWav(res.tempFilePath).then(async (result) => {
      if (this.approval !== approval) return
      if (result.kind === 'webm') {
        wx.showToast({ title: '开发者工具不支持录音，请用手机预览', icon: 'none', duration: 2600 })
        return
      }
      const allowed = await require('../../utils/media-approval')('voice')
      if (allowed && this.approval === approval) this.transcribe(result.path)
    }).catch(() => wx.showToast({ title: '语音转换失败，请重试', icon: 'none' }))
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
    if (this.data.purpose === 'own' && (!this.data.profileId ||
        (this.data.profiles.length && !this.data.profiles.some(p => p.id === this.data.profileId && p.canAddPlan !== false)))) {
      wx.showToast({ title: '请先选择本人用药档案', icon: 'none' })
      return
    }
    if (this.data.purpose === 'family' && !this.data.careProfiles.some(p => p.id === this.data.targetProfileId)) {
      this.scrollToId('family-profile')
      wx.showToast({ title: '请先选择有代录权限的家人档案', icon: 'none' })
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
    const profileId = this.data.purpose === 'own' ? this.data.profileId : this.data.targetProfileId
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
      // 模型给的是自由文本，能解析出的时机和用量才回填。
      // 解析不到就保持结构化字段为空，原文仍显示在卡片里，不替用户改写
      const parsedDose = parseDosage(base.dosageText)
      base.timing = parsedDose.timing
      base.doseAmount = p.doseAmount == null ? parsedDose.doseAmount : String(p.doseAmount)
      base.doseUnit = p.doseUnit || parsedDose.doseUnit
      base.doseUnitIndex = Math.max(0, STOCK_UNITS.indexOf(base.doseUnit))
      base.quantityUnit = p.quantityUnit || ''
      base.quantityUnitIndex = Math.max(0, STOCK_UNITS.indexOf(base.quantityUnit))
      base.packageSize = p.packageSize == null ? '' : String(p.packageSize)
      base.packageCount = p.packageCount == null ? '' : String(p.packageCount)
      base.expiryDate = p.expiryDate || ''
      const total = stockTotalOf(base)
      base.stockTotalText = total != null && base.quantityUnit ? amountText(total) + ' ' + base.quantityUnit : ''
      // 本表单生成的用法摘要随日期、次数更新。识别的自由文本保留原文。
      base.structured = this.data.sourceType === 'MANUAL' && !!base.doseAmount &&
        /^(?:(?:饭前服|饭后服|睡前服|服药时间不限)，)?一次 [0-9.]+ [^，]+，(?:每日 |每 \d+ 天，服药日 )\d+ 次，共 \d+ 天$/.test(base.dosageText)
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
    const purpose = draft.purpose === 'FAMILY_OTC'
      ? 'family'
      : (draft.purpose === 'USER' ? 'own' : this.data.purpose)
    const patch = {
      draftId: draft.id,
      errorId: '', formError: '', inventoryError: '', inventoryErrorIndex: -1,
      draftFeedback: '',
      draftFailed: false,
      draftReady: true,
      originalText: draft.originalText || '',
      model: draft.model || '',
      candidates,
      stage: 2,
      purpose
    }
    if (draft.profileId && purpose === 'own') {
      patch.ownIndex = Math.max(0, this.data.profiles.findIndex(p => p.id === draft.profileId))
      patch.profileId = draft.profileId
      patch.ownLabel = (this.data.profiles.find(p => p.id === draft.profileId) || {}).label || ''
      patch.ownProfileName = (this.data.profiles.find(p => p.id === draft.profileId) || {}).displayName || ''
    }
    if (draft.startReminder != null) patch.startReminder = !!draft.startReminder
    // 从草稿列表恢复时清除先前的替换对象，当前提取流程保留原计划。
    patch.boundTargetId = purpose === 'family' ? (draft.profileId || (this.data.replacement && this.data.boundTargetId) || '') : ''
    if (purpose === 'family') {
      patch.targetProfileId = patch.boundTargetId || draft.targetProfileId || ''
      const recipient = this.data.careProfiles.find(p => p.id === patch.targetProfileId)
      patch.targetProfileName = recipient ? recipient.displayName : ''
      patch.familyLabel = recipient ? recipient.label : ''
      patch.targetManaged = !!(recipient && recipient.managed)
    }
    this.setData(patch)
    if (purpose === 'family') this.loadProfiles()
    setTimeout(() => this.scrollToId('review-head'), 120)
  },

  /* ---------- 草稿编辑 ---------- */

  onField(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    const field = e.currentTarget.dataset.field
    const patch = {}
    patch['candidates[' + index + '].' + field] = e.detail.value
    if (field === 'medicineName') {
      patch['candidates[' + index + '].medicineId'] = ''
      patch['candidates[' + index + '].customOtcConfirmed'] = false
    }
    if (field === 'durationDays') {
      patch['candidates[' + index + '].endDate'] = endDateOf(this.data.candidates[index].startDate, e.detail.value)
    }
    this.setData(patch)
    // 持续天数也是用法用量的一部分（共 N 天），改了要同步拼好的文案
    if (field === 'durationDays') this.syncDosage(index)
  },

  /* ---------- 草稿：用法用量 ---------- */

  /** 饭前 / 饭后 / 睡前 / 不限，再点一次取消 */
  pickTiming(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    const timing = e.currentTarget.dataset.timing
    const current = this.data.candidates[index].timing
    this.setData({ ['candidates[' + index + '].timing']: current === timing ? '' : timing })
    this.syncDosage(index, true)
  },

  onDoseInput(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['candidates[' + index + '].doseAmount']: e.detail.value })
    this.syncDosage(index, true)
  },

  onDoseUnitChange(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    const unitIndex = Number(e.detail.value) || 0
    const unit = unitIndex > 0 ? this.data.doseUnits[unitIndex] || '' : ''
    const patch = {
      ['candidates[' + index + '].doseUnit']: unit,
      ['candidates[' + index + '].doseUnitIndex']: unitIndex
    }
    this.setData(patch)
    this.syncDosage(index, true)
    this.recalcStock(index)
  },

  /**
   * 数量单位也用 picker：手输「片/盒/袋」既容易写错，也会让统计口径对不上。
   * 库存单位由用户单独选择。
   */
  onQuantityUnitChange(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    const unitIndex = Number(e.detail.value) || 0
    const unit = unitIndex > 0 ? this.data.stockUnits[unitIndex] || '' : ''
    this.setData({
      ['candidates[' + index + '].quantityUnit']: unit,
      ['candidates[' + index + '].quantityUnitIndex']: unitIndex
    })
    this.recalcStock(index)
  },

  /* ---------- 草稿：库存 ---------- */

  /** 规格与盒数任一项变化都要重算合计，避免用户自己乘错或漏乘 */
  onStockInput(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    const field = e.currentTarget.dataset.field
    this.setData({ ['candidates[' + index + '].' + field]: e.detail.value })
    this.recalcStock(index)
  },

  recalcStock(index) {
    const candidate = this.data.candidates[index]
    if (!candidate) return
    const total = stockTotalOf(candidate)
    const unit = candidate.quantityUnit
    this.setData({
      ['candidates[' + index + '].totalQuantity']: total == null ? '' : String(total),
      ['candidates[' + index + '].stockTotalText']: total == null || !unit ? '' : amountText(total) + ' ' + unit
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
    if (candidate.doseAmount) parts.push('一次 ' + candidate.doseAmount + (candidate.doseUnit ? ' ' + candidate.doseUnit : ''))
    if ((candidate.times || []).length) parts.push((intervalOrOne(candidate.intervalDays) === 1 ? '每日 ' : '每 ' + candidate.intervalDays + ' 天，服药日 ') + candidate.times.length + ' 次')
    if (candidate.durationDays) parts.push('共 ' + candidate.durationDays + ' 天')
    this.setData({
      ['candidates[' + index + '].dosageText']: parts.join('，'),
      ['candidates[' + index + '].structured']: true
    })
  },

  /* ---------- 草稿：时间 / 疗程 ---------- */

  onFrequency(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    const frequencyIndex = Number(e.detail.value)
    if (!FREQUENCIES[frequencyIndex]) return
    this.setData({
      ['candidates[' + index + '].intervalDays']: String(frequencyIndex + 1),
      ['candidates[' + index + '].frequencyIndex']: frequencyIndex
    })
    this.syncDosage(index)
  },

  changeSlots(index, slots) {
    this.clearFeedback()
    const item = this.data.candidates[index]
    this.replaceCandidate(index, withTimes(item, slots))
    this.syncDosage(index)
  },

  onCount(e) {
    const index = Number(e.currentTarget.dataset.index)
    const item = this.data.candidates[index]
    const count = Number(e.detail.value)
    if (!count || !COUNTS[count] || count === item.slots.length) return
    const next = item.times.slice(0, count)
    while (next.length < count) next.push('')
    if (count >= item.times.length) return this.changeSlots(index, next)
    wx.showModal({
      title: '减少服用次数？',
      content: '将移除 ' + item.times.slice(count).join('、') + '。也可取消后单独删除指定时间。',
      confirmText: '移除',
      success: res => {
        if (res.confirm) this.changeSlots(index, next)
        else this.setData({ ['candidates[' + index + '].slots']: item.slots.slice() })
      }
    })
  },

  onTime(e) {
    const { index, slot } = e.currentTarget.dataset
    const item = this.data.candidates[index]
    const time = normalizeTime(e.detail.value)
    if (!TIME_PATTERN.test(time) || !item || !item.slots[slot] || item.slots[slot].time === time) return
    if (item.times.includes(time)) {
      wx.showToast({ title: time + ' 已添加，请选其他时间', icon: 'none' })
      return
    }
    const next = item.slots.map(s => s.time)
    next[slot] = time
    this.changeSlots(index, next)
  },

  removeTime(e) {
    const { index, slot } = e.currentTarget.dataset
    const next = this.data.candidates[index].slots.map(s => s.time)
    next.splice(Number(slot), 1)
    this.changeSlots(index, next)
  },

  replaceCandidate(index, next) {
    this.setData({ ['candidates[' + index + ']']: next })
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
    this.clearFeedback()
    const item = e.currentTarget.dataset.item
    if (!item) return
    const index = this.data.pickerIndex
    this.setData({
      ['candidates[' + index + '].medicineId']: item.id,
      ['candidates[' + index + '].medicineName']: item.displayName,
      // 目录内的药不需要再勾"目录外药品"声明，留着反而让人以为还要补证明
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
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    const patch = {}
    patch['candidates[' + index + '].startDate'] = e.detail.value
    patch['candidates[' + index + '].endDate'] = endDateOf(e.detail.value, this.data.candidates[index].durationDays)
    this.setData(patch)
  },

  onExpiry(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['candidates[' + index + '].expiryDate']: e.detail.value })
  },

  /** 允许在草稿中清空有效期。 */
  clearExpiry(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    this.setData({ ['candidates[' + index + '].expiryDate']: '' })
  },

  toggleOtc(e) {
    this.clearFeedback()
    const index = Number(e.currentTarget.dataset.index)
    const patch = {}
    patch['candidates[' + index + '].customOtcConfirmed'] = !this.data.candidates[index].customOtcConfirmed
    this.setData(patch)
  },

  addCandidate() {
    if (this.data.busy || this.data.scanBusy || this.data.replacement) return
    if (this.data.candidates.length >= MAX_CANDIDATES) {
      wx.showToast({ title: '最多 12 种药品，请分批提交', icon: 'none' })
      return
    }
    const candidates = this.data.candidates.concat([blankCandidate()])
    this.clearFeedback()
    this.setData({ candidates }, () => this.scrollToId('name-' + (candidates.length - 1)))
  },

  removeCandidate(e) {
    if (this.data.busy || this.data.scanBusy || this.data.candidates.length < 2) return
    const index = Number(e.currentTarget.dataset.index)
    const name = this.data.candidates[index].medicineName || '第 ' + (index + 1) + ' 种药品'
    wx.showModal({
      title: '移除药品？', content: '从本次录入中移除「' + name + '」。', confirmText: '移除',
      success: res => {
        if (!res.confirm) return
        this.setData({ candidates: this.data.candidates.filter((_, i) => i !== index),
          errorId: '', formError: '', inventoryError: '', inventoryErrorIndex: -1 })
      }
    })
  },

  /* ---------- 保存 ---------- */

  /** 保存计划与开启提醒是两件事：允许先存下来，稍后在计划列表里开启 */
  toggleStartReminder(e) {
    this.clearFeedback()
    if (this.data.busy) return
    this.setData({ startReminder: e.detail.value })
  },

  clearFeedback() {
    if (this.data.errorId || this.data.inventoryError || this.data.draftFeedback) {
      this.setData({ errorId: '', formError: '', inventoryError: '', inventoryErrorIndex: -1, draftFeedback: '' })
    }
  },

  /**
   * 收集并校验核对区，返回后端需要的候选结构。
   * 校验失败时已经 toast 提示，返回 null；确认发送与保存草稿共用这一份规则。
   */
  collectPlans(onInvalid = (title, duration) => wx.showToast({ title, icon: 'none', duration }), final = false) {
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
        totalQuantity: stockTotal,
        packageSize: numberOrNull(p.packageSize),
        packageCount: numberOrNull(p.packageCount),
        // 不替用户填写库存单位。
        quantityUnit: textOrNull(p.quantityUnit),
        expiryDate: p.expiryDate || null
      }
    })

    if (!plans.length) {
      onInvalid('请至少填写一种药品')
      return null
    }
    this.clearFeedback()
    for (let i = 0; i < plans.length; i++) {
      const p = plans[i]
      const item = this.data.candidates[i]
      const fail = (section, reason) => {
        const id = section + '-' + i
        const message = '第 ' + (i + 1) + ' 种药品：' + reason
        this.setData({ errorId: id, formError: message })
        this.scrollToId(id)
        onInvalid(message, 2800)
        return null
      }
      if (!p.medicineName) return fail('name', '请输入药品名称')
      if (!p.medicineId && !p.customOtcConfirmed) return fail('name', '请核对药名并勾选确认')
      if (!p.dosageText || (p.doseAmount == null && item.structured)) return fail('dose', '请填写每次用量和单位')
      if (p.doseAmount != null && (!Number.isFinite(p.doseAmount) || p.doseAmount <= 0 || p.doseAmount > 100000)) {
        return fail('dose', '每次用量须大于 0，最多两位小数，不超过 100000')
      }
      if (p.doseAmount != null && !p.doseUnit) return fail('dose', '请选择每次用量的单位')
      if (!endDateOf(p.startDate, 1) || (this.data.today && p.startDate < this.data.today)) {
        return fail('period', '请从今天起选择开始日期')
      }
      if (this.data.latestStart && p.startDate > this.data.latestStart) return fail('period', '开始日期请选在两年内')
      if (!Number.isInteger(p.durationDays) || p.durationDays < 1 || p.durationDays > 365) return fail('period', '持续天数请填 1 至 365 的整数')
      if (!Number.isInteger(p.intervalDays) || p.intervalDays < 1 || p.intervalDays > 30) return fail('schedule', '请选择服用频率')
      if (!p.times.length || (item.slots && item.slots.length !== p.times.length) || p.times.length > 8 ||
        p.times.some(t => !TIME_PATTERN.test(t))) return fail('schedule', '请选择服用次数，并填齐每次的具体时刻')
      if (p.packageSize != null && positiveNumber(item.packageSize) == null) return fail('stock', '每盒／袋数量须为正数，最多两位小数，不超过 100000')
      if (p.packageCount != null && positiveInteger(item.packageCount) == null) return fail('stock', '盒／袋数须为 1 至 1000 的整数')
      if (p.packageSize != null && p.packageCount != null && p.totalQuantity == null) return fail('stock', '库存合计不能超过 100000')
      if (p.expiryDate && !endDateOf(p.expiryDate, 1)) return fail('stock', '请核对有效期')
      if (final && !this.requireInventory([p], i)) return null
    }
    return plans
  },

  /** 与确认共用的原文快照：草稿里保留一份可读的计划文本 */
  manualTextOf(plans) {
    return plans
      .map((p) => p.medicineName + '\n用法用量：' + p.dosageText + '\n时刻：' + p.times.join('、') +
        '\n' + p.startDate + '起，共' + p.durationDays + '天，' +
        (p.intervalDays > 1 ? '每' + p.intervalDays + '天服用。' : '每天服用。'))
      .join('\n\n')
  },

  /**
   * 保存为草稿：只写回 PENDING 草稿，不创建计划、不发送给任何人。
   * 这样家属可以先核对一部分，稍后从「待核对草稿」继续，不会丢掉刚改过的药名与时间。
   */
  async saveDraft() {
    if (this.data.busy || this.data.scanBusy || this.draftSavePending) return
    this.setData({ draftFeedback: '', draftFailed: false })
    if (this.data.sourceType !== 'MANUAL' && !this.data.draftId) {
      this.setData({ draftFeedback: '请先提取当前资料并核对草稿', draftFailed: true })
      return
    }
    if (this.data.purpose === 'own' && (!this.data.profileId ||
        (this.data.profiles.length && !this.data.profiles.some(p => p.id === this.data.profileId && p.canAddPlan !== false)))) {
      this.scrollToId('own-profile')
      wx.showToast({ title: '请选择档案', icon: 'none' })
      this.setData({ draftFeedback: '请选择档案', draftFailed: true })
      return
    }
    const plans = this.collectPlans(message => this.setData({ draftFeedback: message, draftFailed: true }))
    if (!plans) return

    this.draftSavePending = true
    this.setData({ busy: true, draftSaving: true })
    const family = this.data.purpose === 'family'
    const targetProfileId = family ? (this.data.targetProfileId || null) : null
    const startReminder = this.data.startReminder
    let id = this.data.draftId
    try {
      if (!id) {
        const draft = await api.createManualPlanDraft({
          profileId: family ? targetProfileId : this.data.profileId,
          familyMode: family,
          text: this.manualTextOf(plans)
        })
        if (!draft || !draft.id) throw new Error('草稿服务返回异常，请重试')
        id = draft.id
        // 后续更新失败时复用已有草稿，避免重试另建一份。
        this.setData({ draftId: id, boundTargetId: family ? targetProfileId || '' : '' })
      }
      const updated = await api.updatePlanDraft(id, { plans, targetProfileId, startReminder })
      if (!updated || updated.id !== id) throw new Error('草稿服务返回异常，请重试')
      this.setData({
        draftReady: true,
        stage: 2,
        draftFeedback: '草稿已保存，可在「计划列表 → 待核对草稿」继续编辑。'
      })
      this.loadDrafts()
      this.showDraftSaved()
    } catch (error) {
      const message = error && (error.status || error instanceof Error) ? error.message : ''
      this.setData({ draftFeedback: message || '草稿未能保存，请检查网络后重试。', draftFailed: true })
      this.scrollToId('draft-result')
    } finally {
      this.draftSavePending = false
      this.setData({ busy: false, draftSaving: false })
    }
  },

  showDraftSaved() {
    const toast = () => wx.showToast({ title: '草稿已保存', icon: 'success' })
    try {
      wx.showModal({
        title: '已保存为草稿',
        content: '核对内容已保存，可在「计划列表 → 待核对草稿」里继续编辑或发送。',
        confirmText: '计划列表',
        cancelText: '继续核对',
        success: (res) => {
          if (res.confirm) this.triggerEvent('openplans', { purpose: 'own' })
        },
        fail: toast
      })
    } catch (error) {
      toast()
    }
  },

  requireInventory(plans, offset = 0) {
    for (let i = 0; i < plans.length; i++) {
      const p = plans[i]
      const missing = []
      if (p.packageSize == null) missing.push('每盒／袋规格')
      if (!p.quantityUnit) missing.push('计量单位')
      if (p.packageCount == null) missing.push('盒／袋数')
      if (!p.expiryDate) missing.push('有效期')
      if (!missing.length) continue
      const message = '第 ' + (offset + i + 1) + ' 种药品「' + p.medicineName + '」请补录' + missing.join('、')
      this.setData({ inventoryErrorIndex: offset + i, inventoryError: message })
      this.scrollToId('stock-' + (offset + i))
      wx.showToast({ title: message, icon: 'none', duration: 3000 })
      return false
    }
    if (this.data.inventoryError) this.setData({ inventoryError: '', inventoryErrorIndex: -1 })
    return true
  },

  save() {
    if (this.data.busy || this.data.scanBusy || this.profileRequest) return
    if (this.data.profilesError) {
      this.scrollToId(this.data.purpose === 'own' ? 'own-profile' : 'family-profile')
      wx.showToast({ title: '档案加载失败，请先重试', icon: 'none' })
      return
    }
    if (this.data.sourceType !== 'MANUAL' && !this.data.draftId) {
      wx.showToast({ title: '请先提取当前资料并核对草稿', icon: 'none' })
      return
    }
    if (this.data.purpose === 'own' && (!this.data.profileId ||
        (this.data.profiles.length && !this.data.profiles.some(p => p.id === this.data.profileId && p.canAddPlan !== false)))) {
      this.scrollToId('own-profile')
      wx.showToast({ title: '请选择档案', icon: 'none' })
      return
    }

    if (this.data.purpose === 'family') {
      if (!this.data.careProfiles.length) {
        this.scrollToId('family-profile')
        wx.showToast({ title: '请先在「家庭与照护」里取得代录授权', icon: 'none', duration: 2600 })
        return
      }
      if (!this.data.careProfiles.some((p) => p.id === this.data.targetProfileId)) {
        this.scrollToId('family-profile')
        wx.showToast({ title: '请选择有权限的被照护档案', icon: 'none' })
        return
      }
    }

    const plans = this.collectPlans(undefined, true)
    if (!plans) return
    const family = this.data.purpose === 'family'
    const sendToFamily = family && !this.data.targetManaged
    const startReminder = this.data.startReminder
    const who = this.data.familyLabel || this.data.targetProfileName || '被照护人'
    const old = this.data.replacement
    if (old && (!sendToFamily || plans.length !== 1)) return wx.showToast({ title: '替换时请只录入一种药品', icon: 'none' })
    const selfLabel = this.data.ownLabel || '本人档案'
    const destination = family ? who + '的档案' : selfLabel
    const content = sendToFamily
      ? '将向 ' + who + ' 发送 ' + plans.map(p => p.medicineName).join('、') + ' 的用药计划。' + (startReminder
        ? '对方核对并确认接收后，按计划开启提醒。'
        : '对方核对并确认接收后，只保存计划，暂不开启提醒。')
      : startReminder
        ? '将在「' + destination + '」创建 ' + plans.length + ' 个用药计划，并开启该档案的提醒。请核对药名、用量、疗程和时间。'
        : '将在「' + destination + '」保存 ' + plans.length + ' 个用药计划，暂不开启提醒。'

    const confirmContent = content + (old ? ' 将替换「' + old.label + '」。确认前原计划照常执行，确认后取消原计划后续提醒。' :
      sendToFamily ? ' 补充计划，保留旧计划。' : '')
    const confirmTextValue = sendToFamily ? '发送' : '确认保存'
    const draftId = this.data.draftId
    const confirmSave = (title, body, confirmText, cancelText) => wx.showModal({
      title, content: body, confirmText, cancelText: cancelText || '取消',
      success: (res) => {
        if (!res.confirm) return
        const d = this.data
        if (draftId !== d.draftId || family !== (d.purpose === 'family') ||
            checkProfileId !== (family ? d.targetProfileId : d.profileId) ||
            sendToFamily !== (family && !d.targetManaged) || startReminder !== d.startReminder ||
            JSON.stringify(this.collectPlans(undefined, true)) !== JSON.stringify(plans)) {
          return wx.showToast({ title: '内容已变更，请重新核对', icon: 'none' })
        }
        return this.doConfirm(plans)
      }
    })

    // 冲突预检失败时不放行保存；这是保存前最后一道提醒，不能静默跳过。
    const checkProfileId = family ? this.data.targetProfileId : this.data.profileId
    this.setData({ busy: true, draftFeedback: '', draftFailed: false })
    return api.checkPlanConflicts({
      profileId: checkProfileId,
      excludePlanId: old ? old.id : null,
      plans
    }).then((result) => {
      this.setData({ busy: false })
      if (!result || !Array.isArray(result.conflicts) || !Array.isArray(result.warnings)) throw new Error('冲突检查结果异常，请重试')
      const summary = planConflict.summarize(result)
      if (summary.blocked) {
        return wx.showModal({
          title: summary.title, content: summary.content, showCancel: false, confirmText: summary.confirmText
        })
      }
      if (!summary.empty) {
        return confirmSave(summary.title, planConflict.appendTo(confirmContent, result),
          summary.confirmText, '返回修改')
      }
      return confirmSave('核对并确认', confirmContent, confirmTextValue)
    }).catch((err) => {
      const message = err.status === 404 && err.code === 'NOT_FOUND'
        ? '当前服务缺少用药冲突检查接口，请更新并重启后端再保存。'
        : err.message || '冲突检查失败，请稍后重试'
      this.setData({ busy: false, draftFailed: true, draftFeedback: message + ' 填写内容已保留。' })
      this.scrollToId('draft-result')
      wx.showToast({ title: message, icon: 'none' })
    })
  },

  doConfirm(plans) {
    if (this.data.busy || this.data.sent || this.data.savedOpen) return
    const old = this.data.replacement
    this.setData({ busy: true })
    const startReminder = this.data.startReminder
    // 只走照护授权直发：接收账号由后端从档案归属解析，不生成或填写任何码
    const targetProfileId = this.data.purpose === 'family' ? this.data.targetProfileId : null
    const manualText = this.manualTextOf(plans)

    const prepare = this.data.draftId
      ? Promise.resolve(this.data.draftId)
      : api.createManualPlanDraft({
          profileId: this.data.purpose === 'own' ? this.data.profileId : targetProfileId,
          familyMode: this.data.purpose === 'family',
          text: manualText
        }).then((draft) => {
          if (!draft || !draft.id) throw new Error('未收到草稿编号')
          this.setData({ draftId: draft.id, boundTargetId: targetProfileId || '' })
          return draft.id
        })

    return prepare
      .then((id) =>
        api.confirmPlanDraft(id, {
          confirmed: true,
          targetProfileId,
          plans,
          replacesPlanId: old ? old.id : null,
          replacesRevision: old ? old.revision : null,
          startReminder
        })
      )
      .then((result) => {
        const send = this.data.purpose === 'family' && !this.data.targetManaged
        if (!result || (send ? !result.inviteCode : !result.planIds || !result.planIds.length)) throw new Error('未确认保存结果，请刷新核对')
        this.setData({ busy: false, stage: 3, replacement: null })
        // 确认后该草稿已不再是待核对状态，同步刷新列表入口
        this.loadDrafts()
        if (this.data.purpose === 'family' && !(result && result.planIds && result.planIds.length)) {
          this.setData({
            sent: true,
            sentToName: (result && result.recipientName) || this.data.targetProfileName,
            targetProfileId: '',
            familyLabel: '', familyIndex: 0,
            targetProfileName: ''
          })
          this.scrollToId('pa-top')
          return
        }
        /*
         * 保存后清空核对区，结果改由结果卡呈现：
         * 用户看到的"表单被清空"必须同时配有"存了什么、状态是什么、去哪里管理"，
         * 否则清空只会被理解为内容丢失。
         */
        this.setData({
          savedOpen: true,
          savedTargetId: targetProfileId || this.data.profileId,
          savedTargetName: targetProfileId ? this.data.familyLabel : this.data.ownLabel,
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
          draftFeedback: '',
          draftFailed: false,
          boundTargetId: '',
          originalText: '',
          model: '',
          text: '',
          textCount: 0,
          filePath: '',
          consent: false,
          sent: false
        })
        this.scrollToId('saved-head')
      })
      .catch(err => {
        this.setData({ busy: false })
        wx.showToast({ title: err.message || '未成功，请核对后重试', icon: 'none' })
      })
  },

  /** 结果卡的主动作：计划保存后最需要看到的是列表里的状态，而不是另一个提醒列表 */
  goPlanList() {
    this.triggerEvent('openplans', {
      purpose: this.data.purpose,
      profileId: this.data.savedTargetId,
      profileName: this.data.savedTargetName
    })
  },

  scrollToId(id) {
    // scroll-into-view 设同一个值不会再次触发，先清空再设
    this.setData({ scrollInto: '' }, () => this.setData({ scrollInto: id }))
  },

  resetAll() {
    this.setData({
      replacement: null,
      errorId: '', formError: '', inventoryError: '', inventoryErrorIndex: -1, showOriginal: false,
      draftId: '',
      draftFeedback: '',
      draftFailed: false,
      boundTargetId: '',
      draftReady: this.data.sourceType === 'MANUAL',
      originalText: '',
      model: '',
      candidates: [blankCandidate()],
      stage: this.data.sourceType === 'MANUAL' ? 2 : 1,
      text: '',
      textCount: 0,
      filePath: '',
      consent: false,
      sent: false,
      sentToName: '',
      startReminder: true,
      savedOpen: false,
      savedTargetId: '',
      savedPlans: []
    })
  },

  /* ---------- 导航 ---------- */

  /** 左上角返回：退出计划录入助手，回到进入前的页面（默认用药提醒） */
  goBack() {
    if (this.data.busy || this.data.transcribing || this.data.scanBusy) {
      wx.showToast({ title: '正在处理，请稍候', icon: 'none' })
      return
    }
    this.abortRecording()
    const leave = () => this.triggerEvent('goback')
    if (this.data.careFont || this.data.sent || this.data.savedOpen || !hasInput(this.data)) return leave()
    wx.showModal({
      title: '返回上一页？', content: '离开后未保存的内容会丢失。可以先留在这里保存草稿。',
      confirmText: '离开', cancelText: '继续录入',
      success: res => { if (res.confirm) leave() }
    })
  },

  /** 顶部的「智能问答」是 AI 页内的模式切换，不跳页面 */
  goChat() {
    if (this.data.busy || this.data.transcribing || this.data.scanBusy) {
      wx.showToast({ title: '正在处理，请稍候', icon: 'none' })
      return
    }
    this.abortRecording()
    const leave = () => this.triggerEvent('gochat')
    if (this.data.careFont || this.data.sent || this.data.savedOpen || !hasInput(this.data)) return leave()
    wx.showModal({
      title: '返回智能问答？', content: '离开后未保存的内容会丢失。可以先留在这里保存草稿。',
      confirmText: '离开', cancelText: '继续录入',
      success: res => { if (res.confirm) leave() }
    })
  },

  async openPlanList() {
    if (this.data.busy || this.data.draftSaving || this.waitingForProfiles) return
    const purpose = this.data.purpose
    if (!this.profileRequest && (this.profileLoadFailed || (purpose === 'family' && this.relationsFailed))) {
      this.loadProfiles()
    }
    if (this.profileRequest) {
      this.waitingForProfiles = true
      await this.profileRequest
      this.waitingForProfiles = false
      if (this.profileRequest || this.data.purpose !== purpose || this.data.busy) return
    }
    if (this.profileLoadFailed) {
      wx.showToast({ title: '档案加载失败，请重试', icon: 'none' })
      return
    }
    if (this.data.purpose === 'own') {
      const own = this.data.profiles.find(p => p.id === this.data.profileId && p.isOwner)
      if (!own) {
        this.scrollToId('own-profile')
        wx.showToast({ title: '请先创建或选择本人档案', icon: 'none' })
        return
      }
      this.triggerEvent('openplans', { purpose: 'own', profileId: own.id })
      return
    }
    const id = this.data.boundTargetId || this.data.targetProfileId
    const target = this.data.familyPlanProfiles.find(p => p.id === id)
    if (target) return this.openFamilyPlans(target)
    if (this.relationsFailed) {
      wx.showToast({ title: '家人授权加载失败，请重试', icon: 'none' })
      if (id || !this.data.familyPlanProfiles.length) return
    } else if (id) wx.showToast({ title: '当前档案暂无查看权限', icon: 'none' })
    this.setData({ choosingPlanProfile: true })
  },

  closePlanProfiles() {
    this.setData({ choosingPlanProfile: false })
  },

  viewFamilyPlans(e) {
    if (this.data.purpose !== 'family' || this.profileRequest || this.profileLoadFailed) return
    const target = this.data.familyPlanProfiles.find(p => p.id === e.currentTarget.dataset.id)
    if (target) this.openFamilyPlans(target)
  },

  openFamilyPlans(target) {
    // 查看其他档案不改录入对象，尤其不能改动已经绑定档案的草稿。
    this.closePlanProfiles()
    this.triggerEvent('openplans', {
      purpose: 'family', profileId: target.id, profileName: target.displayName,
      readonly: !this.data.careProfiles.some(p => p.id === target.id)
    })
  },

  noop() {}
  }
})
