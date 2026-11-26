import { request } from './request'

/*
 * 站内消息。
 *
 * 这里刻意没有演示数据：消息是"别人对我做了什么"的结果，
 * 编一份虚构的审核通过记录会让用户以为自己真的通过了。
 * 后端没有这个接口时，调用方按空列表处理即可（见 stores/notifications.js）。
 */
export const listNotifications = () =>
  request({ url: '/notifications', method: 'get' }, null, 'notifications.list')

export const markNotificationRead = (id) =>
  request({ url: `/notifications/${id}/read`, method: 'post' }, null, 'notifications.read')

export const markAllNotificationsRead = () =>
  request({ url: '/notifications/read-all', method: 'post' }, null, 'notifications.read-all')
