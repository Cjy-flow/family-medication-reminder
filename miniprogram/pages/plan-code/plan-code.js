const api = require('../../utils/api')

require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    code: '',
    preview: null,
    plans: [],
    profiles: [],
    profileNames: [],
    profileIndex: 0,
    loading: true,
    busy: false,
    missing: false,
    loadError: false
  },

  onLoad(options) {
    const code = (options && options.code) || ''
    // 计划从消息中心或家庭照护待办点开：不再输入、粘贴或展示任何码
    if (!code) {
      this.setData({ loading: false, missing: true })
      return
    }
    this.setData({ code: String(code) })
    this.loadProfiles().then(() => this.loadPreview())
  },

  loadProfiles() {
    return api.listProfiles()
      .then((rows) => {
        const profiles = (rows || []).filter((entry) => entry.isOwner)
        this.setData({
          profiles,
          profileNames: profiles.map((p) => p.displayName + '（' + (p.profileType === 'SELF' ? '本人' : '被照护型') + '）')
        })
      })
      .catch(() => {})
  },

  loadPreview() {
    const code = this.data.code
    if (!code) return
    this.setData({ loading: true, loadError: false })
    api.previewPlanCode(code)
      .then((res) => {
        const plans = (res.plans || []).map((p) => Object.assign({}, p, {
          timeText: (p.times || []).join(' / ')
        }))
        const profiles = this.data.profiles
        // 授权直发的计划已绑定接收档案：直接定位到那一份，避免落到别的档案上
        let index = profiles.length === 1 ? 0 : this.data.profileIndex
        if (res.targetProfileId) {
          const found = profiles.findIndex((p) => p.id === res.targetProfileId)
          index = found
        }
        this.setData({
          oldNumber: res.before ? res.before.id.slice(-6) : '',
          oldTimes: res.before ? (res.before.times || []).join(' / ') : '',
          changes: res.before && plans.length ? [
            ['药品', 'medicineName'], ['用法', 'dosageText'], ['剂量', 'doseAmount'], ['剂量单位', 'doseUnit'],
            ['服药时间', 'times'], ['开始日期', 'startDate'], ['持续天数', 'durationDays'], ['间隔', 'intervalDays']
          ].filter(pair => String(res.before[pair[1]] || '') !== String(plans[0][pair[1]] || '')).map(pair => pair[0]).join('、') : '',
          preview: Object.assign({}, res, {
            sourceText: res.delivery === 'AUTHORIZATION'
              ? '照护授权 · 用药计划'
              : '家属代录 · 用药计划'
          }),
          plans,
          receipt: res.accepted && res.targetProfileId ? {
            profileId: res.targetProfileId, startReminder: res.startReminder !== false, hasPlanBundle: true
          } : null,
          profileIndex: index,
          loading: false
        })
      })
      .catch(() => this.setData({ loading: false, loadError: true }))
  },

  onProfile(e) {
    this.setData({ profileIndex: Number(e.detail.value) })
  },

  goNotifications() {
    wx.navigateTo({ url: '/pages/notifications/notifications' })
  },

  viewReceipt() {
    require('../../utils/care-receipt').openReceipt(this.data.receipt)
  },

  reject() {
    if (this.data.busy) return
    wx.showModal({ title: '拒绝本次计划？', content: '不会更改已有提醒。', success: r => {
      if (!r.confirm || this.data.busy) return
      this.setData({ busy: true })
      api.rejectPlanCode(this.data.code).then(() => this.setData({ busy: false, rejected: true }))
        .catch(() => this.setData({ busy: false }))
    } })
  },

  accept() {
    const { preview, profiles, profileIndex, code, busy } = this.data
    if (busy || !preview || this.data.receipt || this.data.rejected) return
    if (!profiles.length) {
      wx.showToast({ title: '请先创建用药档案', icon: 'none' })
      return
    }
    if (preview.accepted) {
      wx.showToast({ title: '该计划已被接收', icon: 'none' })
      return
    }
    const profile = profiles[profileIndex]
    if (!profile || (preview.targetProfileId && preview.targetProfileId !== profile.id)) {
      wx.showToast({ title: '该计划与当前账号的本人档案不匹配', icon: 'none' })
      return
    }
    // 发送人选择"仅用药计划"时，接收只落计划、不生成剂次；提醒可在计划列表里再开
    const willRemind = preview.startReminder !== false
    wx.showModal({
      title: preview.before ? '确认切换计划' : willRemind ? '确认接收并开启提醒' : '确认接收用药计划',
      content: preview.before ? '确认后更新「' + profile.displayName + '」中「' + preview.before.medicineName +
        '」的未来安排，保留既往记录。' + (preview.changeKind !== 'REPLACE' ? '沿用当前提醒状态。' : willRemind ? '按新计划提醒。' : '新计划暂不开启提醒。') : '提供人：' + (preview.providerName || '-') + '；接收档案：' + profile.displayName + '。'
        + (willRemind ? '确认后会按计划开始提醒。' : '确认后只保存计划，暂不开启提醒。'),
      confirmText: '确认接收',
      success: (res) => {
        if (!res.confirm || this.data.busy || this.data.receipt) return
        this.setData({ busy: true })
        api.acceptPlanCode(code, { profileId: profile.id, confirmed: true })
          .then(result => {
            if (!result || !result.planIds || !result.planIds.length) throw new Error('未收到已保存的计划')
            require('../../utils/care-speech').feedback(this, 'accepted')
            this.setData({ busy: false, receipt: { profileId: profile.id,
              startReminder: preview.before && preview.changeKind !== 'REPLACE' ? false : willRemind, hasPlanBundle: true } })
          })
          .catch(err => {
            this.setData({ busy: false })
            wx.showModal({ title: '接收未完成', content: (err.message || '请检查网络') + '，请核对后重试。', showCancel: false })
          })
      }
    })
  }
})
