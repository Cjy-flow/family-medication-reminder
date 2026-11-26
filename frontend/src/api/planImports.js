import { request } from './request'

export const extractPlan = (data) => request({ url: '/plan-imports/extract', method: 'post', data, timeout: 100000 })
export const createManualDraft = (data) => request({ url: '/plan-imports/manual', method: 'post', data })
export const confirmPlanDraft = (id, data) => request({ url: `/plan-imports/${id}/confirm`, method: 'post', data, timeout: 60000 })
export const previewPlanInvitation = (code) => request({ url: `/plan-invitations/${encodeURIComponent(code)}` })
export const acceptPlanInvitation = (code, data) => request({ url: `/plan-invitations/${encodeURIComponent(code)}/accept`, method: 'post', data, timeout: 60000 })
export const getPlanOrigin = (id) => request({ url: `/plans/${id}/origin` })
export const getSourceImage = (id) => request({ url: `/plan-sources/${id}/image`, responseType: 'blob' })

export const listPlanCodes = () => request({ url: '/plan-codes' })
