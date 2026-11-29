import { request } from './request'
import { demoGetMedicine, demoListMedicines } from '../mock/services'

export const listMedicines = (params = {}) =>
  request({ url: '/medicines', method: 'get', params }, () => demoListMedicines(params), 'medicines.list')

export const getMedicine = (id) =>
  request({ url: `/medicines/${id}`, method: 'get' }, () => demoGetMedicine(id), 'medicines.detail')

/** 扫码辅助录入：按包装条码查目录，查不到返回 found=false，由前端转手动录入 */
export const lookupBarcode = (code) =>
  request({ url: `/medicines/barcode/${encodeURIComponent(code)}`, method: 'get' }, null, 'medicines.barcode')

/** 药品详情页：本地知识库里记录的相互作用（带来源与版本，必须一并展示） */
export const getMedicineInteractions = (id) =>
  request({ url: `/medicines/${id}/interactions`, method: 'get' }, null, 'medicines.interactions')

/** 按当前档案检查在服药品的两两相互作用与过敏史冲突 */
export const checkInteractions = (profileId) =>
  request({ url: '/medicines/interactions', method: 'get', params: profileId ? { profileId } : {} }, null, 'medicines.interaction-check')
