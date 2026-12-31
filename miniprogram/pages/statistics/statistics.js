const api = require('../../utils/api')

const formatDate = (d) => {
  const pad = (n) => (n < 10 ? '0' + n : '' + n)
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}
const today = () => formatDate(new Date())
/** offset=0 本月，offset=1 上月；本月截至今天，上月截至月末 */
const monthRange = (offset) => {
  const now = new Date()
  const first = new Date(now.getFullYear(), now.getMonth() - offset, 1)
  const last = offset === 0 ? now : new Date(now.getFullYear(), now.getMonth() - offset + 1, 0)
  return { from: formatDate(first), to: formatDate(last) }
}
require('../../utils/care-mode').register({
  onAssistantOpen: require('../../utils/ai-float').onAssistantOpen,
  data: {
    ...monthRange(0),
    today: today(),
    loading: true,
    failed: false,
    summary: null,
    plans: [],
    expiring: [],
    withinDays: 30,
    profileName: '',
    disclaimer: '',
    rateText: '暂无数据'
  },

  onLoad(options) {
    this.setData({ ...monthRange(0), today: today() })
    this.profileId = (options && options.profileId) || undefined
    this.load()
  },

  onFrom(e) { this.setData({ from: e.detail.value }, () => this.load()) },
  onTo(e) { this.setData({ to: e.detail.value }, () => this.load()) },

  /** 快捷项只改 from/to，统计与导出仍走原有 load / exportReport，不引入新接口 */
  applyThisMonth() { this.setData(monthRange(0), () => this.load()) },
  applyLastMonth() { this.setData(monthRange(1), () => this.load()) },

  load() {
    if (this.data.from > this.data.to) {
      wx.showToast({ title: '开始日期不能晚于结束日期', icon: 'none' })
      return
    }
    const seq = this.loadSeq = (this.loadSeq || 0) + 1
    this.setData({ loading: true, failed: false })
    Promise.all([
      api.getStatistics({ from: this.data.from, to: this.data.to, ...(this.profileId ? { profileId: this.profileId } : {}) }),
      api.getExpiring(this.profileId)
    ])
      .then(([stats, expiring]) => {
        if (seq !== this.loadSeq) return
        const summary = (stats && stats.summary) || null
        const rate = summary && typeof summary.onTimeRate === 'number'
          ? summary.onTimeRate + '%' : '暂无数据'
        this.setData({
          loading: false,
          summary,
          plans: (stats && stats.plans) || [],
          profileId: this.profileId || (stats && stats.profileId) || '',
          profileName: (stats && stats.profileName) || '',
          disclaimer: (stats && stats.disclaimer) || '',
          rateText: rate,
          expiring: (expiring && expiring.items) || [],
          withinDays: (expiring && expiring.withinDays) || 30
        })
      })
      .catch(() => { if (seq === this.loadSeq) this.setData({ loading: false, failed: true }) })
  },

  /** 真实导出：后端返回带 UTF-8 BOM 的 CSV 二进制，写入本地临时文件后转发保存 */
  exportReport() {
    const { from, to, profileId, loading, failed } = this.data
    if (loading || failed) return wx.showToast({ title: '请先成功加载统计', icon: 'none' })
    if (!from || !to || from > to) {
      wx.showToast({ title: '请检查导出日期区间', icon: 'none' })
      return
    }
    wx.showLoading({ title: '正在导出…', mask: true })
    api.exportStatistics({ from, to, ...(profileId ? { profileId } : {}) })
      .then((buffer) => {
        const filePath = wx.env.USER_DATA_PATH + '/用药统计-' + to + '.csv'
        // writeFile 的 data 支持 String 或 ArrayBuffer；这里直接写 ArrayBuffer，
        // 二进制内容下 encoding 被忽略（如极老基础库需兼容，可换成 new Uint8Array(buffer)）。
        return new Promise((resolve, reject) => {
          wx.getFileSystemManager().writeFile({
            filePath,
            data: buffer,
            encoding: 'binary',
            success: () => resolve(filePath),
            fail: reject
          })
        })
      })
      .then((filePath) => {
        wx.hideLoading()
        wx.shareFileMessage({
          filePath,
          fail: err => { if (!/cancel/i.test(err && err.errMsg)) this.showExportFallback() }
        })
      })
      .catch(() => {
        wx.hideLoading()
        this.showExportFallback()
      })
  },

  showExportFallback() {
    wx.showModal({
      title: '导出失败',
      content: '导出失败，请检查网络或稍后重试',
      showCancel: false,
      confirmText: '知道了'
    })
  }
})
