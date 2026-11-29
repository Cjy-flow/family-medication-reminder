const api = require('../../utils/api')
const app = getApp()

/**
 * 档案类型文案与 Web 端 frontend/src/utils/format.js 的 PROFILE_TYPE_LABELS 一致。
 * 不在页面里各写一份，否则同一份档案在两个客户端会显示成不同的叫法。
 */
const PROFILE_TYPE_LABELS = { SELF: '本人型', DEPENDENT: '被照护型', MIXED: '混合型' }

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

Page({
  data: {
    list: [],
    currentId: '',
    loading: true,
    busy: false
  },

  onShow() {
    this.load()
  },

  load() {
    return Promise.all([api.listProfiles(), api.getMe()])
      .then(([rows, me]) => {
        const items = rows || []
        const currentId = (me && me.currentProfileId) || (items[0] ? items[0].id : '')
        const list = items.map((p) => Object.assign({}, p, {
          typeText: PROFILE_TYPE_LABELS[p.profileType] || p.profileType || '未知类型',
          // relationLabel 由服务端计算（本人档案 / 被授权档案），前端不自行推断归属
          relationText: p.relationLabel || (p.isOwner ? '本人档案' : '被授权档案'),
          statusText: p.status === 'ACTIVE' ? '可用' : '已归档',
          birthText: p.birthDate || '未填写',
          contactText: p.emergencyContactName || '未填写',
          reasonText: p.creationReason || '未填写',
          ageText: ageOf(p.birthDate),
          isCurrent: p.id === currentId
        }))
        this.setData({ list, currentId, loading: false })
      })
      .catch(() => this.setData({ loading: false }))
  },

  /** 卡片整体进详情；切换档案必须点按钮，避免"想看看"却把当前档案换掉 */
  openDetail(e) {
    const id = e.currentTarget.dataset.id
    if (!id) return
    wx.navigateTo({ url: '/pages/profile-detail/profile-detail?id=' + encodeURIComponent(id) })
  },

  choose(e) {
    const item = e.currentTarget.dataset.item
    if (!item || item.id === this.data.currentId || this.data.busy) return
    this.setData({ busy: true })
    api.switchProfile(item.id)
      .then(() => {
        app.globalData.profileId = item.id
        this.setData({ currentId: item.id, busy: false })
        this.load()
        wx.showToast({ title: '已切换到 ' + item.displayName, icon: 'none' })
        /*
         * 从日历 / 首页「切换档案」进来时，切完就该回去，
         * 调用页的 onShow 会按新档案重载；如果本页是栈底则留在原地。
         */
        if (typeof getCurrentPages === 'function' && getCurrentPages().length > 1) {
          setTimeout(() => wx.navigateBack(), 700)
        }
      })
      .catch(() => this.setData({ busy: false }))
  },

  /** 新建是独立页面（字段多、要填创建原因），不再用底部弹层 */
  openCreate() {
    wx.navigateTo({ url: '/pages/profile-create/profile-create' })
  }
})
