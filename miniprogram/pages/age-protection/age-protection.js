const api = require('../../utils/api')
const labels = { PENDING: '待处理', APPROVED: '已同意，等待本人核验', ACTIVE: '已生效',
  WITHDRAWN: '已撤回', REFUSED: '已拒绝', EXPIRED: '已过期', GUARDIAN_REQUIRED: '需申请监护人同意' }
const kinds = { UNKNOWN: '待完善本人信息', UNDER_8: '请由监护人代管', CHILD: '监护人同意', TEEN: '建议由家属协助核对用药计划',
  ADULT: '已完善本人信息', SENIOR: '可邀请家人照护，也可自主管理' }
require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: { info: null, list: [], busy: false, error: '' },
  onShow() { this.reload() },
  async reload() {
    const seq = this.seq = (this.seq || 0) + 1
    this.setData({ error: '', list: [], info: null })
    try {
      const info = await api.ageGuidance()
      if (seq !== this.seq) return
      const canHandle = ['ADULT', 'SENIOR'].includes(info.kind)
      this.setData({ info, canHandle, title: kinds[info.kind], stateLabel: labels[info.state] })
      if (!canHandle) return
      const items = await api.guardianConsents()
      if (seq === this.seq) this.setData({ list: items.map(i => ({ ...i, label: labels[i.state],
        deadline: String(i.expiresAt || '').replace('T',' ').slice(0,16) })) })
    } catch (err) {
      if (seq === this.seq) this.setData({ error: err.message || '加载失败，点击重试' })
    }
  },
  complete(e) {
    wx.showToast({ title: e.detail.message, icon: 'none' })
    this.reload()
  },
  showForm() { this.selectComponent('#ageForm').start(this.data.info) },
  check(e) {
    const i = e.currentTarget.dataset.index
    this.setData({ ['list[' + i + '].confirmed']: e.detail.value.length === 2 })
  },
  decide(e) {
    const { index, action } = e.currentTarget.dataset
    const item = this.data.list[index]
    if (this.data.busy || !item || (action === 'APPROVE' && !item.confirmed)) return
    this.setData({ busy: true })
    const release = () => this.setData({ busy: false })
    const text = { APPROVE: '同意本次注册和必要的信息处理？档案授权需另行确认。', REFUSE: '确定拒绝这次申请？',
      WITHDRAW: '撤回后，将限制需同意的信息处理，已有记录保留。确定撤回？' }
    wx.showModal({
      title: item.childMask, content: text[action],
      fail: release,
      success: async res => {
        try {
          if (!res.confirm) return
          const result = await api.decideConsent(item.id, { action, relationshipConfirmed: !!item.confirmed,
            noticeAccepted: !!item.confirmed })
          wx.showToast({ title: result.message, icon: 'none' })
          await this.reload()
        } catch (err) {
          wx.showToast({ title: err.message || '操作失败，请重试', icon: 'none' })
        } finally { release() }
      }
    })
  }
})
