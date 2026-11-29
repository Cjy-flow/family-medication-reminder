App({
  globalData: {
    user: null,
    profileId: ''
  },

  onLaunch() {
    const user = wx.getStorageSync('user')
    if (user) {
      this.globalData.user = user
      this.globalData.profileId = user.currentProfileId || ''
    }
  },

  setSession(token, user) {
    wx.setStorageSync('token', token)
    wx.setStorageSync('user', user)
    this.globalData.user = user
    this.globalData.profileId = user.currentProfileId || ''
  },

  clearSession() {
    wx.removeStorageSync('token')
    wx.removeStorageSync('user')
    this.globalData.user = null
    this.globalData.profileId = ''
  }
})
