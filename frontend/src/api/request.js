import { showToast } from 'vant'
import http from './http'
import { getToken } from '../utils/session'

import { demoAccounts } from '../mock/dataset'
import {
  activateDemo,
  demoRuntime,
  isDemoOnly,
  isEndpointUnavailable,
  isFallbackable,
  markEndpointUnavailable
} from '../mock/runtime'

/** 只有明确的演示令牌及对应演示账号可以读取虚构数据，真实 JWT 不做演示降级。 */
export const isDemoAccountSession = () =>
  getToken() === `demo-token-${demoRuntime.session.user?.id}` &&
  demoAccounts.some((account) => account.id === demoRuntime.session.user?.id)

/**
 * 统一请求入口。
 * @param {object} config axios 请求配置
 * @param {Function} demo 后端不可用时的演示数据实现（返回虚构数据或抛出 Error）
 * @param {string} demoKey 降级原因标记，既是排查线索，也是"该端点是否已实现"的缓存键
 */
export async function request(config, demo, demoKey = '') {
  const allowDemo = typeof demo === 'function' && isDemoAccountSession()

  // 已确认未实现的端点（或后端整体不可达）直接走演示数据，不再打一次必然失败的请求
  if (allowDemo && (isDemoOnly() || isEndpointUnavailable(demoKey))) {
    activateDemo(demoKey)
    return runDemo(demo)
  }
  try {
    return await http.request(config)
  } catch (error) {
    if (error.code === 'ERR_CANCELED') throw error
    if (allowDemo && isFallbackable(error)) {
      // 有响应说明请求确实到达了后端，404/405/501 代表该端点尚未实现，属于稳定事实，记入负缓存。
      // 没有响应（后端不可达）是临时状态，不写入缓存，以免后端恢复后仍被跳过。
      if (error.response) markEndpointUnavailable(demoKey)
      activateDemo(demoKey, { offline: !error.response })
      return runDemo(demo)
    }
    notify(error, config)
    throw error
  }
}

function runDemo(demo) {
  if (typeof demo !== 'function') throw new Error('演示数据暂不可用')
  try {
    return demo()
  } catch (error) {
    showToast({ message: error?.message || '演示数据暂不可用', position: 'bottom' })
    throw error
  }
}

let lastNotice = { message: '', at: 0 }

function notify(error, config = {}) {
  const status = error?.response?.status


  /*
   * 区分"没实现"和"连不上"。
   *
   * 404/405/501 说明请求确实到达了后端，只是这个功能还没写；把它们统一报成
   * "网络连接失败"，会让人去查网络、查防火墙、重启服务，而真正该做的是补接口——
   * 排查方向被一句错误的提示带偏，代价远大于多写这一行判断。
   */
  const notImplemented = [404, 405, 501].includes(status)
  const method = String(config.method || 'get').toLowerCase()

  /*
   * 未实现的接口 + 被动读取（GET）＝ 不弹提示，只留控制台痕迹。
   *
   * 这是本次修复的核心：页面渲染时顺带发出的读取请求，用户什么都没做，
   * 却因为某个模块还没实现而看到一句"请求的接口不存在"——那是在向用户报告开发进度，
   * 不是在报告他操作失败，而且他对这句话没有任何可执行的动作。
   * 页面本身会如实呈现空态，诚实性一点没少；开发者看控制台仍能立刻发现。
   *
   * 反过来，写操作（POST/PUT/DELETE）一律提示：那是用户按下去的动作真的没生效，
   * 静默会让他以为保存成功了——比多弹一次提示严重得多。
   */
  if (notImplemented && method === 'get') {
    console.warn(`[request] 接口尚未在服务端实现：${method.toUpperCase()} ${config.url}（页面已按空数据呈现）`)
    return
  }

  const message = error?.response?.data?.message
    || (notImplemented ? '该功能尚未在服务端实现' : '网络连接失败，请稍后再试')

  /*
   * 同一条提示短时间内只弹一次。
   *
   * 首页、角标、列表会并发请求多个接口，一个功能没实现就会同时冒出三四条一模一样的话，
   * 看着像"到处都坏了"，而实际只是一件事没做。提示内容不变，只是不重复打扰。
   */
  const now = Date.now()
  if (message === lastNotice.message && now - lastNotice.at < 3000) return
  lastNotice = { message, at: now }
  showToast({ message, position: 'bottom' })
}
