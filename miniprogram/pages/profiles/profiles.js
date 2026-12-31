const api = require('../../utils/api')
const fmt = require('../../utils/format')
const profileRole = require('../../utils/profile-role')

/** 年龄只用于详情页的副标题，与服务端无关；日期非法或越界时宁可不显示 */
const ageOf = (birthDate) => {
  if (!birthDate) return ''
  const birth = new Date(String(birthDate).slice(0, 10).replace(/-/g, '/'))
  if (isNaN(birth.getTime())) return ''
  const now = new Date()
  let age = now.getFullYear() - birth.getFullYear()
  const monthDiff = now.getMonth() - birth.getMonth()
  if (monthDiff < 0 || (monthDiff === 0 && now.getDate() < birth.getDate())) age -= 1
  if (age < 0 || age > 150) return ''
  return age + ' 岁'
}

/** 展示用剩余天数：后端给 daysToExpiry，前端只做文案，不重新计算日期 */
const expiryLabel = (days) => {
  if (days < 0) return '已过期'
  if (days === 0) return '今天到期'
  return days + ' 天'
}

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    list: [],
    drafts: [],
    draftListError: false,
    currentId: '',
    current: null,
    medicines: [],
    expiring: [],
    loading: true,
    busy: false,
    medLoading: false
  },

  onLoad(options) {
    // 只在本页预选，仍以重新获取的可访问档案为准。
    if (options && options.profileId) this.setData({ currentId: options.profileId })
  },

  onShow() {
    if (require('../../utils/ai-media').returning(this)) return
    this.loadDrafts()
    this.load()
  },

  loadDrafts() {
    return api.listProfileDrafts().then(drafts => this.setData({ drafts, draftListError: false }))
      .catch(() => this.setData({ draftListError: true }))
  },

  openDraft(e) {
    this.navigateToCreate(e.currentTarget.dataset.id)
  },

  navigateToCreate(id) {
    wx.navigateTo({
      url: '/pages/profile-create/profile-create' + (id ? '?draftId=' + encodeURIComponent(id) : ''),
      events: { profileCreated: ({ id: profileId }) => this.setData({ currentId: profileId }) }
    })
  },

  load() {
    const seq = this.seq = (this.seq || 0) + 1
    this.medSeq = (this.medSeq || 0) + 1
    this.setData({ loading: true, list: [], current: null, medicines: [], expiring: [] })
    return Promise.all([api.listProfiles(), api.getMe(), profileRole.relations(api)])
      .then(([rows, me, links]) => {
        if (this.seq !== seq) return
        const items = profileRole.members(rows, links)
        const selected = items.find((item) => item.id === this.data.currentId)
          || items.find((item) => me && item.id === me.currentProfileId)
          || items[0]
        const currentId = selected ? selected.id : ''
        const list = items.map((p) => {
          const role = profileRole.describe(p, me)
          return Object.assign({}, p, {
            typeText: role.typeLabel,
            canViewReminders: profileRole.canView(p, me),
            roleKey: role.key,
            roleBadge: role.badge,
            roleDetail: role.detail,
            // relationLabel 由服务端计算，前端不自行推断归属
            relationText: p.relationLabel || role.badge,
            statusText: p.status === 'ACTIVE' ? '可用' : '已归档',
            birthText: p.birthDate || '未填写',
            genderText: fmt.GENDER_LABELS[p.gender] || '未填写',
            heightText: p.heightCm == null ? '未填写' : Number(p.heightCm).toFixed(2) + ' cm',
            weightText: p.weightKg == null ? '未填写' : Number(p.weightKg).toFixed(2) + ' kg',
            dependentRelationText: fmt.DEPENDENT_RELATION_LABELS[p.dependentRelation] || '未填写',
            contactText: p.emergencyContactName || '未填写',
            reasonText: p.creationReason || '未填写',
            ageText: ageOf(p.birthDate),
            // WXML 不支持 displayName[0] 这种字符串下标，头像首字在 JS 里算好
            avatarText: String(p.displayName || '档').slice(0, 1),
            isCurrent: p.id === currentId
          })
        })
        const current = list.find((p) => p.id === currentId) || null
        this.setData({ list, currentId, current, loading: false })
        this.filterMembers()
        if (!currentId) {
          this.setData({ medicines: [], expiring: [] })
          return
        }
        this.loadProfileData(currentId)
      })
      .catch(() => { if (seq === this.seq) this.setData({ loading: false }) })
  },

  /** 当前档案的药品资料 + 30 天预警，四区共用同一份数据 */
  filterMembers(e) {
    const search = e ? e.detail.value : this.data.search || ''
    const q = search.trim().toLowerCase()
    const matches = this.data.list.filter(p => [p.personName, p.displayName, p.memberLabel]
      .some(v => v && v.toLowerCase().includes(q)))
    this.setData({ search, personal: matches.filter(p => p.isOwner), family: matches.filter(p => !p.isOwner) })
  },

  viewReminders() {
    require('../../utils/care-receipt').openReceipt({ profileId: this.data.currentId, startReminder: true })
  },

  loadProfileData(profileId) {
    const seq = this.medSeq = (this.medSeq || 0) + 1
    this.setData({ medLoading: true, medicines: [], expiring: [] })
    return Promise.all([
      api.listProfileMedicines(profileId).catch(() => []),
      api.getExpiring(profileId, 30).catch(() => ({ items: [] }))
    ]).then(([meds, exp]) => {
      if (seq !== this.medSeq || this.data.currentId !== profileId) return
      const medicines = (meds || []).map((m) => Object.assign({}, m, {
        expiryText: m.expiryDate || '未填写有效期',
        expiryLabel: m.expiryDate ? expiryLabel(
          Math.ceil((new Date(String(m.expiryDate).replace(/-/g, '/')) - new Date()) / 86400000)
        ) : '',
        hasExpiry: !!m.expiryDate
      }))
      const expiring = (exp && exp.items || []).map((item) => Object.assign({}, item, {
        daysLabel: expiryLabel(item.daysToExpiry),
        urgent: item.daysToExpiry <= 7
      }))
      this.setData({ medicines, expiring, medLoading: false })
    }).catch(() => {
      if (seq === this.medSeq && this.data.currentId === profileId) this.setData({ medLoading: false })
    })
  },

  /** 顶部成员条：页内切换，不返回上一页（与从首页进来时的 choose 行为不同） */
  switchMember(e) {
    const item = e.currentTarget.dataset.item
    if (!item || item.id === this.data.currentId) return
    require('../../utils/speech-focus').stop()
    const list = this.data.list.map((p) => Object.assign({}, p, { isCurrent: p.id === item.id }))
    this.setData({ list, currentId: item.id, current: list.find((p) => p.id === item.id) })
    this.filterMembers()
    this.loadProfileData(item.id)
  },

  /** 从列表卡片进入详情（保留原入口）；切换档案必须点按钮，避免"想看看"却把当前档案换掉 */
  openDetail(e) {
    const id = e.currentTarget.dataset.id
    if (!id) return
    wx.navigateTo({ url: '/pages/profile-detail/profile-detail?id=' + encodeURIComponent(id) })
  },

  choose(e) {
    this.switchMember(e)
  },

  /**
   * 家庭成员档案与病史/过敏史都复用详情页的编辑弹层。
   *
   * 只有档案确实没有任何资料时才自动展开弹层引导补填；已有出生日期、性别、身高、
   * 病史等任一项，就正常进详情页展示，由用户自己点「编辑档案」——
   * 避免"点了编辑资料，详情被弹层盖住"的体验。
   */
  editProfile() {
    const id = this.data.currentId
    if (!id) return
    const current = this.data.current || {}
    const hasData = ['personName', 'gender', 'birthDate', 'heightCm', 'weightKg', 'medicalHistory', 'allergyHistory']
      .some((key) => {
        const value = current[key]
        return value !== null && value !== undefined && String(value).trim() !== ''
      })
    wx.navigateTo({
      url: '/pages/profile-detail/profile-detail?id=' + encodeURIComponent(id) + (hasData ? '' : '&edit=1')
    })
  },

  addMedicineScan() {
    this.openMedicineEdit()
  },

  addMedicine() {
    this.openMedicineEdit()
  },

  editMedicine(e) {
    const item = e.currentTarget.dataset.item
    if (!item) return
    this.openMedicineEdit(item.id)
  },

  openMedicineEdit(id) {
    const profileId = this.data.currentId
    if (!profileId) {
      wx.showToast({ title: '请先创建用药档案', icon: 'none' })
      return
    }
    let url = '/pages/profile-medicine-edit/profile-medicine-edit?profileId=' + encodeURIComponent(profileId)
    if (id) url += '&id=' + encodeURIComponent(id)
    wx.navigateTo({ url })
  },

  goStatistics() {
    if (!this.data.currentId) return
    wx.navigateTo({ url: '/pages/statistics/statistics?profileId=' + encodeURIComponent(this.data.currentId) })
  },

  goPlans() {
    const current = this.data.current
    if (!current) return
    wx.navigateTo({ url: '/pages/plan-list/plan-list?profileId=' + encodeURIComponent(current.id)
      + '&name=' + encodeURIComponent(current.displayName) })
  },

  /** 新建是独立页面（字段多、要填创建原因），不再用底部弹层 */
  openCreate() {
    this.navigateToCreate()
  }
})
