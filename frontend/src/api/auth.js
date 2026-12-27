import { request } from './request'
import { demoLogin, demoLogout, demoMe } from '../mock/services'

export const login = (data) => request({ url: '/auth/admin/login', method: 'post', data }, () => demoLogin(data), 'auth.login')

export const logout = () => request({ url: '/auth/logout', method: 'post' }, () => demoLogout(), 'auth.logout')

export const getCurrentUser = () => request({ url: '/me', method: 'get' }, () => demoMe(), 'auth.me')
