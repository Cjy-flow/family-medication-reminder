const api = require('../../utils/api')
const fmt = require('../../utils/format')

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

Page({
  data: {
    list: [],
    loading: true,
    profiles: [],
    profileNames: [],
    profileIndex: -1,
    profileName: '',
    relationNames: RELATION_OPTIONS.map((item) => item.label),
    relationIndex: -1,
    relationName: '',
    inviteeName: '',
    showInvite: false,
    busy: false
  },

  onShow() {
    this.load()
  },

  load() {
    return Promise.all([api.listFamilyRelations(), api.listProfiles()])
      .then(([rows, profiles]) => {
        const list = (rows || []).map((r) => Object.assign({}, r, {
          relationText: RELATION_LABELS[r.relationType] || r.relationType || '家属',
          labels: fmt.authorizationLabels(r.authorizations),
          active: r.status === 'ACTIVE',
          confirmedText: r.confirmedAt ? fmt.dateText(r.confirmedAt) : '待确认'
        }))
        this.setData({
          list,
          profiles: profiles || [],
          profileNames: (profiles || []).map((p) => p.displayName),
          loading: false
        })
      })
      .catch(() => this.setData({ loading: false }))
  },

  openInvite() {
    if (!this.data.profiles.length) {
      wx.showModal({
        title: '还没有用药档案',
        content: '请先在「用药档案」里新建档案，再把档案授权给家属。',
        showCancel: false
      })
      return
    }
    this.setData({ showInvite: true })
  },

  closeInvite() {
    if (this.data.busy) return
    this.setData({ showInvite: false })
  },

  onProfileChange(e) {
    const index = Number(e.detail.value)
    this.setData({
      profileIndex: index,
      profileName: this.data.profileNames[index] || ''
    })
  },

  onRelationChange(e) {
    const index = Number(e.detail.value)
    this.setData({
      relationIndex: index,
      relationName: this.data.relationNames[index] || ''
    })
  },

  onNameInput(e) {
    this.setData({ inviteeName: e.detail.value })
  },

  createInvite() {
    if (this.data.busy) return
    const profile = this.data.profiles[this.data.profileIndex]
    if (!profile) {
      wx.showToast({ title: '请选择要共享的档案', icon: 'none' })
      return
    }
    const relation = RELATION_OPTIONS[this.data.relationIndex]
    this.setData({ busy: true })
    api.createFamilyInvitation({
      profileId: profile.id,
      inviteeName: (this.data.inviteeName || '').trim(),
      proposedRelation: relation ? relation.value : ''
    })
      .then((invite) => {
        const code = invite.invitationCode || ''
        this.setData({ busy: false, showInvite: false })
        wx.setClipboardData({
          data: code,
          success: () => {
            wx.showModal({
              title: '邀请码 ' + code,
              content: '已复制到剪贴板，请发给家属。对方在小程序「家庭与照护」里输入即可接受，邀请 7 天内有效。',
              showCancel: false
            })
          },
          fail: () => {
            wx.showModal({
              title: '邀请码 ' + code,
              content: '请把邀请码发给家属，对方在小程序「家庭与照护」里输入即可接受。',
              showCancel: false
            })
          }
        })
      })
      .catch(() => this.setData({ busy: false }))
  },

  claimInvite() {
    wx.showModal({
      title: '接受照护邀请',
      editable: true,
      placeholderText: '请输入邀请码，如 FAM-XXXXXXXX',
      success: (res) => {
        if (!res.confirm) return
        const code = (res.content || '').trim().toUpperCase()
        if (!code) return
        api.claimFamilyInvitation(code)
          .then((invite) => {
            wx.showModal({
              title: '确认接受授权',
              content: (invite.inviterName || '对方') + ' 邀请你照护「' + (invite.profileName || '用药档案') + '」。接受后可查看该档案的用药提醒与服药记录。',
              confirmText: '接受',
              success: (r) => {
                if (!r.confirm) return
                api.respondFamilyInvitation(invite.id, 'ACCEPTED')
                  .then(() => {
                    wx.showToast({ title: '已接受授权', icon: 'success' })
                    this.load()
                  })
                  .catch(() => {})
              }
            })
          })
          .catch(() => {})
      }
    })
  },

  revoke(e) {
    const item = e.currentTarget.dataset.item
    wx.showModal({
      title: '撤销照护授权',
      content: '撤销后，' + item.relatedUserName + ' 将不能再查看该档案的提醒与记录。已发生的服药记录会保留。',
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
