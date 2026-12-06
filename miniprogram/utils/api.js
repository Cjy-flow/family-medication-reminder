const { request, upload } = require('./request')

/* ---------- 账号 ---------- */
const login = (data) => request({ url: '/auth/login', method: 'POST', data, auth: false })
const register = (data) => request({ url: '/auth/register', method: 'POST', data, auth: false })
const getMe = () => request({ url: '/me' })
const changePassword = (data) => request({ url: '/me/password', method: 'POST', data })
const switchProfile = (profileId) =>
  request({ url: '/me/current-profile', method: 'POST', data: { profileId } })

/* ---------- 档案 ---------- */
const listProfiles = () => request({ url: '/medication-profiles' })
const createProfile = (data) => request({ url: '/medication-profiles', method: 'POST', data })
/** 只提交服务端 editableFields 里列出的字段；未提交的字段后端视为"本次不改" */
const updateProfile = (id, data) =>
  request({ url: '/medication-profiles/' + encodeURIComponent(id), method: 'PUT', data })

/* ---------- 药品目录 ---------- */
const listMedicines = (keyword) =>
  request({ url: '/medicines' + (keyword ? '?keyword=' + encodeURIComponent(keyword) : '') })
/** 扫包装条码查目录：未收录时后端返回 found=false，前端转手动录入而不是报错 */
const lookupBarcode = (code) =>
  request({ url: '/medicines/barcode/' + encodeURIComponent(code) })
/** 当前档案在服药品的相互作用与过敏冲突核对 */
const checkInteractions = () => request({ url: '/medicines/interactions' })

/* ---------- 统计与预警 ---------- */
const getStatistics = (params) => request({ url: '/statistics', data: params || {} })
const getExpiring = () => request({ url: '/statistics/expiring?days=30' })

/* ---------- 提醒 ---------- */
const listReminders = (status) =>
  request({ url: '/reminders' + (status ? '?status=' + status : '') })
const createOtcReminder = (data) => request({ url: '/reminders/otc', method: 'POST', data })
const reminderAction = (id, action, extra) =>
  request({
    url: '/reminders/' + id + '/actions',
    method: 'POST',
    data: Object.assign({ action }, extra || {})
  })

/* ---------- 服药记录 ---------- */
const listRecords = (profileId) =>
  request({ url: '/medication-records' + (profileId ? '?profileId=' + profileId : '') })

/* ---------- 服药日历 ---------- */
/** month 为 YYYY-MM；missedMinutes 为本机漏服判定偏好，缺省由服务端按 60 分钟处理 */
const getCalendar = (params) => request({ url: '/reminders/calendar', data: params || {} })

/* ---------- 提醒渠道（日历 / 语音 / 短信） ---------- */
const getChannels = () => request({ url: '/reminder-channels' })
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
const pausePlan = (planId) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/pause', method: 'POST' })
/** 恢复暂停的计划：按原时间规则重排；暂停期间错过的剂次记为跳过（不算漏服） */
const resumePlan = (planId) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/resume', method: 'POST' })
/** 开启保存时未启用提醒的计划：按计划规则排期，已过去的时刻记为跳过 */
const enablePlan = (planId) =>
  request({ url: '/reminders/plans/' + encodeURIComponent(planId) + '/enable', method: 'POST' })

/* ---------- 用药计划列表 ---------- */
/** profileId 必填；status 取 PLANS / ACTIVE / DISABLED / PAUSED / ENDED / STOPPED / DELETED */
const listPlanHistory = (params) =>
  request({ url: '/reminders/plan-history', data: params || {} })
const getPlanHistory = (id) =>
  request({ url: '/reminders/plan-history/' + encodeURIComponent(id) })

/* ---------- 用药计划码 ---------- */
const previewPlanCode = (code) =>
  request({ url: '/plan-invitations/' + encodeURIComponent(code) })
const acceptPlanCode = (code, data) =>
  request({ url: '/plan-invitations/' + encodeURIComponent(code) + '/accept', method: 'POST', data })

/* ---------- 智能问答 ---------- */
const askAi = (data) => request({ url: '/ai/ask', method: 'POST', data, timeout: 40000 })
const listAiConversations = () => request({ url: '/ai/conversations' })
const getAiConversation = (id) => request({ url: '/ai/conversations/' + encodeURIComponent(id) })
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
const createFamilyInvitation = (data) =>
  request({ url: '/family/invitations', method: 'POST', data })
const claimFamilyInvitation = (code) =>
  request({ url: '/family/invitations/claim', method: 'POST', data: { code } })
const respondFamilyInvitation = (id, decision) =>
  request({ url: '/family/invitations/' + id + '/accept', method: 'POST', data: { decision } })
const revokeFamilyRelation = (id) =>
  request({ url: '/family/relations/' + id, method: 'DELETE' })

module.exports = {
  login,
  register,
  getMe,
  changePassword,
  switchProfile,
  listProfiles,
  createProfile,
  updateProfile,
  listMedicines,
  lookupBarcode,
  checkInteractions,
  getStatistics,
  getExpiring,
  listReminders,
  createOtcReminder,
  reminderAction,
  listRecords,
  getCalendar,
  getChannels,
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
  listPlanHistory,
  getPlanHistory,
  previewPlanCode,
  acceptPlanCode,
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
  listPlanDrafts,
  getPlanDraft,
  discardPlanDraft,
  pausePlan,
  resumePlan,
  listFamilyRelations,
  createFamilyInvitation,
  claimFamilyInvitation,
  respondFamilyInvitation,
  revokeFamilyRelation
}
