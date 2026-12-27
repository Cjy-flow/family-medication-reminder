function openReceipt(receipt) {
  const id = receipt.profileId
  if (!id) return
  if (receipt.startReminder) {
    getApp().globalData.reminderProfileId = id
    wx.switchTab({ url: '/pages/reminders/reminders' })
  } else {
    const route = receipt.hasPlanBundle ? 'plan-list/plan-list?profileId=' : 'profile-detail/profile-detail?id='
    wx.navigateTo({ url: '/pages/' + route + encodeURIComponent(id) })
  }
}
module.exports = { openReceipt }
