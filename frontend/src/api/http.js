import axios from 'axios'
import { getToken } from '../utils/session'

const http = axios.create({
  /*
   * 默认走同源相对路径，由开发服务器转发到本机后端（见 vite.config.js 的 server.proxy）。
   *
   * 不写死 http://localhost:8080：那样只有浏览器和后端在同一台机器上才连得通，
   * 手机上打开页面时 localhost 指的是手机自己，接口全部失败、直接退回演示数据。
   * 走相对路径后，换成局域网地址访问也照样通，且不产生跨域请求。
   * 需要指向别的后端时用 VITE_API_BASE_URL 覆盖。
   */
  baseURL: import.meta.env.VITE_API_BASE_URL || '/api/v1',
  timeout: 10000
})

http.interceptors.request.use((config) => {
  const token = getToken()
  if (token) config.headers.Authorization = `Bearer ${token}`
  return config
})

// 统一在 api/request.js 中处理错误提示与降级，拦截器只解包数据。
const ensureCurrentSession = (config) => {
  const expected = getToken() ? `Bearer ${getToken()}` : undefined
  if (config?.headers?.Authorization !== expected) {
    throw new axios.CanceledError('账号已变化，已丢弃旧会话响应')
  }
}
http.interceptors.response.use(
  (response) => {
    ensureCurrentSession(response.config)
    return response.data
  },
  (error) => {
    ensureCurrentSession(error.config)
    const token = getToken()
    if (error.response?.status === 401 && token &&
        error.config?.headers?.Authorization === `Bearer ${token}` &&
        !error.config?.url?.startsWith('/auth/')) {
      window.dispatchEvent(new CustomEvent('session-expired'))
    }
    return Promise.reject(error)
  }
)

export default http
