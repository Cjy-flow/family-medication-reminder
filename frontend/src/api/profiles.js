import { request } from './request'
import { demoCreateProfile, demoListProfiles, demoUpdateProfile } from '../mock/services'

export const listMedicationProfiles = () =>
  request({ url: '/medication-profiles', method: 'get' }, () => demoListProfiles(), 'profiles.list')

export const createMedicationProfile = (data) =>
  request({ url: '/medication-profiles', method: 'post', data }, () => demoCreateProfile(data), 'profiles.create')

export const updateMedicationProfile = (id, data) =>
  request({ url: `/medication-profiles/${id}`, method: 'put', data }, () => demoUpdateProfile(id, data), 'profiles.update')
