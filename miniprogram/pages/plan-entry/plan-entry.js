require('../../utils/care-mode').register({
  onShow() { getApp().requireSession() },
  openPlanList: require('../../utils/open-plan-list')
})
