Page({
  onShow() { getApp().requireSession() },
  openPlanList: require('../../utils/open-plan-list')
})
