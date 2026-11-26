import { request } from './request'
import { demoGetMedicine, demoListMedicines } from '../mock/services'

export const listMedicines = (params = {}) =>
  request({ url: '/medicines', method: 'get', params }, () => demoListMedicines(params), 'medicines.list')

export const getMedicine = (id) =>
  request({ url: `/medicines/${id}`, method: 'get' }, () => demoGetMedicine(id), 'medicines.detail')
