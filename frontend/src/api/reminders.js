import { request } from './request'
import { missedWindowMinutes } from '../utils/preferences'
import {
  demoCancelPostpone,
  demoCreateOtcReminder,
  demoDeleteReminderPlan,
  demoListRecords,
  demoListReminders,
  demoReminderAction,
  demoReminderCalendar,
  demoUpdateReminderPlan,
  demoUpdateReminderPlanCycle,
  demoUpdateReminderPlanMedicine,
  demoUpdateReminderTask
} from '../mock/services'

export const listReminders = (params = {}) =>
  request({ url: '/reminders', method: 'get', params }, () => demoListReminders(params), 'reminders.list')

export const createOtcReminder = (data) =>
  request({ url: '/reminders/otc', method: 'post', data }, () => demoCreateOtcReminder(data), 'reminders.create-otc')

/** 修改提醒计划：只影响尚未确认的待服药任务，已记录的事实不动 */
export const updateReminderPlan = (planId, data) =>
  request({ url: `/reminders/plans/${planId}`, method: 'put', data }, () => demoUpdateReminderPlan(planId, data), 'reminders.plan-update')

/** 只调整当天这一条提醒：不改动计划内其他天的安排 */
export const updateReminderTask = (id, data) =>
  request({ url: `/reminders/${id}`, method: 'put', data }, () => demoUpdateReminderTask(id, data), 'reminders.task-update')

/**
 * 调整用药周期：周期长度（持续天数）与服药间隔（每 N 天一次）。
 * 延长 / 间隔变小会补出提醒，缩短 / 间隔变大只取消尚未确认的待服药任务。
 */
export const updateReminderPlanCycle = (planId, data) =>
  request(
    { url: `/reminders/plans/${planId}/cycle`, method: 'put', data },
    () => demoUpdateReminderPlanCycle(planId, data),
    'reminders.plan-cycle'
  )

/**
 * 提交服药动作。
 *
 * 「延后」额外附带本机的漏服判定时长：延后不能把这一剂药推出判定窗口，
 * 而判定时长是**用户偏好**（只存在本机），服务端无从得知。
 * 统一在这里附带，而不是让每个调用方自己记得传——
 * 漏传会让服务端的窗口校验静默失效，那正是最不容易被发现的那类 bug。
 */
export const submitReminderAction = (id, data = {}) => {
  const payload = data.action === 'POSTPONED' ? { ...data, missedMinutes: missedWindowMinutes() } : data
  return request(
    { url: `/reminders/${id}/actions`, method: 'post', data: payload },
    () => demoReminderAction(id, payload),
    'reminders.action'
  )
}

export const listMedicationRecords = (params = {}) =>
  request({ url: '/medication-records', method: 'get', params }, () => demoListRecords(params), 'records.list')

/**
 * 修改计划里的药品：用于"药选错了"这种录入错误。
 * 只能改成目录里已发布的 OTC 药品，历史服药记录保留原药名。
 */
export const updateReminderPlanMedicine = (planId, data) =>
  request(
    { url: `/reminders/plans/${planId}/medicine`, method: 'put', data },
    () => demoUpdateReminderPlanMedicine(planId, data),
    'reminders.plan-medicine'
  )

/**
 * 删除用药计划：作废计划内尚未确认的提醒。
 * 是软删除——服药记录与既成事实都保留，留痕进审计日志。
 */
export const deleteReminderPlan = (planId) =>
  request(
    { url: `/reminders/plans/${planId}`, method: 'delete' },
    () => demoDeleteReminderPlan(planId),
    'reminders.plan-delete'
  )

/**
 * 取消延后：把这一剂恢复到原定时间，作废延后产生的任务。
 *
 * 同样带上本机漏服判定时长：取消会让这一剂回到原定时间，
 * 若那个时间已经超出判定窗口，恢复出来的就是一剂过期欠账，应当拒绝。
 */
export const cancelReminderPostpone = (id) => {
  const missedMinutes = missedWindowMinutes()
  return request(
    { url: `/reminders/${id}/postpone/cancel`, method: 'post', data: { missedMinutes } },
    () => demoCancelPostpone(id, { missedMinutes }),
    'reminders.postpone-cancel'
  )
}

/**
 * 服药日历：按月返回逐日汇总与月度依从率，由服务端聚合而不是把明细全丢给前端算。
 *
 * 漏服判定时长只存在本机偏好里，服务端没有这份数据；统一在这里带上，
 * 否则过去日期上已过期未确认的剂次会一直按「待服药」统计。
 */
export const getReminderCalendar = (params = {}) => {
  const payload = { ...params, missedMinutes: missedWindowMinutes() }
  return request(
    { url: '/reminders/calendar', method: 'get', params: payload },
    () => demoReminderCalendar(payload),
    'reminders.calendar'
  )
}

export const listPlanHistory = params => request({ url:'/reminders/plan-history', params })
export const getPlanHistory = (id,params={}) => request({ url:`/reminders/plan-history/${encodeURIComponent(id)}`, params })
