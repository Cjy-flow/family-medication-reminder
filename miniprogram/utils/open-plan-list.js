module.exports = function openPlanList(e) {
    const { purpose, profileId, profileName, readonly } = e.detail
    const path = '/pages/plan-list/plan-list'
    if (!profileId) {
      // 草稿保存提示和本人保存结果仍使用原来的账号草稿入口。
      if (purpose === 'own') wx.navigateTo({ url: path })
      else wx.showToast({ title: '请先选择家人档案', icon: 'none' })
      return
    }
    if (purpose !== 'own' && purpose !== 'family') return
    const query = '?purpose=' + purpose + '&profileId=' + encodeURIComponent(profileId)
      + (profileName ? '&name=' + encodeURIComponent(profileName) : '')
      + (readonly ? '&readonly=1' : '')
    wx.navigateTo({ url: path + query })
  }
