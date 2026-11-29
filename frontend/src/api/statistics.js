import { request } from './request'
import { getToken } from '../utils/session'

/**
 * 用药统计与报告导出。
 *
 * 这些接口是本次按开题「统计与管理」补齐的，没有对应的演示数据实现：
 * 演示模式下路径不存在时会由 request 层给出空态，而不是伪造一份统计数字。
 * 统计数字必须与真实服药记录一致，编造演示值会直接误导用户。
 */
export const getStatistics = (params = {}) =>
  request({ url: '/statistics', method: 'get', params }, null, 'statistics.summary')

export const getExpiring = (params = {}) =>
  request({ url: '/statistics/expiring', method: 'get', params }, null, 'statistics.expiring')

const baseURL = import.meta.env.VITE_API_BASE_URL || '/api/v1'

/**
 * 导出 CSV 报告：后端返回带 UTF-8 BOM 的字节流，Excel 直接打开不乱码。
 *
 * 这里用 fetch 而不是 http 实例：axios 的响应拦截器会把响应解包成 response.data，
 * 那样就读不到 Content-Disposition 里的中文文件名了。
 */
export const exportStatisticsCsv = async (params = {}) => {
  const query = new URLSearchParams(
    Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
  ).toString()
  const response = await fetch(`${baseURL}/statistics/export${query ? `?${query}` : ''}`, {
    headers: { Authorization: `Bearer ${getToken()}` }
  })
  if (!response.ok) throw new Error(`导出失败（${response.status}）`)

  const disposition = response.headers.get('content-disposition') || ''
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition)
  const filename = encoded ? decodeURIComponent(encoded[1]) : '用药统计.csv'
  const blob = await response.blob()
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
}
