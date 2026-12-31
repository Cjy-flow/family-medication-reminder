const { request, upload, download, toLogin } = require('./request')
const { getBaseUrl } = require('./config')

/* ---------- 账号 ---------- */
/** 网络诊断：不鉴权、不弹 toast，由登录页展示具体地址与错误 */
const health = () => request({ url: '/health', auth: false, silent: true, timeout: 5000 })
const sendPasswordResetCode = (data) =>
  request({ url: '/auth/password-reset/code', method: 'POST', data, auth: false, silent: true })
const verifyPasswordResetCode = (data) =>
  request({ url: '/auth/password-reset/verify', method: 'POST', data, auth: false, silent: true })
const completePasswordReset = (data) =>
  request({ url: '/auth/password-reset/complete', method: 'POST', data, auth: false, silent: true, expectedStatus: 204 })
const getMe = (options = {}) => request({ url: '/me', ...options })
/** 修改昵称与登录用户名：后端要求两个字段一起提交（PUT 语义是「提交整份资料」） */
const updateMe = (data) => request({ url: '/me/profile', method: 'PUT', data })
const changePassword = (data) => request({ url: '/me/password', method: 'POST', data })
/** 手机号账号首次设密：验证码发到账号绑定号码，请求体为空（号码不由客户端指定） */
const sendPasswordCode = () => request({ url: '/me/password/code', method: 'POST' })
const setPassword = (data) => request({ url: '/me/password/set', method: 'POST', data })
const switchProfile = (profileId) =>
  request({ url: '/me/current-profile', method: 'POST', data: { profileId } })

/* ---------- 小程序登录：手机号 + 短信验证码 / 微信授权 ---------- */
/** scene 取 LOGIN | REGISTER | BIND；演示环境响应里会带 demoCode */
const sendSmsCode = (phone, scene) =>
  request({ url: '/auth/sms/send', method: 'POST', data: { phone, scene }, auth: false, silent: true })
// 新手机号只取得注册凭证，年龄与监护核验通过后才返回登录态。
const agePost = (url, data, auth = true) => request({ url, method: 'POST', data, auth, silent: true, retryNetwork: false })
const finishRegistration = data => agePost('/auth/registration/complete', data, false)
const completeAge = data => agePost('/me/age', data)
const ageGuidance = () => request({ url: '/me/age', silent: true })
const acknowledgeAge = () => agePost('/me/age/acknowledge', {})
const guardianConsents = () => request({ url: '/me/guardian-consents', silent: true })
const decideConsent = (id, data) => agePost('/me/guardian-consents/' + encodeURIComponent(id), data)
const loginByPhone = (data) => request({ url: '/auth/login/phone', method: 'POST', data, auth: false, silent: true })
const loginByPhonePassword = (data) =>
  request({ url: '/auth/login/phone/password', method: 'POST', data, auth: false, silent: true })
const registerByPhone = (data) =>
  request({ url: '/auth/register/phone', method: 'POST', data, auth: false })
/** code 来自 wx.login；deviceId 只在后端没有 AppSecret 时用于派生稳定演示 openid */
const wechatLogin = (data) => request({ url: '/auth/wechat/login', method: 'POST', data, auth: false, silent: true })
const bindWechatPhone = (data) =>
  request({ url: '/auth/wechat/bind-phone', method: 'POST', data, auth: false, silent: true })
const sendWechatAccountCode = () => request({
  url: '/me/wechat/bind/code', method: 'POST', silent: true, keepPageOnUnauthorized: true, retryNetwork: false
})
const linkCurrentWechat = (data) => request({
  url: '/me/wechat/bind', method: 'POST', data, silent: true, keepPageOnUnauthorized: true, retryNetwork: false
})
/** 解绑前给绑定手机号发验证码；场景与绑定隔离，未绑定微信时后端拒绝 */
const sendWechatUnbindCode = () => request({
  url: '/me/wechat/unbind/code', method: 'POST', silent: true, keepPageOnUnauthorized: true, retryNetwork: false
})
/** 解绑需带短信验证码，页面自行处理各类状态提示 */
const unbindWechat = (data) => request({
  url: '/me/wechat/unbind', method: 'POST', data, silent: true, keepPageOnUnauthorized: true, retryNetwork: false
})

/* ---------- 实名认证 ---------- */
/** silent=true 用于认证中轮询：临时网络错误不弹 toast，下一轮会重试 */
const getRealName = (silent) => request({ url: '/me/real-name', silent: !!silent })
const submitRealName = (data) => request({ url: '/me/real-name', method: 'POST', data })

/* ---------- 档案 ---------- */
const listProfiles = () => request({ url: '/medication-profiles' })
const listProfileDrafts = () => request({ url: '/medication-profiles/drafts', silent: true })
const getProfileDraft = (id) => request({ url: '/medication-profiles/drafts/' + encodeURIComponent(id) })
const saveProfileDraft = (id, data) => request({
  url: '/medication-profiles/drafts' + (id ? '/' + encodeURIComponent(id) : ''),
  method: id ? 'PUT' : 'POST',
  data
})
const createProfile = (data) => request({ url: '/medication-profiles', method: 'POST', data })
/** 只提交服务端 editableFields 里列出的字段；未提交的字段后端视为"本次不改" */
const updateProfile = (id, data) =>
  request({ url: '/medication-profiles/' + encodeURIComponent(id), method: 'PUT', data })

const deleteProfile = (id) =>
  request({ url: '/medication-profiles/' + encodeURIComponent(id), method: 'DELETE' })

/* ---------- 档案内药品资料 ---------- */
const profileMedicinesUrl = (profileId) =>
  '/medication-profiles/' + encodeURIComponent(profileId) + '/medicines'
const listProfileMedicines = (profileId) => request({ url: profileMedicinesUrl(profileId) })
const createProfileMedicine = (profileId, data) =>
  request({ url: profileMedicinesUrl(profileId), method: 'POST', data })
const updateProfileMedicine = (profileId, id, data) =>
  request({ url: profileMedicinesUrl(profileId) + '/' + encodeURIComponent(id), method: 'PUT', data })
const deleteProfileMedicine = (profileId, id) =>
  request({ url: profileMedicinesUrl(profileId) + '/' + encodeURIComponent(id), method: 'DELETE' })

/* ---------- 药品目录 ---------- */
const listMedicines = (keyword) =>
  request({ url: '/medicines' + (keyword ? '?keyword=' + encodeURIComponent(keyword) : '') })
/** 扫包装条码查目录：未收录时后端返回 found=false，前端转手动录入而不是报错 */
const lookupBarcode = (code) =>
  request({ url: '/medicines/barcode/' + encodeURIComponent(code) })
/** 当前档案在服药品的相互作用与过敏冲突核对 */
const checkInteractions = () => request({ url: '/medicines/interactions' })
/** 保存/发送计划前按具体服药时刻预检：同周期重复、药效冲突、跨周期同药间隔与换药衔接作用 */
const checkPlanConflicts = (data) =>
  request({ url: '/reminders/plan-conflicts/check', method: 'POST', data })

/* ---------- 统计与预警 ---------- */
const getAnnouncements = () => request({ url: '/announcements', silent: true })
const getStatistics = (params) => request({ url: '/statistics', data: params || {} })
/** 有效期预警：不传 profileId 时后端按当前档案解析；统计页沿用旧的 30 天调用 */
const getExpiring = (profileId, days) =>
  request({ url: '/statistics/expiring?days=' + (days || 30)
    + (profileId ? '&profileId=' + encodeURIComponent(profileId) : '') })
/** 导出 CSV：后端返回 UTF-8 BOM 二进制，走 download 拿 ArrayBuffer */
const exportStatistics = (params) => download({ url: '/statistics/export', data: params || {}, silent: true })

/* ---------- 通知 ---------- */
const getNotifications = () => request({ url: '/notifications' })
const markNotificationRead = (id) =>
  request({ url: '/notifications/' + encodeURIComponent(id) + '/read', method: 'POST' })
const markNotificationsRead = (ids) =>
  request({ url: '/notifications/read', method: 'POST', data: { ids: ids || [] } })
const markNotificationsUnread = (ids) =>
  request({ url: '/notifications/unread', method: 'POST', data: { ids: ids || [] } })
const deleteNotifications = ids =>
  request({ url: '/notifications/delete', method: 'POST', data: { ids } })
const pendingPlanInvitations = () => request({ url: '/plan-invitations/pending', silent: true })
const markAllNotificationsRead = () => request({ url: '/notifications/read-all', method: 'POST' })

/* ---------- 提醒 ---------- */
const listReminders = (status, profileId, from) => {
  const query = []
  if (status) query.push('status=' + encodeURIComponent(status))
  if (profileId) query.push('profileId=' + encodeURIComponent(profileId))
  if (from) query.push('from=' + encodeURIComponent(from))
  return request({ url: '/reminders' + (query.length ? '?' + query.join('&') : '') })
}
/** 单条提醒详情：历史 MISSED 剂次不在今日待办列表里，只能按 id 直达 */
const getReminder = (id, silent) =>
  request({ url: '/reminders/' + encodeURIComponent(id), silent: !!silent })
const correctIntake = (id, data) =>
  request({ url: '/reminders/' + encodeURIComponent(id) + '/intake', method: 'PUT', data })
const planInventory = (plan, data) => request({
  url: '/reminders/plans/' + encodeURIComponent(plan.id) + '/inventory?profileId=' +
    encodeURIComponent(plan.profileId) + '&medicineId=' + encodeURIComponent(plan.medicineId),
  method: data ? 'PUT' : 'GET', data, retryNetwork: false
})
const refillPlanStock = (id, data) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(id) + '/stock', method: 'POST', data, retryNetwork: false })
const synthesizeAiReply = (text) =>
  request({ url: '/ai/reply-speech', method: 'POST', data: { text }, responseType: 'arraybuffer',
    timeout: 25000, silent: true, retryNetwork: false })
const reminderAction = (id, action, extra) =>
  request({
    url: '/reminders/' + id + '/actions',
    method: 'POST',
    data: Object.assign({ action }, extra || {})
  })

/* ---------- 服药记录 ---------- */
const listRecords = (profileId) =>
  request({ url: '/medication-records', data: profileId ? { profileId } : {} })

/* ---------- 服药日历 ---------- */
/** month 为 YYYY-MM；missedMinutes 为本机漏服判定偏好，缺省由服务端按 60 分钟处理 */
const getCalendar = (params) => request({ url: '/reminders/calendar', data: params || {} })

/* ---------- 提醒渠道（日历 / 语音 / 短信） ---------- */
// 只在请求头传递令牌。文件写入调用方指定的临时工作路径，转发结束后由页面清理。
function exportCalendar(profileId, filePath) {
  const app = getApp()
  const session = app.requireSession()
  if (!session || !profileId) return Promise.reject(new Error('请选择档案并登录'))
  return new Promise((resolve, reject) => {
    wx.downloadFile({
      url: getBaseUrl() + '/reminder-channels/calendar?profileId=' + encodeURIComponent(profileId),
      header: { Authorization: 'Bearer ' + session.token },
      filePath,
      timeout: 30000,
      success(res) {
        if (session !== app.getSession()) return reject(new Error('登录已变更'))
        if (res.statusCode === 401) toLogin()
        if (res.statusCode !== 200 || res.filePath !== filePath) return reject(new Error('日历下载失败'))
        resolve(filePath)
      },
      fail: reject
    })
  })
}

const getChannels = () => request({ url: '/reminder-channels' })
const subscribeReminder = (code, templateId) => request({
  url: '/reminder-channels/wechat', method: 'POST', data: { code, templateId }, retryNetwork: false, silent: true
})
const cancelReminderSubscription = () => request({ url: '/reminder-channels/wechat', method: 'DELETE', silent: true })
const getDeliveryHistory = () => request({ url: '/reminder-channels/deliveries' })
const requestPhoneCode = (phone) =>
  request({ url: '/reminder-channels/phone-code', method: 'POST', data: { phone } })
const verifyPhone = (code) =>
  request({ url: '/reminder-channels/verify-phone', method: 'POST', data: { code } })
const setSmsChannel = (enabled) =>
  request({ url: '/reminder-channels/sms', method: 'PUT', data: { enabled } })

/* ---------- 漏服提醒偏好 ---------- */
const getReminderPreferences = () => request({ url: '/reminder-channels/preferences' })
const updateReminderPreferences = (data) =>
  request({ url: '/reminder-channels/preferences', method: 'PUT', data })

/* ---------- 计划调整 ---------- */
/** 改服药时间点：{ times: ['08:00','20:00'], dosageText? } */
const updatePlanTimes = (planId, data) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId), method: 'PUT', data })
/** 改周期：{ durationDays, intervalDays }，排期会重算，已处理剂次原样保留 */
const updatePlanCycle = (planId, data) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/cycle', method: 'PUT', data })
/** 更正药品：{ medicineId }，历史服药记录的药名快照不受影响；特殊药品由服务端拒绝 */
const updatePlanMedicine = (planId, data) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/medicine', method: 'PUT', data })
/** 停止计划（软删除）：待服剂次作废，已发生记录不抹掉 */
const deletePlan = (planId) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId), method: 'DELETE' })
/** 暂停计划：未来待服剂次作废、计划与历史保留；已过点未确认的剂次仍走漏服逻辑 */
const pausePlan = (planId, profileId) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/pause' + (profileId ? '?profileId=' + encodeURIComponent(profileId) : ''), method: 'POST' })
/** 恢复暂停的计划：按原时间规则重排；暂停期间错过的剂次记为跳过（不算漏服） */
const resumePlan = (planId, profileId) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/resume' + (profileId ? '?profileId=' + encodeURIComponent(profileId) : ''), method: 'POST' })
/** 开启保存时未启用提醒的计划：按计划规则排期，已过去的时刻记为跳过 */
const enablePlan = (planId, profileId) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/enable' + (profileId ? '?profileId=' + encodeURIComponent(profileId) : ''), method: 'POST' })
/** 紧急停止本计划后续提醒（保留计划与历史，可重新开启） */
const stopPlanReminder = (planId, profileId) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/stop-reminder' + (profileId ? '?profileId=' + encodeURIComponent(profileId) : ''), method: 'POST' })

/* ---------- 用药计划列表 ---------- */
/** profileId 必填；status 取 PLANS / ACTIVE / DISABLED / PAUSED / ENDED / STOPPED / DELETED */
const planAction = (id, action, data) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(id) + '/' + action, method: 'POST', data })
const accountClosure = () => request({ url: '/me/account-closure', silent: true })
const closeMembership = currentPassword => request({ url: '/me/close-account', method: 'POST', data: { currentPassword }, expectedStatus: 204, silent: true })
const logoutSession = () => request({ url: '/auth/logout', method: 'POST', expectedStatus: 204, silent: true })
const selfEditGrant = (relation, code, enabled) =>
  request({ url: '/family/relations/' + encodeURIComponent(relation) + '/self-edit-permissions/' + code + '?enabled=' + enabled, method: 'PUT' })
const planGrant = (relation, code, enabled) =>
  request({ url: '/family/relations/' + encodeURIComponent(relation) + '/plan-permissions/' + code + '?enabled=' + enabled, method: 'PUT' })

const listPlanHistory = (params) =>
  request({ url: '/reminders/plan-history', data: params || {} })
const getPlanHistory = (id) =>
  request({ url: '/reminders/plan-history/' + encodeURIComponent(id) })

/* ---------- 用药计划确认 ---------- */
/** code 只来自消息中心链接，页面不展示、不要求用户输入 */
const previewPlanCode = (code) =>
  request({ url: '/plan-invitations/' + encodeURIComponent(code) })
const acceptPlanCode = (code, data) =>
  request({ url: '/plan-invitations/' + encodeURIComponent(code) + '/accept', method: 'POST', data })

/* ---------- 智能问答 ---------- */
const askPage = (data) => request({ url: '/ai/ask/page', method: 'POST', data, timeout: 40000, retryNetwork: false })
const askAi = (data) => request({ url: '/ai/ask', method: 'POST', data, timeout: 40000 })
const historyScope = profileId => profileId ? '?profileId=' + encodeURIComponent(profileId) : ''
const listAiConversations = profileId => request({ url: '/ai/conversations' + historyScope(profileId) })
const getAiConversation = (id, profileId) => request({ url: '/ai/conversations/' + encodeURIComponent(id) + historyScope(profileId) })
const deleteAiConversations = (ids) =>
  request({ url: '/ai/conversations/delete', method: 'POST', data: { ids } })
const renameAiConversation = (id, title) =>
  request({ url: '/ai/conversations/' + encodeURIComponent(id) + '/rename', method: 'POST', data: { title } })
const pinAiConversation = (id, pinned) =>
  request({ url: '/ai/conversations/' + encodeURIComponent(id) + '/pin', method: 'POST', data: { pinned } })

/** 提问前先单独上传图片：拍完能撤下重拍，发送时只带 imageId */
const uploadAiImage = (filePath) => upload({ url: '/ai/images', filePath })
/** 语音转文字：WAV/16k/单声道，回填输入框由用户核对，不自动发送 */
const transcribeAudio = (filePath) => upload({ url: '/ai/transcriptions', filePath, timeout: 90000 })

/* ---------- 计划录入助手 ---------- */
/** 纯文本资料：走 JSON 端点，避免为了 multipart 硬造一个文件 */
const extractPlanText = (data) =>
  request({ url: '/plan-imports/extract-text', method: 'POST', data, timeout: 100000 })
/** 图片资料：multipart，字段名固定 file */
const extractPlanImage = (filePath, formData) =>
  upload({ url: '/plan-imports/extract', filePath, formData, timeout: 100000 })
/** 表单填写：不识别，直接按手填内容建草稿 */
const createManualPlanDraft = (data) =>
  request({ url: '/plan-imports/manual', method: 'POST', data })
const confirmPlanDraft = (id, data) =>
  request({ url: '/plan-imports/' + encodeURIComponent(id) + '/confirm', method: 'POST', data, timeout: 60000 })
/** 保存草稿：把核对后的候选内容与收件设置写回 PENDING 草稿，不创建计划 */
const updatePlanDraft = (id, data) =>
  request({ url: '/plan-imports/' + encodeURIComponent(id), method: 'PUT', data })
/** 我的待核对草稿：中断录入后回来继续的入口 */
const listPlanDrafts = () => request({ url: '/plan-imports' })
/** 取回完整草稿（候选内容）用于继续编辑 */
const getPlanDraft = (id) =>
  request({ url: '/plan-imports/' + encodeURIComponent(id) })
/** 丢弃草稿：服务端会把原始图片与原文一并清空，只留审计行 */
const discardPlanDraft = (id) =>
  request({ url: '/plan-imports/' + encodeURIComponent(id), method: 'DELETE' })

/* ---------- 家庭授权 ---------- */
const listFamilyRelations = () => request({ url: '/family/relations' })
const revokeFamilyRelation = (id) =>
  request({ url: '/family/relations/' + id, method: 'DELETE' })

/* ---------- 照护申请（家属发起，档案主人审批） ---------- */
/** 列表同时含"发给我的"和"我发起的"，由服务端下发 myRole 区分 */
const listCareRequests = () => request({ url: '/family/care-requests' })
/** 当前账号能否发起新的照护申请：{ allowed, code, reason }，被照护且计划执行中时 allowed=false */
const getCareEligibility = () => request({ url: '/family/care-requests/eligibility' })
const listTransferablePlans = (profileId) =>
  request({ url: '/family/transferable-plans?profileId=' + encodeURIComponent(profileId) })
const sendCarePlans = (id, planTokens, startReminder) =>
  request({ url: '/family/care-requests/' + encodeURIComponent(id) + '/plans', method: 'POST', data: { planTokens, startReminder } })
const createCareRequest = (data) =>
  request({ url: '/family/care-requests', method: 'POST', data })
/** 按内部标识读取照护申请：只有被申请人能读，返回申请人、关系与说明 */
const getCareRequestByCode = (code) =>
  request({ url: '/family/care-requests/by-code/' + encodeURIComponent(code) })
const approveCareRequest = (id, data) =>
  request({ url: '/family/care-requests/' + id + '/approve', method: 'POST', data })
const rejectCareRequest = (id) =>
  request({ url: '/family/care-requests/' + id + '/reject', method: 'POST' })
const revokeCareRequest = (id) =>
  request({ url: '/family/care-requests/' + id, method: 'DELETE' })

module.exports = {
  health,
  getMe,
  sendPasswordResetCode,
  verifyPasswordResetCode,
  completePasswordReset,
  updateMe,
  changePassword,
  sendPasswordCode,
  setPassword,
  switchProfile,
  sendSmsCode,
  finishRegistration, completeAge, ageGuidance, acknowledgeAge, guardianConsents, decideConsent,
  loginByPhone,
  loginByPhonePassword,
  registerByPhone,
  wechatLogin,
  bindWechatPhone,
  unbindWechat,
  sendWechatAccountCode,
  sendWechatUnbindCode,
  linkCurrentWechat,
  getRealName,
  submitRealName,
  listProfiles,
  createProfile,
  listProfileDrafts,
  getProfileDraft,
  saveProfileDraft,
  updateProfile,
  deleteProfile,
  listProfileMedicines,
  createProfileMedicine,
  updateProfileMedicine,
  deleteProfileMedicine,
  listMedicines,
  lookupBarcode,
  checkInteractions,
  checkPlanConflicts,
  getAnnouncements,
  getStatistics,
  getExpiring,
  exportStatistics,
  getNotifications,
  markNotificationRead,
  markNotificationsRead,
  markNotificationsUnread,
  markAllNotificationsRead,
  deleteNotifications,
  pendingPlanInvitations,
  listReminders,
  listFamilyReminders: (from, through, profileId) => request({
    url: '/reminders/family', silent: true, data: { from, ...(through ? { through } : {}), ...(profileId ? { profileId } : {}) }
  }),
  getReminder,
  reminderAction,
  correctIntake,
  planInventory,
  refillPlanStock,
  synthesizeAiReply,
  listRecords,
  getCalendar,
  exportCalendar, getChannels, subscribeReminder, cancelReminderSubscription,
  getReminderPreferences,
  updateReminderPreferences,
  getDeliveryHistory,
  requestPhoneCode,
  verifyPhone,
  setSmsChannel,
  updatePlanTimes,
  updatePlanCycle,
  updatePlanMedicine,
  deletePlan,
  pausePlan,
  resumePlan,
  enablePlan,
  stopPlanReminder,
  planAction, planGrant, selfEditGrant, accountClosure, closeMembership, logoutSession,
  listPlanHistory,
  getPlanHistory,
  previewPlanCode,
  acceptPlanCode,
  rejectPlanCode: code => request({ url: '/plan-invitations/' + encodeURIComponent(code) + '/reject', method: 'POST' }),
  withdrawPlan: id => request({ url: '/plan-invitations/' + encodeURIComponent(id) + '/withdraw', method: 'POST' }),
  askPage,
  askAi,
  listAiConversations,
  getAiConversation,
  deleteAiConversations,
  renameAiConversation,
  pinAiConversation,
  uploadAiImage,
  transcribeAudio,
  extractPlanText,
  extractPlanImage,
  createManualPlanDraft,
  confirmPlanDraft,
  updatePlanDraft,
  listPlanDrafts,
  getPlanDraft,
  discardPlanDraft,
  pausePlan,
  resumePlan,
  listFamilyRelations,
  revokeFamilyRelation,
  listCareRequests,
  getCareEligibility,
  listTransferablePlans,
  sendCarePlans,
  createCareRequest,
  getCareRequestByCode,
  approveCareRequest,
  rejectCareRequest,
  revokeCareRequest
}
