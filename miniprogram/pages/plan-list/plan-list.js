const inventory = require('../../utils/plan-stock')
const api = require('../../utils/api')
const fmt = require('../../utils/format')

const app = getApp()
const role = require('../../utils/profile-role')

/**
 * 计划列表与「过往计划」共用 /reminders/plan-history 的查询：
 * PLANS 是未删除计划的全集，其余是状态页签。
 * 不另建接口，是因为状态判定、权限与字段口径必须与历史页完全一致，
 * 两套查询迟早会把"未启用"和"已暂停"解释成不同的东西。
 */
const TABS = [
  { key: 'PLANS', label: '全部' },
  { key: 'ACTIVE', label: '提醒中' },
  { key: 'DISABLED', label: '未启用' },
  { key: 'PAUSED', label: '已暂停' },
  { key: 'ENDED', label: '已结束' }
]

const STATUS_CLASS = {
  ACTIVE: 'tag--blue',
  DISABLED: 'tag--green',
  PAUSED: 'tag--orange',
  ENDED: 'tag--gray',
  STOPPED: 'tag--gray',
  WITHDRAWN: 'tag--gray',
  DELETED: 'tag--red'
}

/** 草稿来源的显示名，与录入助手的六种方式一一对应 */
const SOURCE_LABELS = {
  VOICE: '语音录入',
  DRUG_PACKAGE: '药盒/药袋',
  PAPER: '纸质扫描',
  SCREENSHOT: '电子截图',
  LONG_TEXT: '长文本',
  MANUAL: '表单填写'
}

/**
 * 待核对草稿的展示信息。
 *
 * 摘要取原文压缩后的前 60 个字：草稿尚未生成计划，没有 medicineName 可直接展示；
 * 家人代录单独标出来，因为它确认后会发给对方，而不是存进当前档案。
 */
function decorateDraft(draft) {
  const summary = String(draft.summary || '').replace(/\s+/g, ' ').trim()
  return {
    id: draft.id,
    summary: summary
      ? (summary.length > 60 ? summary.slice(0, 60) + '…' : summary)
      : '空白草稿，尚未填写内容',
    sourceName: draft.purpose === 'FAMILY_OTC'
      ? '家人代录'
      : (SOURCE_LABELS[draft.sourceType] || '资料录入'),
    candidateText: (Number(draft.candidateCount) || 0) + ' 个药品',
    createdText: String(draft.createdAt || '').replace('T', ' ').slice(0, 16)
  }
}

function localToday() {
  const now = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  return now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate())
}

function decorate(item) {
  const times = item.times || []
  const interval = Number(item.intervalDays || 1)
  const duration = Number(item.durationDays || 0)
  const cycle = []
  if (duration > 0) cycle.push('共 ' + duration + ' 天')
  if (interval > 1) cycle.push('每 ' + interval + ' 天一次')
  const editableStatus = ['DISABLED', 'PAUSED', 'ACTIVE']
  // 暂停/恢复/停止提醒按服务端「提醒控制」权限显示，不再被编辑权限连带限制；
  // 永久停止用于「已保存但尚未开始执行」的计划，需要独立的 DELETE_OWN_REMINDER 授权。
  const canControl = item.canStop === true || (item.canStop === undefined && item.canManage)
  const beforeStart = !!item.startDate && item.startDate > localToday()
  const notStarted = item.historyStatus === 'DISABLED' || beforeStart
  return Object.assign({}, item, {
    key: item.id,
    statusCls: STATUS_CLASS[item.historyStatus] || 'tag--gray',
    timesText: times.length ? times.join(' / ') : '未记录时间点',
    periodText: (item.startDate || '—') + ' 至 ' + (item.endDate || '—'),
    cycleText: cycle.join(' · '),
    dosageLine: item.dosageText || item.frequencyText || '未记录用法用量',
    stockText: item.mixedUnits ? '多种库存单位，分开统计' : (item.remainingQuantity == null ? '库存未知，请补录' :
      '登记剩余 ' + item.remainingQuantity + ' ' + item.quantityUnit) +
      (item.expiryDate ? ' · 最早到期 ' + item.expiryDate : Number(item.remainingQuantity) === 0 && item.remainingQuantity != null ? '' : ' · 有效期待补录'),
    canEnable: item.canEnableReminder === true && item.historyStatus === 'DISABLED',
    canResume: canControl && item.historyStatus === 'PAUSED',
    canPause: canControl && item.historyStatus === 'ACTIVE',
    canEditTimes: item.canManage && editableStatus.includes(item.historyStatus),
    canTerminate: item.canTerminate === true && editableStatus.includes(item.historyStatus) && notStarted
  })
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  onFloatLayout: require('../../utils/ai-float').onFloatLayout,
  data: {
    tabs: TABS,
    status: 'PLANS',
    items: [],
    total: 0,
    page: 1,
    pageSize: 20,
    loading: true,
    // 保存后尚未确认的草稿：不属于「计划」，所以不混进下面的状态页签
    drafts: [],
    draftsLoading: false,
    /*
     * readonly：从「家庭与照护」关系卡进入，查看被照护人的档案。
     * 这类访问由照护关系授权（VIEW_REMINDERS），档案本身可能不在我的切换列表里，
     * 所以 profileId 必须由参数指定，也不能写回 app.globalData。
     */
    readonly: false,
    pageTitle: '我的用药计划',
    // 计划详情：点卡片就地展开，不另开页面，返回时列表位置不丢
    detailId: '',
    editor: null, stockSaving: false, stockError: '', stockSummary: {},
    managing: false,
    detail: null
  },

  onLoad(options) {
    const query = options || {}
    this.readonly = query.readonly === '1' || query.readonly === 1
    this.personName = query.name ? decodeURIComponent(query.name) : ''
    this.purpose = query.purpose || ''
    this.linkedPlan = query.profileId && query.planId || ''
    this.setData({ canRecord: !query.profileId && !this.readonly })
    this.explicitProfile = !!query.profileId || this.purpose === 'family'
    this.showDrafts = !this.explicitProfile || this.purpose === 'own'
    this.profileId = query.profileId || ''
    this.busy = false
    // 切换页签会连续发起请求；旧响应回来时不能覆盖当前页签的数据
    this.loadSeq = 0

    if (this.explicitProfile) {
      const title = this.purpose === 'own' ? '我的用药计划'
        : this.personName ? this.personName + '的用药计划'
          : this.purpose === 'family' ? '家人用药计划' : '档案用药计划'
      this.setData({
        readonly: this.readonly, scoped: !this.showDrafts, pageTitle: title,
        profileId: this.profileId, profileName: this.personName
      })
      wx.setNavigationBarTitle({ title })
    }
  },

  onShow() {
    if (require('../../utils/ai-media').returning(this)) return
    const seq = this.memberSeq = (this.memberSeq || 0) + 1
    this.loadSeq++
    this.detailSeq = (this.detailSeq || 0) + 1
    this.setData({ canSend: false, canRecord: false, tabs: TABS, members: [], items: [], drafts: [], total: 0, loading: true })
    return Promise.all([api.getMe(), api.listProfiles(), role.relations(api)]).then(([me, list, links]) => {
      if (seq !== this.memberSeq) return
      const members = role.members(list, links).filter(p => role.canView(p, me))
      const person = members.find(p => this.explicitProfile ? p.id === this.profileId
        : p.id === me.currentProfileId && p.isOwner) || (!this.explicitProfile && members.find(p => p.isOwner))
      if (!this.explicitProfile) {
        if (this.profileId && (!person || person.id !== this.profileId)) {
          this.setData({ detail: null, detailId: '', editor: null })
        }
        this.profileId = person ? person.id : ''
      }
      const name = person ? person.memberLabel : this.personName
      const pageTitle = name ? name + '的用药计划' : this.data.pageTitle
      this.setData({ members, memberIndex: Math.max(0, members.indexOf(person)), pageTitle,
        profileName: name, profileId: this.profileId,
        canRecord: !this.readonly && !!person && role.canAdd(person, me) && role.describe(person, me).key !== 'AUTHORIZED',
        canSend: !this.readonly && (!person || role.canAdd(person, me)) && links.some(r => r.profileId === this.profileId && r.myRole === 'CAREGIVER' &&
          r.status === 'ACTIVE' && (r.authorizations || []).includes('ADD_OTC_REMINDER')) })
      wx.setNavigationBarTitle({ title: pageTitle })
      if (this.showDrafts) this.loadDrafts()
      return this.load(false)
    }).catch(() => {
      if (seq === this.memberSeq) this.setData({ loading: false, loadError: true, detail: null, editor: null })
    })
  },

  switchMember(e) {
    const p = this.data.members[Number(e.detail.value)]
    if (!p || p.id === this.profileId || this.data.stockSaving || this.data.managing || this.sending) return
    const go = () => wx.redirectTo({ url: '/pages/plan-list/plan-list?profileId=' + encodeURIComponent(p.id)
      + (this.readonly ? '&readonly=1' : '') })
    if (!this.data.editor) return go()
    wx.showModal({ title: '切换到' + p.memberLabel + '？', content: '切换会放弃当前库存修改，可取消并先保存草稿。',
      confirmText: '放弃修改', success: res => { if (res.confirm) go() } })
  },

  async sendPlans() {
    if (!this.data.canSend || this.sending) return
    this.sending = true
    try {
      const id = this.profileId
      const choices = await api.listTransferablePlans(id)
      const create = () => {
        const app = getApp()
const role = require('../../utils/profile-role')
        app.globalData.carePlanTarget = id
        app.globalData.aiEntryMode = 'assistant'
        wx.switchTab({ url: '/pages/ai/ai' })
      }
      if (!choices.length) return create()
      wx.showActionSheet({ alertText: this.data.pageTitle, itemList: ['补发未接收的计划', '录入并发送新计划'], success: r => {
        if (r.tapIndex === 0) wx.navigateTo({ url: '/pages/family/family?sendId=' + encodeURIComponent(id) })
        else create()
      } })
    } catch (err) {
      wx.showToast({ title: '请检查授权后重试', icon: 'none' })
    } finally { this.sending = false }
  },

  async openStock() {
    const { detail, stockSaving, editor } = this.data
    if (!detail || !detail.canEdit || stockSaving || editor) return
    this.setData({ stockSaving: true, stockError: '' })
    try {
      const data = await api.planInventory(detail)
      this.verifyStock(data, detail)
      const form = inventory.begin(data)
      this.setData({ editor: form, stockSummary: inventory.summary(form) })
    } catch (e) {
      this.setData({ stockError: e.message || '库存读取失败，请重试' })
    } finally {
      this.setData({ stockSaving: false })
    }
  },

  verifyStock(data, detail) {
    if (!data || data.profileId !== this.profileId || data.planId !== detail.id ||
        data.medicineId !== detail.medicineId || !Array.isArray(data.boxes)) {
      throw new Error('计划信息已变化，请重新打开详情')
    }
  },

  changeStock(e) {
    const { field, index, action } = e.currentTarget.dataset
    const { editor, stockSaving } = this.data
    if (!editor || stockSaving) return
    const boxes = editor.boxes.slice()
    const next = { ...editor, boxes }
    if (action === 'add') boxes.push(inventory.box({ unit: editor.unit || boxes[0].unit }))
    else if (action === 'remove') {
      if (!boxes[index] || boxes[index].id || boxes.length <= 1) return
      boxes.splice(index, 1)
    } else if (index != null) boxes[index] = { ...boxes[index], [field]: e.detail.value }
    else next[field] = e.detail.value
    this.setData({ editor: next, stockSummary: inventory.summary(next), stockError: '' })
  },

  cancelStock() {
    if (!this.data.stockSaving) this.setData({ editor: null, stockError: '' })
  },

  async saveStock(e) {
    const { editor, detail, stockSaving } = this.data
    if (!editor || stockSaving) return
    const draft = e.currentTarget.dataset.mode === 'draft'
    this.setData({ stockSaving: true, stockError: '' })
    try {
      const data = await api.planInventory(detail, inventory.payload(editor, draft))
      this.verifyStock(data, detail)
      if (draft ? !data.draft : !(data.revision > editor.revision)) throw new Error('未确认保存结果，请重新核对')
      const stockText = draft ? detail.stockText : '登记合计 ' + this.data.stockSummary.total
      this.setData({ editor: null, detail: { ...detail, stockText, hasDraft: draft, issues: data.issues || [] } })
      wx.showToast({ title: draft ? '已保存库存草稿' : '已保存计划', icon: 'success' })
      if (!draft) this.load(false)
    } catch (err) {
      this.setData({ stockError: err.message || '保存失败，已保留输入，请重试' })
    } finally {
      this.setData({ stockSaving: false })
    }
  },

  onPullDownRefresh() {
    const jobs = [this.load(false)]
    if (this.showDrafts) jobs.push(this.loadDrafts())
    Promise.all(jobs).then(() => wx.stopPullDownRefresh())
  },

  /* ---------------- 待核对草稿 ---------------- */

  /**
   * 草稿与计划是两套数据：草稿在 plan_imports（PENDING），确认后才生成计划。
   * 这里单独拉 /plan-imports，不与计划列表混在一起，避免「保存了却看不见」。
   */
  loadDrafts() {
    const seq = this.memberSeq
    this.setData({ draftsLoading: true })
    return api.listPlanDrafts()
      .then((list) => {
        if (seq !== this.memberSeq) return
        this.setData({
          drafts: (list || []).filter(draft => !this.profileId ||
            (draft.purpose === 'USER' && (!draft.profileId || draft.profileId === this.profileId))).map(decorateDraft),
          draftsLoading: false
        })
      })
      .catch(() => this.setData({ draftsLoading: false }))
  },

  /** 交给 AI 页的录入助手恢复；tabBar 页不能带 query，用一次性标记交接 */
  resumeDraft(e) {
    const id = e.currentTarget.dataset.id
    if (!id) return
    app.globalData.pendingDraftId = id
    app.globalData.aiEntryMode = 'assistant'
    wx.switchTab({ url: '/pages/ai/ai' })
  },

  discardDraft(e) {
    const id = e.currentTarget.dataset.id
    if (!id) return
    wx.showModal({
      title: '删除草稿',
      content: '删除后原始资料与图片会一并清除，不能恢复。确定删除这份草稿吗？',
      confirmText: '删除',
      confirmColor: '#b23c33',
      success: (res) => {
        if (!res.confirm) return
        api.discardPlanDraft(id)
          .then(() => {
            wx.showToast({ title: '草稿已删除', icon: 'success' })
            return this.loadDrafts()
          })
          .catch(() => {})
      }
    })
  },

  ensureProfile() {
    // 只读视角的档案由上一页指定：它可能被 visible() 隐藏，不能在这里重新挑选
    if (this.explicitProfile) return Promise.resolve(this.profileId)
    if (this.profileId) return Promise.resolve(this.profileId)
    return Promise.all([api.getMe(), api.listProfiles()])
      .then(([me, profiles]) => {
        const list = profiles || []
        const personal = list.find((entry) => me && entry.id === me.currentProfileId
          && entry.isOwner)
        const id = personal ? personal.id : ''
        this.profileId = id
        this.setData({ profileId: id, profileName: personal ? personal.displayName : '' })
        return id
      })
  },

  load(append) {
    // 首次加载/切换页签允许并发，用序号丢弃旧响应；加载更多则避免重复请求同一页
    if (append && this.busy) return Promise.resolve()
    const seq = ++this.loadSeq
    this.busy = true
    return this.ensureProfile()
      .then((profileId) => {
        if (seq !== this.loadSeq) return
        if (!profileId) {
          this.setData({ items: [], total: 0, loading: false })
          return
        }
        const page = append ? this.data.page + 1 : 1
        if (!append) this.setData({ loading: true, loadError: false })
        return api.listPlanHistory({
          profileId,
          status: this.data.status,
          page
        }).then((data) => {
          if (seq !== this.loadSeq) return
          const rows = (data.items || []).filter(row => !row.profileId || row.profileId === profileId).map(decorate)
          const merged = append ? this.data.items.concat(rows) : rows
          const items = Array.from(new Map(merged.map(row => [row.id, row])).values())
          this.setData({
            items,
            tabs: TABS.map(t => ({ ...t, count: data.statusCounts ? data.statusCounts[t.key] : null })),
            total: data.total || 0,
            page: data.page || page,
            pageSize: data.pageSize || 20,
            loading: false
          })
          if (this.linkedPlan) {
            const id = this.linkedPlan
            this.linkedPlan = ''
            return this.openDetail({ currentTarget: { dataset: { id } } })
          }
          if (!append && this.data.detailId && !this.data.editor) {
            const id = this.data.detailId
            if (!items.some(row => row.id === id) && this.data.status !== 'PLANS') return this.closeDetail()
            return this.openDetail({ currentTarget: { dataset: { id } } }, true)
          }
        })
      })
      .catch(() => {
        if (seq === this.loadSeq) {
          this.setData({ loading: false })
          if (!append && !this.data.editor) this.setData({ items: [], total: 0, detailId: '', detail: null, loadError: true })
        }
      })
      .then(() => {
        if (seq === this.loadSeq) this.busy = false
      })
  },

  switchStatus(e) {
    if (this.data.stockSaving || this.data.editor || this.data.managing) return
    const status = e.currentTarget.dataset.key
    if (status === this.data.status) return
    this.detailSeq = (this.detailSeq || 0) + 1
    this.setData({ status, items: [], total: 0, page: 1, detailId: '', detail: null })
    this.load(false)
  },

  loadMore() {
    if (this.data.items.length >= this.data.total) return
    this.load(true)
  },

  /** 未启用的计划只是保存了配置，开启后才按时间规则排期 */
  viewReminders() {
    require('../../utils/care-receipt').openReceipt({ profileId: this.profileId, startReminder: true })
  },

  publish(e) {
    const d = this.data.detail
    const replace = e.currentTarget.dataset.mode === 'replace'
    if (!this.data.canSend || !d || this.data.managing) return
    if (replace && (!d.canManage || !d.recipientId || d.pendingChanges)) return
    app.globalData.planPublication = {
      profileId: this.profileId,
      replace: replace ? { id: d.id, revision: d.revision, name: d.medicineName,
        label: d.medicineName + ' · ' + d.periodText + ' · ' + d.timesText + ' · 编号尾号 ' + d.id.slice(-6) } : null
    }
    app.globalData.aiEntryMode = 'assistant'
    wx.switchTab({ url: '/pages/ai/ai', fail: () => { app.globalData.planPublication = null } })
  },

  manage(e) {
    const d = this.data.detail
    if (!d || this.data.managing || this.busy) return
    const action = e.currentTarget.dataset.action
    const name = '「' + d.medicineName + '」'
    const options = {
      enable: [d.canEnable, '开启提醒', name + '将从之后的服药时点开始提醒。'],
      pause: [d.canPause, '暂停提醒', '仅暂停' + name + '后续提醒，保留已有服药记录。'],
      resume: [d.canResume, '恢复提醒', name + '将从之后的安排继续，暂停期间不补发、不记漏服。'],
      stopReminder: [d.canStop && d.historyStatus !== 'DISABLED', '停止提醒', '取消' + name + '后续提醒，保留计划与服药记录。停止的是小程序提醒，不代表停止用药；之后可在计划详情重新开启。'],
      stop: [d.canTerminate && d.historyStatus !== 'ENDED' && d.historyStatus !== 'STOPPED', '停止计划', '该计划尚未开始执行，停止后将不再执行，未来待服安排作废，历史记录保留。停止的是小程序计划，不代表停止用药。'],
      withdraw: [d.canWithdraw, '撤回已发送计划', '接收人 ' + d.recipientName + '，档案「' + d.profileName +
        '」，计划' + name + '（' + d.periodText + '，编号尾号 ' + d.id.slice(-6) +
        '）。仅取消该接收人的本计划后续提醒并通知对方。保留历史、档案和授权。停止的是小程序提醒，不代表停止用药。']
    }[action]
    if (!options || !options[0]) return
    wx.showModal({ title: options[1], content: this.data.pageTitle + ' · ' + options[2], confirmText: '确认', success: async res => {
      if (!res.confirm || this.data.managing || this.data.detail !== d) return
      this.setData({ managing: true, stockError: '' })
      try {
        const end = action === 'stop' || action === 'withdraw'
        const result = action === 'stopReminder'
          ? await api.stopPlanReminder(d.id, this.profileId)
          : end ? await api.planAction(d.id, action, {
              profileId: this.profileId, revision: d.revision, recipientId: d.recipientId
            }) : await ({ pause: api.pausePlan, resume: api.resumePlan, enable: api.enablePlan }[action])(d.id, this.profileId)
        if (!result || (action === 'stopReminder'
          ? result.planId !== d.id || result.reminderEnabled !== false
          : end ? result.id !== d.id || result.status !== (action === 'stop' ? 'STOPPED' : 'WITHDRAWN')
            : result.planId !== d.id)) throw new Error('未确认处理结果，请刷新核对')
        this.setData({ managing: false, enabledHere: action === 'enable' })
        wx.showToast({ title: { enable: '提醒已开启', pause: '已暂停', resume: '已恢复', stopReminder: '已停止提醒', stop: '计划已停止', withdraw: '已撤回' }[action] })
        await this.load(false)
      } catch (err) {
        this.setData({ managing: false, stockError: err.message || '操作失败，请刷新后重试' })
      }
    } })
  },

  openRevision() {
    const d = this.data.detail
    if (!d || !d.canEdit || d.pendingChanges || this.data.managing || this.data.stockSaving) return
    wx.navigateTo({
      url: '/pages/plans/plans?profileId=' + encodeURIComponent(this.profileId) + '&planId=' + encodeURIComponent(d.id),
      events: { saved: ({ id }) => { if (id && id !== d.id) this.linkedPlan = id } }
    })
  },

  /* ---------------- 计划详情 ---------------- */

  /**
   * 详情沿用「过往计划」的溯源接口：它按计划反查档案再校验 VIEW_REMINDERS，
   * 所以照护人拿着被照护人的档案 id 也能读，不需要为只读视角另开接口。
   * 服药记录是否可见由服务端下发的 canViewRecords 决定，前端不自行推断。
   */
  openDetail(e, refresh = false) {
    if (this.data.stockSaving || this.data.editor || this.data.managing) return
    const id = e.currentTarget.dataset.id
    if (!id) return
    if (!refresh && this.data.detailId === id) {
      this.closeDetail()
      return
    }
    const seq = this.detailSeq = (this.detailSeq || 0) + 1
    if (!refresh) wx.showLoading({ title: '加载中' })
    this.setData({ stockError: '' })
    return api.getPlanHistory(id)
      .then((data) => {
        if (seq !== this.detailSeq) return
        wx.hideLoading()
        const source = data || {}
        if (source.id !== id || source.profileId !== this.profileId) return
        const current = this.data.items.find(item => item.id === id)
        const card = decorate(source)
        delete card.records
        const records = (source.canViewRecords && source.records && source.records.items) || []
        this.setData({
          detailId: id,
          items: current ? this.data.items.map(i => i.id === id ? card : i) : [card, ...this.data.items],
          detail: Object.assign({}, card, {
            canEdit: !!source.medicineId && !!card.canEditTimes,
            canViewRecords: !!source.canViewRecords,
            timesText: (source.times || []).join(' / ') || '未记录时间点',
            periodText: (source.startDate || '—') + ' 至 ' + (source.endDate || '—'),
            confirmedText: source.confirmedAt
              ? (fmt.dateTimeText(source.confirmedAt) || source.confirmedAt)
              : '—',
            records: records.map((row) => Object.assign({}, row, {
              key: row.id,
              actionText: row.action === 'MISSED' && row.actorRole === 'SYSTEM' ? '系统标记漏服' : fmt.recordActionText(row.action),
              timeText: fmt.dateTimeText(row.actualAt) || '—',
              scheduledText: fmt.dateTimeText(row.scheduledAt) || '—'
            }))
          })
        })
        if (!refresh) wx.pageScrollTo({ selector: '.pl-detail', duration: 200 })
      })
      .catch(() => {
        if (seq !== this.detailSeq) return
        wx.hideLoading()
        if (refresh) this.closeDetail()
      })
  },

  closeDetail() {
    if (this.data.stockSaving || this.data.editor || this.data.managing) return
    this.detailSeq = (this.detailSeq || 0) + 1
    this.setData({ stockError: '', detailId: '', detail: null })
  },

  openAssistant() {
    // 从录入助手进入时直接返回原组件，保留表单和正在编辑的档案。
    if (this.purpose && getCurrentPages().length > 1) {
      wx.navigateBack()
      return
    }
    const open = (target) => {
      app.globalData.carePlanTarget = target
      app.globalData.aiEntryMode = 'assistant'
      wx.switchTab({ url: '/pages/ai/ai' })
    }
    if (this.profileId) open(this.profileId)
  },

  openCalendar() {
    if (!this.profileId) return
    wx.navigateTo({ url: '/pages/calendar/calendar?profileId=' + encodeURIComponent(this.profileId)
      + '&name=' + encodeURIComponent(this.personName || this.data.pageTitle) })
  }
})
