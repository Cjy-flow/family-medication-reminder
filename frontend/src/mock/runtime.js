import { reactive } from 'vue'
import { showToast } from 'vant'

const forcedDemo = import.meta.env.VITE_DEMO_MODE === 'true'
const fallbackDisabled = import.meta.env.VITE_DEMO_FALLBACK === 'false'

/**
 * 演示数据运行状态。
 * active 表示当前展示的是虚构演示数据；
 * mode = 'offline' 表示后端完全不可达，'partial' 表示后端在线但部分接口尚未实现。
 */
export const demoRuntime = reactive({
  active: forcedDemo,
  offline: forcedDemo,
  mode: 'offline',
  reason: forcedDemo ? 'VITE_DEMO_MODE' : '',
  session: { user: null }
})

let informed = false

/**
 * "端点尚未实现"负缓存。
 *
 * 后端目前只实现了认证与受控问答，其余接口每次调用都会先收到一次 404 再降级到演示数据。
 * 结果是每做一次操作都要白等一个往返，控制台还会被红色 404 刷屏，
 * 让人误以为页面坏了——实际是设计内的降级路径。
 *
 * 这里按 demoKey（端点粒度标记，如 profiles.list / profiles.update）记住已确认未实现的接口，
 * 后续调用直接走演示数据，不再发请求。首条 404 仍会保留，便于排查。
 *
 * ⚠️ 后端补齐某个接口后，需要调用 resetEndpointCache() 才会重新走真实请求。
 */
const unavailableEndpoints = new Set()

export const isEndpointUnavailable = (demoKey) => Boolean(demoKey) && unavailableEndpoints.has(demoKey)

export function markEndpointUnavailable(demoKey) {
  if (demoKey) unavailableEndpoints.add(demoKey)
}

/** 清空负缓存，用于后端补齐接口后的重新探测 */
export function resetEndpointCache() {
  unavailableEndpoints.clear()
}

export const isDemoOnly = () => forcedDemo || demoRuntime.offline

/** 后端未启动（无响应）或接口尚未实现（404/405/501）时允许切换到演示数据 */
export function isFallbackable(error) {
  if (forcedDemo) return false
  if (fallbackDisabled) return false
  if (!error || !error.response) return true
  return [404, 405, 501].includes(error.response.status)
}

export function activateDemo(reason, { offline = false } = {}) {
  demoRuntime.active = true
  if (offline) demoRuntime.offline = true
  demoRuntime.mode = demoRuntime.offline ? 'offline' : 'partial'
  if (reason) demoRuntime.reason = reason
  if (!informed && !forcedDemo) {
    informed = true
    showToast({ message: demoMessage(), position: 'bottom' })
  }
}

/** 根据降级原因给出准确的提示文案，避免把"接口未实现"误报成"后端未连接" */
export const demoMessage = () =>
  demoRuntime.mode === 'offline'
    ? '未连接后端服务，已切换为虚构演示数据'
    : '部分接口尚未实现，已切换为虚构演示数据'
