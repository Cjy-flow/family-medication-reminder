const api = require('../../utils/api')

const today = () => {
  const d = new Date()
  const pad = (n) => (n < 10 ? '0' + n : '' + n)
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}
const daysAgo = (n) => {
  const d = new Date(Date.now() - n * 86400000)
  const pad = (v) => (v < 10 ? '0' + v : '' + v)
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}
Page({
  data: {
    from: daysAgo(29),
    to: today(),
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

  onLoad() {
    this.load()
  },

  onFrom(e) { this.setData({ from: e.detail.value }) },
  onTo(e) { this.setData({ to: e.detail.value }) },

  load() {
    if (this.data.from > this.data.to) {
      wx.showToast({ title: '开始日期不能晚于结束日期', icon: 'none' })
      return
    }
    this.setData({ loading: true, failed: false })
    Promise.all([
      api.getStatistics({ from: this.data.from, to: this.data.to }),
      api.getExpiring()
    ])
      .then(([stats, expiring]) => {
        const summary = (stats && stats.summary) || null
        const rate = summary && typeof summary.adherenceRate === 'number'
          ? summary.adherenceRate + '%' : '暂无数据'
        this.setData({
          loading: false,
          summary,
          plans: (stats && stats.plans) || [],
          profileName: (stats && stats.profileName) || '',
          disclaimer: (stats && stats.disclaimer) || '',
          rateText: rate,
          expiring: (expiring && expiring.items) || [],
          withinDays: (expiring && expiring.withinDays) || 30
        })
      })
      .catch(() => this.setData({ loading: false, failed: true }))
  },

  /** 报告导出走 Web 后台：小程序不落本地文件，避免把医疗数据留在手机文件管理器里 */
  exportHint() {
    wx.showModal({
      title: '导出报告',
      content: 'CSV 报告请在 Web 端「用药统计」页点击「导出 CSV 报告」下载。小程序只做查看，不把服药记录写入手机文件。',
      showCancel: false,
      confirmText: '知道了'
    })
  }
})
