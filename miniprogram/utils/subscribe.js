/**
 * 微信订阅消息额度补充。
 *
 * 微信一次性订阅：用户每同意一次，只换来「一条」可推送额度（由服务端 subscribe_credits 记账）。
 * 如果只在「提醒方式」页手动点订阅，多计划用户两三天就会耗尽额度，微信渠道随之静默失效。
 * 因此这里提供两件事：
 *   1. topUpIfLow(settings)：在用户主动点击（确认服药 / 补记）的同一调用栈里顺带拉起一次订阅授权，
 *      仅在已配置模板且剩余额度不高于 LOW_CREDITS 时才打扰用户；
 *   2. requestOnce(settings)：供「续订」按钮使用，逻辑与提醒方式页一致。
 * 任何失败都不抛异常，不阻断主流程（服药记录本身照常提交）。
 */
const api = require('./api')

/** 剩余额度不超过该值时提示并在打卡后补一次授权（约等于 1–2 天用量） */
const LOW_CREDITS = 3

function supported() {
  return typeof wx.requestSubscribeMessage === 'function' && typeof wx.login === 'function'
}

function templateOf(settings) {
  return (settings && settings.wechatTemplate) || ''
}

function creditsOf(settings) {
  const n = Number((settings && settings.wechatCredits) || 0)
  return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0
}

/** 是否需要提示：服务端已配置模板，且剩余额度不高于阈值 */
function needsTopUp(settings) {
  return !!templateOf(settings) && creditsOf(settings) <= LOW_CREDITS
}

/**
 * 拉起一次订阅授权并向后端登记一次额度。
 * 注意：wx.requestSubscribeMessage 必须在用户点击事件的同步调用栈里发起，
 * 所以本函数要在点击回调中直接调用，不要等网络请求回来再调。永不 reject。
 */
function requestOnce(settings) {
  const template = templateOf(settings)
  if (!template || !supported()) return Promise.resolve({ accepted: false, reason: 'unsupported' })
  return new Promise((resolve) => {
    wx.requestSubscribeMessage({
      tmplIds: [template],
      success: (choice) => resolve({ accepted: !!(choice && choice[template] === 'accept') }),
      fail: () => resolve({ accepted: false, reason: 'refused' })
    })
  }).then((result) => {
    if (!result.accepted) return result
    return new Promise((resolve) => {
      wx.login({ success: resolve, fail: () => resolve(null) })
    }).then((login) => {
      if (!login || !login.code) return { accepted: false, reason: 'login' }
      // 仅换取当前微信的订阅身份，不改变登录会话；后端失败也不影响已完成的服药登记。
      return api.subscribeReminder(login.code, template)
        .then(() => ({ accepted: true }), () => ({ accepted: false, reason: 'register' }))
    })
  })
}

/** 打卡确认时静默补额度：额度充足、未配置模板或环境不支持时直接返回，不打扰用户。 */
function topUpIfLow(settings) {
  if (!needsTopUp(settings) || !supported()) return Promise.resolve({ accepted: false, skipped: true })
  return requestOnce(settings)
}

module.exports = { LOW_CREDITS, supported, templateOf, creditsOf, needsTopUp, requestOnce, topUpIfLow }