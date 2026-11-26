import { request } from './request'
import {

  demoHealth,
  demoLogin,
  demoLogout,
  demoMe,
  demoRegister,
  demoSwitchProfile,
  demoUpdateAccount,
  demoUploadAvatar
} from '../mock/services'

export const login = (data) => request({ url: '/auth/login', method: 'post', data }, () => demoLogin(data), 'auth.login')

export const register = (data) => request({ url: '/auth/register', method: 'post', data }, () => demoRegister(data), 'auth.register')

export const logout = () => request({ url: '/auth/logout', method: 'post' }, () => demoLogout(), 'auth.logout')

export const getCurrentUser = () => request({ url: '/me', method: 'get' }, () => demoMe(), 'auth.me')

export const switchCurrentProfile = (data) =>
  request({ url: '/me/current-profile', method: 'post', data }, () => demoSwitchProfile(data), 'auth.switch-profile')

/* 资料更新用 PUT：后端的 CORS 白名单里没有 PATCH，语义上这里提交的也是整份资料 */
export const updateProfile = (data) =>
  request({ url: '/me/profile', method: 'put', data }, () => demoUpdateAccount(data), 'auth.update-profile')

/**
 * 上传头像图片。
 *
 * formData 是 multipart 请求体，dataUrl 是同一次选择的本地预览地址——
 * 后端不可用时演示数据只能拿到浏览器里那一份（见 demoUploadAvatar），
 * 两者一起传进来，是为了让降级路径也不必重新读一次文件。
 */
export const uploadAvatar = (formData, dataUrl) =>
  request({ url: '/me/avatar', method: 'post', data: formData }, () => demoUploadAvatar({ avatar: dataUrl }), 'auth.upload-avatar')

// 预置头像沿用已发布的资料接口，兼容尚未提供 PUT /me/avatar 的运行中后端。
// 资料字段必须取已保存的账号状态，不能把页面上未保存的编辑一起提交。
export const updateAvatarPreset = (avatar, profile) =>
  request({ url: '/me/profile', method: 'put', data: {
    displayName: profile.displayName,
    username: profile.username,
    gender: profile.gender || 'UNSPECIFIED',
    avatar: avatar || ''
  } }, null, 'auth.avatar-preset')

/**
 * 忘记密码：匿名提交一条重置申请。
 *
 * 第二个参数传 null（不做演示降级）：演示数据只对"已登录的演示账号"生效，
 * 而这个请求恰恰发生在没人登录的时候。后端有没有这个接口是事实问题，
 * 用一份虚构的"申请成功"盖过去，只会让人等一个永远不会来的处理。
 */
export const requestPasswordReset = (data) =>
  request({ url: '/auth/password-reset-requests', method: 'post', data }, null, 'auth.password-reset-request')

/* 改密成功返回 204，没有响应体 */
export const changePassword = (data) =>
  request({ url: '/me/password', method: 'post', data }, null, 'auth.change-password')

export const closeAccount = (data) =>
  request({ url: '/me/close-account', method: 'post', data }, null, 'auth.close-account')

export const getHealth = () => request({ url: '/health', method: 'get' }, () => demoHealth(), 'health')
