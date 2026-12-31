const structural = ['EDIT_PROFILE_INFO', 'MANAGE_PROFILE_MEDICINES', 'EDIT_PLAN_MEDICINE',
  'EDIT_PLAN_SCHEDULE', 'MANAGE_REMINDER_SETTINGS', 'ADD_OTC_REMINDER', 'DELETE_OWN_REMINDER', 'MANAGE_EMERGENCY_CONTACT']
function switches(relation) {
  // 功能开关只属于照护人账号，用于设置被照护人可自行修改的例外。
  // 被照护人视角仅保留只读权限摘要与撤销关系，不再生成照护人授权开关。
  if (relation.myRole !== 'CAREGIVER') return []
  const grants = relation.selfEditPermissions
  return structural.map(code => ({ code, label: fmt.authorizationLabels([code])[0], enabled: (grants || []).includes(code) }))
}

const api = require('../../utils/api')
const fmt = require('../../utils/format')

function planCard(plan) {
  return Object.assign({}, plan, {
    timeText: (plan.times || []).join('、'),
    nextText: (plan.nextAt || '').replace('T', ' ').slice(0, 16),
    selected: false
  })
}

function requestCard(row) {
  return Object.assign({}, row, {
    relationText: RELATION_LABELS[row.relationType] || row.relationType || '家属',
    createdText: row.createdAt ? fmt.dateText(row.createdAt) : '',
    statusText: CARE_STATUS_TEXT[row.status] || row.status,
    attachedPlans: (row.attachedPlans || []).map(planCard)
  })
}

const RELATION_OPTIONS = [
  { value: 'PARENT', label: '父母' },
  { value: 'CHILD', label: '子女' },
  { value: 'SPOUSE', label: '配偶' },
  { value: 'RELATIVE', label: '亲属' },
  { value: 'CAREGIVER', label: '照护者' }
]

const RELATION_LABELS = RELATION_OPTIONS.reduce((acc, item) => {
  acc[item.value] = item.label
  return acc
}, {})

// 同一条关系在两侧的称呼相反：我是照护人时，档案主人是我的父母/子女/配偶；
// 具体关系优先取档案里的 dependentRelation（如 FATHER=爸爸），没有再用这个反向表兜底。
const INVERSE_RELATION_LABELS = {
  PARENT: '子女',
  CHILD: '父母',
  SPOUSE: '配偶',
  RELATIVE: '亲属',
  CAREGIVER: '照护对象'
}

// 照护人视角：用被照护人的性别把反向关系说得更具体（爸爸/妈妈、儿子/女儿）。
const inverseRelationText = (r) => {
  if (r.profileGender === 'MALE') {
    if (r.relationType === 'CHILD') return '爸爸'
    if (r.relationType === 'PARENT') return '儿子'
  }
  if (r.profileGender === 'FEMALE') {
    if (r.relationType === 'CHILD') return '妈妈'
    if (r.relationType === 'PARENT') return '女儿'
  }
  return INVERSE_RELATION_LABELS[r.relationType] || '家属'
}

const CARE_STATUS_TEXT = {
  PENDING: '待接收',
  APPROVED: '已接收',
  REJECTED: '已拒绝',
  REVOKED: '已撤回',
  EXPIRED: '已过期'
}

/** 我发给被照护人的计划：等对方接收 / 已接收 / 超时未接收 */
const SENT_PLAN_STATUS_TEXT = {
  PENDING: '待接收',
  ACCEPTED: '已接收', REJECTED: '已拒绝', REVOKED: '已撤回',
  EXPIRED: '已过期'
}

/** 药名过多时只列前两个，其余用「等 N 种」收口，避免关系卡被长文本撑开 */
function sentPlanNameText(plan) {
  const names = plan.medicineNames || []
  const count = Number(plan.planCount) || 0
  if (!names.length) return count + ' 个药品'
  let text = names.slice(0, 2).join('、')
  if (count > names.slice(0, 2).length) text += ' 等 ' + count + ' 种'
  return text
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    list: [],
    loading: true,
    profiles: [],
    profileNames: [],
    // 待我处理 / 我发起的照护申请
    incoming: [],
    pendingPlans: [],
    pendingError: false,
    outgoing: [],
    // 申请照护弹层
    showApply: false,
    // 手机号是家人之间最容易提供的标识；用户名账号则保留另一个入口
    applyMode: 'phone',
    applyPhone: '',
    applyUsername: '',
    applyRelationNames: RELATION_OPTIONS.map((item) => item.label),
    applyRelationIndex: -1,
    applyRelationName: '',
    applyNote: '',
    // 附带代写的用药档案（可选）：只列自己账号下维护中的被照护型档案
    offerProfiles: [],
    offerNames: ['不附带'],
    applyOfferIndex: 0,
    applyOfferId: '',
    // 审批弹层
    planChoices: [],
    planCount: 0,
    loadingPlans: false,
    plansFailed: false,
    canAttach: false,
    later: null,
    startReminder: false,
    showApprove: false,
    approveRequest: null,
    approveProfileIndex: -1,
    approveProfileName: '',
    approveAllowPlan: false,
    approveAllowConfirm: false,
    busy: false,
    // 服务端返回当前账号无法发起申请的原因；空串表示可以申请
    careApplyBlocked: ''
  },

  onShareAppMessage() {
    return { title: '邀请你协助管理家庭用药', path: '/pages/family/family' }
  },

  onLoad(options) {
    if (options && options.inviteFamily) this.setData({ inviteFamily: true })
    // 从消息中心点进来时带着待处理标识，等列表加载完自动展开审批
    this.sendId = options && options.sendId
    this.offerId = options && options.offerId
    this.pendingCode = (options && options.code) || ''
  },

  onShow() {
    if (require('../../utils/ai-media').returning(this)) return
    this.load()
  },

  async togglePlanGrant(e) {
    if (this.data.grantBusy) return
    const { id, code } = e.currentTarget.dataset
    const row = this.data.list.find(r => r.id === id)
    if (!row || !row.isCaregiver || !row.showGrants || !row.grants.some(g => g.code === code)) return
    this.setData({ grantBusy: true })
    try {
      const result = await api.selfEditGrant(id, code, e.detail.value)
      if (!result || result.id !== id || !Array.isArray(result.selfEditPermissions) ||
          result.selfEditPermissions.includes(code) !== e.detail.value) throw new Error('授权未确认，请刷新重试')
      const permissions = result.selfEditPermissions
      this.setData({ list: this.data.list.map(r => r.id === id
        ? { ...r, selfEditPermissions: permissions, grants: switches({ ...r, selfEditPermissions: permissions }) } : r) })
      await this.load()
    } catch (err) {
      this.setData({ list: this.data.list.slice() })
      wx.showToast({ title: err.message || '修改失败，请重试', icon: 'none' })
    } finally { this.setData({ grantBusy: false }) }
  },

  async loadPendingPlans() {
    const seq = this.pendingSeq = (this.pendingSeq || 0) + 1
    try {
      const rows = await api.pendingPlanInvitations()
      if (seq !== this.pendingSeq) return
      const pendingPlans = rows.map(r => ({ ...r, time: String(r.createdAt || '').replace('T', ' ').slice(0, 16) }))
      this.setData({ pendingPlans, pendingError: false })
    } catch {
      if (seq === this.pendingSeq) this.setData({ pendingPlans: [], pendingError: true })
    }
  },

  reviewPending(e) {
    const plan = this.data.pendingPlans.find(p => p.id === e.currentTarget.dataset.id)
    if (plan && plan.code) wx.navigateTo({ url: '/pages/plan-code/plan-code?code=' + encodeURIComponent(plan.code) })
  },

  load() {
    this.loadPendingPlans()
    // 资格接口是后加的：老版本桩或后端未升级时返回 null，不阻塞页面，按“可申请”展示
    const eligibility = typeof api.getCareEligibility === 'function'
      ? api.getCareEligibility().catch(() => null)
      : Promise.resolve(null)
    return Promise.all([api.listFamilyRelations(), api.listProfiles(), api.listCareRequests(), eligibility])
      .then(([rows, profiles, requests, eligibility]) => {
        const list = (rows || []).map((r) => {
          // 关系行的 related_user 恒为照护人：我是照护人时看被照护人的档案，
          // 我是被照护人时看照护人的姓名、联系方式与关系，不展示对方的用药档案。
          const caregiver = r.myRole === 'CAREGIVER'
          const prior = (requests || []).find((req) => req.relationId === r.id && req.offeredProfileId
            && req.myRole === 'REQUESTER' && req.status === 'APPROVED' && !req.plansOnly)
          const relationText = caregiver
            ? (fmt.DEPENDENT_RELATION_LABELS[r.profileDependentRelation] || inverseRelationText(r))
            : (RELATION_LABELS[r.relationType] || '家属')
          // 老档案可能没有 person_name：此时标题退回档案名，副行不再重复同一串文字
          const personName = r.profilePersonName || r.profileName || '被照护人'
          const relatedName = r.relatedUserName || (caregiver ? '我' : '照护人')
          return Object.assign({}, r, {
            relationText,
            displayName: caregiver ? personName : (r.relatedUserName || '照护人'),
            // 明确标注关系方向：每条关系卡都直接写出谁是照护人、谁是被照护人，避免两侧混淆
            roleTag: caregiver ? '被照护人' : '照护人',
            roleLine: caregiver
              ? '照护人：' + relatedName + '（我） · 被照护人：' + personName
              : '照护人：' + relatedName + ' · 被照护人：' + personName + '（我）',
            isCaregiver: caregiver,
            showGrants: caregiver && r.status === 'ACTIVE',
            grants: switches(r),
            profileLine: caregiver
              ? (r.profileName && r.profileName !== personName ? '用药档案 · ' + r.profileName : '用药档案')
              : '',
            contactLine: caregiver ? '' : ('联系方式 · ' + (r.relatedUserPhoneMasked || '未填写')),
            revokeText: caregiver
              ? '撤销后，你将不能再查看「' + (r.profileName || '该档案') + '」的提醒与记录。已发生的服药记录会保留。'
              : '撤销后，' + (r.relatedUserName || '对方') + ' 将不能再查看该档案的提醒与记录。已发生的服药记录会保留。',
            labels: fmt.authorizationLabels(r.authorizations),
            active: r.status === 'ACTIVE',
            /*
             * 照护人默认持有 VIEW_REMINDERS，可以直接查看对方档案里的用药计划；
             * 被照护人视角没有这个入口——那时该看的是自己的计划。
             * 只读页按档案 id 查询，不依赖档案是否在当前切换列表里。
             */
            canViewPlans: caregiver && r.status === 'ACTIVE' && !!r.profileId
              && (r.authorizations || []).indexOf('VIEW_REMINDERS') >= 0,
            planName: personName,
            prior: caregiver && r.status === 'ACTIVE' && (r.authorizations || []).includes('ADD_OTC_REMINDER')
              && prior && prior.offeredProfileId === r.profileId && (profiles || []).some(p => p.id === prior.offeredProfileId && p.profileType === 'DEPENDENT')
              ? { id: prior.id, source: prior.offeredProfileId, profileName: r.profileName, name: prior.targetName || personName } : null,
            confirmedText: r.confirmedAt ? fmt.dateText(r.confirmedAt) : '待确认',
            /*
             * 已发送的计划挂在关系行上（服务端只给照护人视角下发）：
             * 展示在「用药档案」下方，让照护人能看到发过什么、对方收没收。
             */
            sentPlans: (r.sentPlans || []).map((plan) => ({
              id: plan.id,
              nameText: sentPlanNameText(plan),
              metaText: (plan.createdAt ? fmt.dateTimeText(plan.createdAt) : '') +
                (plan.startReminder ? ' · 接收后开启提醒' : ' · 仅保存计划'),
              statusText: SENT_PLAN_STATUS_TEXT[plan.status] || '待接收',
              statusCls: String(plan.status || 'PENDING').toLowerCase()
            }))
          })
        })
        const all = (requests || []).map(requestCard)
        // 只有本人或主要联系人能共享档案：被授权家属的存档不能再次转授，
        // 放进选择器只会让用户选到必然 403 的选项
        const manageable = (profiles || []).filter(
          (p) => p.isOwner || (p.editableFields || []).indexOf('displayName') >= 0
        )
        // 只能交接尚未由本人接收的照护型档案。
        const offerable = manageable.filter(
          (p) => p.profileType === 'DEPENDENT' && !p.isOwner && !p.ownerUserId
        )
        this.setData({
          list,
          profiles: manageable,
          profileNames: manageable.map((p) => p.displayName),
          offerProfiles: offerable,
          offerNames: ['不附带'].concat(offerable.map((p) => p.displayName + ' · ' + p.id.slice(-6))),
          history: all.filter(r => r.myRole === 'REQUESTER' && r.status !== 'PENDING'),
          incoming: all.filter((r) => r.myRole === 'TARGET' && r.status === 'PENDING'),
          outgoing: all.filter((r) => r.myRole === 'REQUESTER' && r.status === 'PENDING'),
          careApplyBlocked: eligibility && eligibility.allowed === false
            ? (eligibility.reason || '暂不能发起照护申请，请先核对本人年龄和资格。')
            : '',
          loading: false
        })
        // 去建档再回来：只有一份档案就直接预选，省掉一次点击（附带档案的申请不需要选）
        const needsPick = !(this.data.approveRequest && this.data.approveRequest.offeredProfileId)
        if (this.data.showApprove && needsPick && this.data.approveProfileIndex < 0 && manageable.length === 1) {
          this.setData({ approveProfileIndex: 0, approveProfileName: manageable[0].displayName })
        }
        if (this.sendId) {
          const row = list.find(r => r.profileId === this.sendId && r.prior)
          this.sendId = ''
          if (row) this.openLater({ currentTarget: { dataset: { prior: row.prior } } })
          else wx.showToast({ title: '请刷新并核对代录授权', icon: 'none' })
        }
        if (this.offerId) {
          const index = offerable.findIndex(p => p.id === this.offerId)
          this.offerId = ''
          if (index >= 0) {
            this.openApply()
            this.onApplyOffer({ detail: { value: index + 1 } })
          }
        }
        if (this.pendingCode) {
          const code = this.pendingCode
          this.pendingCode = ''
          // 消息中心点进来：照护申请直接开审批，不再经过"输入码"这一步
          if (code.indexOf('CARE-') === 0) {
            return this.openByCareCode(code)
          } else {
            // 历史 FAM- 邀请码已停用：引导双方改用照护申请，避免继续在码上打转
            wx.showModal({
              title: '邀请码方式已停用',
              content: '请让对方在「家庭与照护」里填写你的手机号或用户名，发起照护申请；你在消息中心同意后即可建立授权。',
              showCancel: false
            })
          }
        }
      })
      .catch(() => this.setData({ loading: false }))
  },

  /* ------------------------------ 查看对方计划 ------------------------------ */

  /** 只读打开计划列表：带 profileId 是因为被照护人的档案可能不在我的切换列表里 */
  openPlans(e) {
    const profileId = e.currentTarget.dataset.profile
    if (!profileId) return
    const name = e.currentTarget.dataset.name || ''
    wx.navigateTo({
      url: '/pages/plan-list/plan-list?profileId=' + encodeURIComponent(profileId)
        + '&readonly=1&name=' + encodeURIComponent(name)
    })
  },

  /* ------------------------------ 申请照护家人 ------------------------------ */

  openApply() {
    // 被照护且处于用药计划执行阶段：服务端已判定不允许再申请照护别人，这里提前拦截并说明原因
    if (this.data.careApplyBlocked) {
      wx.showModal({ title: '暂不能申请照护其他人', content: this.data.careApplyBlocked, showCancel: false })
      return
    }
    // 申请人不需要自己先有档案：共享哪份档案由对方在审批时选定
    this.setData({ showApply: true, later: null, applyOfferIndex: 0, applyOfferId: '' })
    this.loadChoices(null)
  },

  closeApply() {
    if (this.data.busy) return
    this.setData({ showApply: false, later: null })
    this.loadChoices(null)
  },

  onApplyUsername(e) {
    this.setData({ applyUsername: e.detail.value })
  },

  onApplyPhone(e) {
    this.setData({ applyPhone: e.detail.value })
  },

  setApplyMode(e) {
    this.setData({ applyMode: e.currentTarget.dataset.mode })
  },

  onApplyRelation(e) {
    const index = Number(e.detail.value)
    this.setData({
      applyRelationIndex: index,
      applyRelationName: this.data.applyRelationNames[index] || ''
    })
  },

  onApplyNote(e) {
    this.setData({ applyNote: e.detail.value })
  },

  /** 选择附带的代写档案：0 表示不附带 */
  onApplyOffer(e) {
    const index = Number(e.detail.value)
    const item = this.data.offerProfiles[index - 1]
    this.setData({
      applyOfferIndex: index,
      applyOfferId: item ? item.id : ''
    })
    this.loadChoices(item && item.profileType === 'DEPENDENT' ? item.id : null)
  },

  openLater(e) {
    if (this.data.busy) return
    const later = e.currentTarget.dataset.prior
    this.setData({ showApply: true, later })
    this.loadChoices(later.source)
  },

  loadChoices(profileId) {
    const seq = this.choiceSeq = (this.choiceSeq || 0) + 1
    this.setData({ startReminder: false, planChoices: [], planCount: 0, loadingPlans: !!profileId, canAttach: !!profileId, plansFailed: false })
    if (!profileId) return
    return api.listTransferablePlans(profileId).then(rows => {
      if (this.choiceSeq === seq) this.setData({ planChoices: rows.map(planCard), loadingPlans: false })
    }).catch(() => {
      if (this.choiceSeq === seq) this.setData({ loadingPlans: false, plansFailed: true })
    })
  },

  retryPlans() {
    this.loadChoices(this.data.later ? this.data.later.source : this.data.applyOfferId)
  },

  toggleChoice(e) {
    if (this.data.busy) return
    const planChoices = this.data.planChoices.map((p, i) => i === Number(e.currentTarget.dataset.index)
      ? Object.assign({}, p, { selected: !p.selected }) : p)
    this.setData({ planChoices, planCount: planChoices.filter(p => p.selected).length })
  },

  toggleReminder(e) {
    this.setData({ startReminder: e.detail.value })
  },

  async reviewSend(recipient, profile) {
    const selected = this.data.planChoices.filter(p => p.selected)
    const summary = selected.map(p => p.medicineName + ' ' + p.timeText).join('、')
    const arrangement = this.data.startReminder ? '对方确认后开启提醒' : '暂不开启提醒'
    this.setData({ busy: true })
    const ok = await new Promise(resolve => wx.showModal({
      title: '核对发送内容', confirmText: '确认发送',
      content: [recipient, profile || '由对方选择授权档案', selected.length ? summary : profile ? '仅发送档案' : '仅申请授权',
        selected.length ? arrangement + (this.data.startReminder ? '。照护人接收预警需在设置中单独开启。' : '') : profile && this.data.planChoices.length ? '未勾选计划。家人接收后，原计划将停止排期，需补发后才能重新开启。' : ''].filter(Boolean).join('\n'),
      success: r => resolve(r.confirm), fail: () => resolve(false)
    }))
    if (!ok) this.setData({ busy: false })
    return ok
  },

  retryError(err) {
    this.setData({ busy: false })
    wx.showModal({ title: '未完成', content: (err && err.message || '请检查网络和授权') + '。请核对后重试。', showCancel: false })
  },

  async submitApply() {
    if (this.data.busy) return
    if (this.data.loadingPlans) return
    const planTokens = this.data.planChoices.filter(p => p.selected).map(p => p.token)
    if (this.data.later) {
      if (!planTokens.length) return
      if (!await this.reviewSend(this.data.later.name, this.data.later.profileName)) return
      return api.sendCarePlans(this.data.later.id, planTokens, this.data.startReminder).then(() => {
        this.setData({ busy: false })
        this.closeApply()
        wx.showModal({ title: '计划已发送', content: '请家属在消息中心核对本次计划和提醒安排。', showCancel: false })
        this.load()
      }).catch(err => this.retryError(err))
    }
    const relation = RELATION_OPTIONS[this.data.applyRelationIndex]
    if (this.data.applyRelationIndex < 0) {
      wx.showToast({ title: '请选择你是对方的什么人', icon: 'none' })
      return
    }
    const payload = {
      relationType: relation ? relation.value : 'RELATIVE',
      note: (this.data.applyNote || '').trim(),
      planTokens, startReminder: !!planTokens.length && this.data.startReminder,
      offeredProfileId: this.data.applyOfferId || null
    }
    const offeredName = this.data.applyOfferId ? this.data.offerNames[this.data.applyOfferIndex] : ''
    let targetLabel = ''
    if (this.data.applyMode === 'phone') {
      const phone = (this.data.applyPhone || '').replace(/[\s-]/g, '')
      if (!/^1[3-9]\d{9}$/.test(phone)) {
        wx.showToast({ title: '请输入有效的 11 位手机号', icon: 'none' })
        return
      }
      payload.targetPhone = phone
      targetLabel = phone
    } else {
      const username = (this.data.applyUsername || '').trim()
      if (!username) {
        wx.showToast({ title: '请填写对方的登录用户名', icon: 'none' })
        return
      }
      payload.targetUsername = username
      targetLabel = username
    }
    if (!await this.reviewSend(targetLabel, offeredName)) return
    return api.createCareRequest(payload)
      .then((request) => {
        this.setData({
          busy: false, showApply: false, applyNote: '', applyPhone: '', applyUsername: '',
          applyOfferIndex: 0, applyOfferId: ''
        })
        wx.showModal({
          title: '申请已发送',
          content: '已送到「' + (request.targetName || targetLabel) + '」的消息中心'
            + (offeredName ? '，并附上了用药档案「' + offeredName + '」' : '')
            + (request.hasPlanBundle ? '和 ' + planTokens.length + ' 个计划，请对方核对接收。'
              : '。本次未附计划，对方授权后可另发计划。'),
          showCancel: false
        })
        this.load()
      })
      .catch(err => {
        // 页面打开后状态才变化（例如刚接收了照护、计划开始执行）：以服务端 409 为准并同步按钮状态
        if (err && ['AGE_PROTECTION', 'ADULT_REQUIRED', 'CARED_IN_EXECUTION'].includes(err.code)) {
          const blocked = err.message || '暂不能发起照护申请，请先核对本人年龄和资格。'
          this.setData({ busy: false, showApply: false, careApplyBlocked: blocked })
          wx.showModal({ title: '暂不能申请照护其他人', content: blocked, showCancel: false })
          this.load()
          return
        }
        this.retryError(err)
      })
  },

  /* --------------------------- 照护申请深链 --------------------------- */

  openByCareCode(code) {
    this.setData({ busy: true })
    return api.getCareRequestByCode(code)
      .then((request) => {
        this.setData({ busy: false })
        if (request.status === 'APPROVED' && request.profileId) {
          this.setData({ receipt: request, historical: true })
          return
        }
        if (request.status !== 'PENDING') {
          wx.showModal({
            title: '该申请已处理',
            content: '当前状态：' + (CARE_STATUS_TEXT[request.status] || request.status),
            showCancel: false
          })
          return
        }
        // 预览接口的字段与列表同源，这里补上展示用文案
        this.openApproveWith(requestCard(request))
      })
      .catch(err => this.retryError(err))
  },

  /* ------------------------------ 审批照护申请 ------------------------------ */

  openApprove(e) {
    const item = e.currentTarget.dataset.item
    this.openApproveWith(item)
  },

  openApproveWith(request) {
    const profiles = this.data.profiles
    // 附带档案时不需要选：按原档案 ID 接收
    const offered = !!(request && request.offeredProfileId)
    // 只有一份档案时直接预选：审批动作已经够重，不再让用户多点一次
    const index = offered ? -1 : (profiles.length === 1 ? 0 : -1)
    this.setData({
      showApprove: true,
      approveRequest: request,
      approveProfileIndex: index,
      approveProfileName: index === 0 ? profiles[0].displayName : '',
      approveAllowPlan: false,
      approveAllowConfirm: false
    })
  },

  closeApprove() {
    if (this.data.busy) return
    this.setData({ showApprove: false, approveRequest: null })
  },

  onApproveProfile(e) {
    const index = Number(e.detail.value)
    this.setData({
      approveProfileIndex: index,
      approveProfileName: this.data.profileNames[index] || ''
    })
  },

  /** 审批时还没有档案：把建档页开在审批弹层之上，返回后 onShow 会刷新档案列表 */
  goCreateProfile() {
    wx.navigateTo({ url: '/pages/profile-create/profile-create' })
  },

  toggleAllowConfirm() {
    if (!this.data.busy) this.setData({ approveAllowConfirm: !this.data.approveAllowConfirm })
  },

  goCareSettings() {
    wx.navigateTo({ url: '/pages/reminder-settings/reminder-settings' })
  },

  toggleAllowPlan() {
    this.setData({ approveAllowPlan: !this.data.approveAllowPlan })
  },

  submitApprove() {
    const request = this.data.approveRequest
    if (!request || this.data.busy) return
    const offered = !!request.offeredProfileId
    const profile = this.data.profiles[this.data.approveProfileIndex]
    if (request.hasPlanBundle && !request.attachedPlans.length) return
    if (!offered && !profile) {
      wx.showToast({ title: '请选择要共享的档案', icon: 'none' })
      return
    }
    this.setData({ busy: true })
    return api.approveCareRequest(request.id, {
      confirmedPlanTokens: request.attachedPlans.map(p => p.token),
      startReminder: !!request.startReminder,
      profileId: offered ? null : profile.id,
      ...(!request.plansOnly && this.data.approveAllowConfirm ? { allowConfirmMedication: true } : {}),
      allowPlanCreation: !request.plansOnly && this.data.approveAllowPlan
    })
      .then(receipt => {
        if (!receipt || !receipt.profileId || receipt.status !== 'APPROVED') throw new Error('未取得接收结果')
        if (receipt.hasPlanBundle) require('../../utils/care-speech').feedback(this, 'accepted')
        this.setData({ busy: false, showApprove: false, approveRequest: null, receipt, historical: false })
        this.load()
        wx.pageScrollTo({ scrollTop: 0 })
      })
      .catch(err => this.retryError(err))
  },

  viewReceipt() {
    require('../../utils/care-receipt').openReceipt(this.data.receipt)
  },

  withdrawPlan(e) {
    if (this.data.busy) return
    wx.showModal({ title: '撤回本次计划？', content: '已接收的计划与提醒不变。', success: r => {
      if (!r.confirm || this.data.busy) return
      this.setData({ busy: true })
      api.withdrawPlan(e.currentTarget.dataset.id).then(() => {
        this.setData({ busy: false })
        this.load()
      }).catch(err => this.retryError(err))
    } })
  },

  rejectApprove() {
    const request = this.data.approveRequest
    if (!request || this.data.busy) return
    this.doReject(request.id, () => this.setData({ showApprove: false, approveRequest: null }))
  },

  rejectIncoming(e) {
    const id = e.currentTarget.dataset.id
    if (!id) return
    this.doReject(id, null)
  },

  doReject(id, close) {
    const plansOnly = this.data.incoming.some(r => r.id === id && r.plansOnly)
    wx.showModal({
      title: plansOnly ? '拒绝接收计划' : '拒绝照护申请',
      content: plansOnly ? '已有照护授权和原档案提醒保持不变。' : '拒绝后不会新增授权或转交计划。',
      confirmText: '拒绝',
      confirmColor: '#b23c33',
      success: (res) => {
        if (!res.confirm) return
        this.setData({ busy: true })
        api.rejectCareRequest(id)
          .then(() => {
            this.setData({ busy: false })
            if (close) close()
            wx.showToast({ title: '已拒绝', icon: 'success' })
            this.load()
          })
          .catch(err => this.retryError(err))
      }
    })
  },

  revokeOutgoing(e) {
    const id = e.currentTarget.dataset.id
    if (!id) return
    wx.showModal({
      title: '撤回申请',
      content: '撤回后对方消息中心里的这条申请将失效，需要重新发起。',
      confirmText: '撤回',
      success: (res) => {
        if (!res.confirm) return
        this.setData({ busy: true })
        api.revokeCareRequest(id)
          .then(() => {
            this.setData({ busy: false })
            wx.showToast({ title: '已撤回', icon: 'success' })
            this.load()
          })
          .catch(err => this.retryError(err))
      }
    })
  },

  revoke(e) {
    const item = e.currentTarget.dataset.item
    wx.showModal({
      title: '撤销照护授权',
      content: item.revokeText,
      confirmText: '撤销',
      confirmColor: '#b23c33',
      success: (res) => {
        if (!res.confirm) return
        api.revokeFamilyRelation(item.id)
          .then(() => {
            wx.showToast({ title: '已撤销', icon: 'success' })
            this.load()
          })
          .catch(() => {})
      }
    })
  }
})
