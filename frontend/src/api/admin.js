import { request } from './request'
import {
  demoAlarmAction,
  demoListAlarms,
  demoListAuditLogs,
  demoDismissResetRequest,
  demoListUsers,
  demoResetUserPassword
} from '../mock/services'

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
