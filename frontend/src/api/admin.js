import { request } from './request'
import {
  demoAlarmAction,
  demoListAlarms,
  demoListAuditLogs,
  demoDismissResetRequest,
  demoListUsers,
  demoResetUserPassword
} from '../mock/services'
import {
  demoCreateAdminAnnouncement,
  demoCreateAdminMedicine,
  demoDeleteAdminAiConversation,
  demoGetAdminAiMessages,
  demoGetAdminAnnouncement,
  demoListAdminAiConversations,
  demoListAdminAnnouncements,
  demoListAdminCategories,
  demoListAdminInteractions,
  demoListAdminMedicines,
  demoOfflineAdminAnnouncement,
  demoReviewAdminAiConversation,
  demoSaveAdminCategory,
  demoSaveAdminInteraction,
  demoSetAdminInteractionStatus,
  demoSetAdminMedicineStatus,
  demoUpdateAdminAnnouncement,
  demoUpdateAdminMedicine
} from '../mock/dataset'

export const listAlarms = (params = {}) =>
  request({ url: '/admin/alarms', method: 'get', params }, () => demoListAlarms(params), 'admin.alarms')

export const submitAlarmAction = (id, data) =>
  request({ url: `/admin/alarms/${id}/actions`, method: 'post', data }, () => demoAlarmAction(id, data), 'admin.alarm-action')

/* 用户清单：管理员用它核对身份，也是"重置密码"的唯一入口 */
export const listUsers = () =>
  request({ url: '/admin/users', method: 'get' }, () => demoListUsers(), 'admin.users')

export const createTestUser = (data) =>
  request({ url: '/admin/users/test', method: 'post', data }, null, 'admin.test-user-create')

export const setTestUserPassword = (id, password) =>
  request({ url: `/admin/users/${id}/test-password`, method: 'post', data: { password } }, null, 'admin.test-password')

export const closeAdminUser = (id, confirmedUsername) =>
  request({ url: `/admin/users/${id}/close-account`, method: 'post', data: { confirmedUsername } }, null, 'admin.user-close')

/* 批量删除旧版注销留下的"已停用"账号；正常注销本身已经直接删库 */
export const purgeClosedUsers = () =>
  request({ url: '/admin/users/closed/purge', method: 'post' }, null, 'admin.users-purge-closed')

/* 忽略某人提交的重置申请（按账号，不按申请单号） */
export const dismissResetRequest = (id) =>
  request({ url: `/admin/users/${id}/reset-request/dismiss`, method: 'post' }, () => demoDismissResetRequest(id), 'admin.reset-request-dismiss')

/* 重置为固定初始密码（11112222）：响应里回显，方便管理端原样转告 */
export const resetUserPassword = (id) =>
  request({ url: `/admin/users/${id}/reset-password`, method: 'post' }, () => demoResetUserPassword(id), 'admin.user-reset-password')

export const listAuditLogs = (params = {}) =>
  request({ url: '/admin/audit-logs', method: 'get', params }, () => demoListAuditLogs(params), 'admin.audit-logs')

export const banAdminUser = (id, data) => request({ url:`/admin/users/${id}/ban`,method:'post',data },null,'admin.user-ban')
export const unbanAdminUser = (id, data) => request({ url:`/admin/users/${id}/unban`,method:'post',data },null,'admin.user-unban')

/* 药品资料：列表可按状态与关键字筛选；详情由列表按 id 定位（后端未提供单条 GET） */
// 说明书审核必须由服务端记录审核人和审计，不回退到本地模拟发布。
export const listLeaflets = (medicineId) =>
  request({ url: '/admin/medicines/' + medicineId + '/leaflets', method: 'get' })
export const createLeaflet = (medicineId, data) =>
  request({ url: '/admin/medicines/' + medicineId + '/leaflets', method: 'post', data })
export const updateLeaflet = (id, data) =>
  request({ url: '/admin/leaflets/' + id, method: 'put', data })
export const setLeafletStatus = (id, status) =>
  request({ url: '/admin/leaflets/' + id + '/status', method: 'post', data: { status } })

export const listAdminMedicines = (params = {}) =>
  request({ url: '/admin/medicines', method: 'get', params }, () => demoListAdminMedicines(params), 'admin.medicines.list')

export const createAdminMedicine = (data) =>
  request({ url: '/admin/medicines', method: 'post', data }, () => demoCreateAdminMedicine(data), 'admin.medicines.create')

export const updateAdminMedicine = (id, data) =>
  request({ url: `/admin/medicines/${id}`, method: 'put', data }, () => demoUpdateAdminMedicine(id, data), 'admin.medicines.update')

export const setAdminMedicineStatus = (id, status) =>
  request({ url: `/admin/medicines/${id}/status`, method: 'post', data: { status } }, () => demoSetAdminMedicineStatus(id, status), 'admin.medicines.status')

/* 药品分类：后端用同一个 POST 接口按 id 有无区分新建与更新 */
export const listAdminCategories = () =>
  request({ url: '/admin/medicine-categories', method: 'get' }, () => demoListAdminCategories(), 'admin.categories.list')

export const saveAdminCategory = (data) =>
  request({ url: '/admin/medicine-categories', method: 'post', data }, () => demoSaveAdminCategory(data), 'admin.categories.save')

/* 药物相互作用 */
export const listAdminInteractions = () =>
  request({ url: '/admin/medicine-interactions', method: 'get' }, () => demoListAdminInteractions(), 'admin.interactions.list')

export const createAdminInteraction = (data) =>
  request({ url: '/admin/medicine-interactions', method: 'post', data }, () => demoSaveAdminInteraction(data), 'admin.interactions.create')

export const updateAdminInteraction = (id, data) =>
  request({ url: `/admin/medicine-interactions/${id}`, method: 'put', data }, () => demoSaveAdminInteraction({ ...data, id }), 'admin.interactions.update')

export const setAdminInteractionStatus = (id, status) =>
  request({ url: `/admin/medicine-interactions/${id}/status`, method: 'post', data: { status } }, () => demoSetAdminInteractionStatus(id, status), 'admin.interactions.status')

/* 公告 */
export const listAdminAnnouncements = () =>
  request({ url: '/admin/announcements', method: 'get' }, () => demoListAdminAnnouncements(), 'admin.announcements.list')

export const createAdminAnnouncement = (data) =>
  request({ url: '/admin/announcements', method: 'post', data }, () => demoCreateAdminAnnouncement(data), 'admin.announcements.create')

export const getAdminAnnouncement = (id) =>
  request({ url: `/admin/announcements/${id}`, method: 'get' }, () => demoGetAdminAnnouncement(id), 'admin.announcements.detail')

export const updateAdminAnnouncement = (id, data) =>
  request({ url: `/admin/announcements/${id}`, method: 'put', data }, () => demoUpdateAdminAnnouncement(id, data), 'admin.announcements.update')

export const offlineAdminAnnouncement = (id) =>
  request({ url: `/admin/announcements/${id}/offline`, method: 'post' }, () => demoOfflineAdminAnnouncement(id), 'admin.announcements.offline')

/* 问答审核 */
export const listAdminAiConversations = (params = {}) =>
  request({ url: '/admin/ai-conversations', method: 'get', params }, () => demoListAdminAiConversations(params), 'admin.ai-conversations.list')

export const getAdminAiMessages = (id) =>
  request({ url: `/admin/ai-conversations/${id}/messages`, method: 'get' }, () => demoGetAdminAiMessages(id), 'admin.ai-conversations.messages')

export const reviewAdminAiConversation = (id, data) =>
  request({ url: `/admin/ai-conversations/${id}/review`, method: 'post', data }, () => demoReviewAdminAiConversation(id, data), 'admin.ai-conversations.review')

export const deleteAdminAiConversation = (id) =>
  request({ url: `/admin/ai-conversations/${id}`, method: 'delete' }, () => demoDeleteAdminAiConversation(id), 'admin.ai-conversations.delete')

/* 提醒投递台账（只读，含虚拟短信箱）：channel / status / keyword / page / pageSize */
export const listAdminDeliveries = (params = {}) =>
  request({ url: '/admin/deliveries', method: 'get', params }, null, 'admin.deliveries.list')
