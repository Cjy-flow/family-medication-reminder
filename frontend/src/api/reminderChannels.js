import { request } from './request'
export const getChannels = () => request({ url: '/reminder-channels' })
export const getDeliveryHistory = () => request({ url: '/reminder-channels/deliveries' })
export const requestPhoneCode = (phone) => request({ url: '/reminder-channels/phone-code', method: 'post', data: { phone } })
export const verifyPhone = (code) => request({ url: '/reminder-channels/verify-phone', method: 'post', data: { code } })
export const setSmsChannel = (enabled) => request({ url: '/reminder-channels/sms', method: 'put', data: { enabled } })
export const exportCalendar = (profileId) => request({ url: '/reminder-channels/calendar', params: { profileId }, responseType: 'blob' })
