const { getBaseUrl, getBaseUrlCandidates, setBaseUrl, DEVTOOLS_BASE_URL } = require('./config')

function toLogin() {
  getApp().redirectToLogin()
}

function hostOf(url) {
  return url.replace(/^https?:\/\//, '').replace(/\/api\/v1\/?$/, '')
}

/**
 * 微信的域名校验失败也走 fail 回调，和真正连不上很容易混。
 * 分开提示，用户才知道该去打开调试，而不是去改 IP / 关防火墙。
 */
function isDomainBlocked(err) {
  const msg = String((err && (err.errMsg || err.message)) || '')
  return /url not in domain list|not in domain/i.test(msg)
}

let domainModalShown = false

function showOffline(host, err) {
  const detail = String((err && (err.errMsg || err.message)) || '')
  // 真机看不到控制台，但开发者工具能拿到完整 errMsg，便于区分超时 / 拒绝 / 域名拦截
  console.warn('[request] ' + host + ' ' + detail)

  if (isDomainBlocked(err)) {
    // toast 只闪 3 秒，手机端根本来不及看；域名拦截是必须手动操作的，
    // 直接弹窗把步骤说清楚，避免用户反复改 IP / 关防火墙。
    if (!domainModalShown) {
      domainModalShown = true
      wx.showModal({
        title: '手机未允许访问本地接口',
        content: '请点右上角「…」→「开发调试」→「打开调试」，再重新进入小程序。开发版/体验版只有打开调试后，才允许访问 http:// 局域网地址。',
        showCancel: false,
        confirmText: '知道了'
      })
    }
    return
  }

  wx.showToast({ title: '连不上后端 ' + host, icon: 'none', duration: 3000 })
}

/** 当前地址在候选表中的下一项；没有则返回 null */
function nextBaseUrl(current) {
  const list = getBaseUrlCandidates()
  const index = list.indexOf(current)
  return index >= 0 ? (list[index + 1] || null) : (list[0] || null)
}

/** 连通后记住可用地址；127.0.0.1 只对模拟器有意义，不写进 Storage */
function rememberBaseUrl(baseUrl) {
  if (!baseUrl) return
  if (baseUrl === DEVTOOLS_BASE_URL) {
    // 模拟器最后才回退到 127；把它写进 Storage 会让真机下次也从 127 开始。
    wx.removeStorageSync('baseUrl')
    return
  }
  setBaseUrl(baseUrl)
}

/**
 * 请求失败时按候选表继续试下一个地址：
 * 上次成功/手工地址 → 配置的局域网候选 → 模拟器 127.0.0.1。
 * 全部失败才提示，并清掉失效的保存地址，避免下次又从坏地址开始等超时。
 */
function retryOrReject(fire, current, reject, err, silent) {
  const next = nextBaseUrl(current)
  if (next) {
    fire(next)
    return
  }
  wx.removeStorageSync('baseUrl')
  if (!silent) showOffline(hostOf(current), err)
  reject(err)
}

/**
 * 统一请求入口。
 * 后端返回体直接是业务数据（登录是 TokenResponse，列表是数组），没有 code/data 包装。
 */
function request(options) {
  const { url, method = 'GET', data, auth = true, silent = false, timeout = 15000, expectedStatus,
    keepPageOnUnauthorized = false, retryNetwork = true, responseType } = options
  const session = auth ? (keepPageOnUnauthorized ? getApp().getSession() : getApp().requireSession()) : null
  if (auth && !session) return Promise.reject(Object.assign(new Error('登录已过期'), { code: 'UNAUTHORIZED' }))

  return new Promise((resolve, reject) => {
    const fire = (baseUrl) => {
      wx.request({
        url: baseUrl + url,
        method,
        data,
        timeout,
        ...(responseType ? { responseType } : {}),
        header: {
          'Content-Type': 'application/json',
          ...(session ? { Authorization: 'Bearer ' + session.token } : {})
        },
        success(res) {
          if (session && getApp().getSession && session !== getApp().getSession()) {
            return reject(Object.assign(new Error('登录会话已切换'), { code: 'SESSION_CHANGED' }))
          }
          rememberBaseUrl(baseUrl)
          const status = res.statusCode
          if (status >= 200 && status < 300) {
            if (expectedStatus != null && status !== expectedStatus) {
              reject(new Error('服务器返回了异常状态'))
              return
            }
            resolve(res.data)
            return
          }
          const body = res.data || {}
          if (status === 401 && auth) {
            if (!keepPageOnUnauthorized) {
              toLogin()
              reject(new Error('登录已过期'))
              return
            }
            if (body.code === 'UNAUTHORIZED') getApp().clearSession()
          }
          const message = body.message || body.error || '请求失败（' + status + '）'
          if (!silent) {
            wx.showToast({ title: message, icon: 'none', duration: 2200 })
          }
          // 带上状态码，让页面能区分「资源不存在/无权访问」与「网络或服务端故障」；
          // 只影响需要差异化空态的调用方，原有 catch 不读这个字段的代码行为不变。
          const error = new Error(message)
          error.status = status
          error.code = body.code
          reject(error)
        },
        fail(err) {
          if (session && getApp().getSession && session !== getApp().getSession()) {
            return reject(Object.assign(new Error('登录会话已切换'), { code: 'SESSION_CHANGED' }))
          }
          if (retryNetwork) retryOrReject(fire, baseUrl, reject, err, silent)
          else reject(err)
        }
      })
    }
    fire(getBaseUrl())
  })
}

/**
 * 文件上传入口（图片、录音）。
 *
 * wx.uploadFile 与 wx.request 的返回形状不同：data 永远是字符串，
 * 必须自己 JSON.parse；后端出错时可能返回空体或 HTML（代理层），
 * 所以解析失败不能直接抛 SyntaxError，要退回状态码提示。
 */
function upload(options) {
  const { url, filePath, name = 'file', formData, auth = true, timeout = 60000 } = options
  const session = auth ? getApp().requireSession() : null
  if (auth && !session) return Promise.reject(new Error('请先登录'))

  return new Promise((resolve, reject) => {
    const fire = (baseUrl) => {
      wx.uploadFile({
        url: baseUrl + url,
        filePath,
        name,
        formData,
        timeout,
        header: {
          ...(session ? { Authorization: 'Bearer ' + session.token } : {})
        },
        success(res) {
          if (session && getApp().getSession && session !== getApp().getSession()) {
            return reject(Object.assign(new Error('登录会话已切换'), { code: 'SESSION_CHANGED' }))
          }
          rememberBaseUrl(baseUrl)
          const status = res.statusCode
          let body = res.data
          if (typeof body === 'string') {
            try {
              body = JSON.parse(body)
            } catch (e) {
              body = null
            }
          }
          if (status >= 200 && status < 300) {
            resolve(body || {})
            return
          }
          if (status === 401 && auth) {
            toLogin()
            reject(new Error('登录已过期'))
            return
          }
          const message = (body && (body.message || body.error)) || '上传失败（' + status + '）'
          wx.showToast({ title: message, icon: 'none', duration: 2400 })
          reject(new Error(message))
        },
        fail(err) {
          if (session && getApp().getSession && session !== getApp().getSession()) {
            return reject(Object.assign(new Error('登录会话已切换'), { code: 'SESSION_CHANGED' }))
          }
          retryOrReject(fire, baseUrl, reject, err, false)
        }
      })
    }
    fire(getBaseUrl())
  })
}

/**
 * 二进制下载入口（CSV 报告等）。
 * 与 request 的区别：responseType 固定为 arraybuffer，成功时直接把原始 ArrayBuffer
 * 交给调用方写文件，不做 JSON.parse；后端错误体同样是二进制，无法可靠解析，
 * 因此沿用现有请求的错误提示风格（toast + reject），用状态码兜底。
 */
function download(options) {
  const { url, method = 'GET', data, auth = true, silent = false, timeout = 30000 } = options
  const session = auth ? getApp().requireSession() : null
  if (auth && !session) return Promise.reject(new Error('请先登录'))

  return new Promise((resolve, reject) => {
    const fire = (baseUrl) => {
      wx.request({
        url: baseUrl + url,
        method,
        data,
        timeout,
        responseType: 'arraybuffer',
        header: {
          ...(session ? { Authorization: 'Bearer ' + session.token } : {})
        },
        success(res) {
          if (session && getApp().getSession && session !== getApp().getSession()) {
            return reject(Object.assign(new Error('登录会话已切换'), { code: 'SESSION_CHANGED' }))
          }
          rememberBaseUrl(baseUrl)
          const status = res.statusCode
          if (status >= 200 && status < 300) {
            resolve(res.data) // 原始 ArrayBuffer，不 JSON.parse
            return
          }
          if (status === 401 && auth) {
            toLogin()
            reject(new Error('登录已过期'))
            return
          }
          const message = '下载失败（' + status + '）'
          if (!silent) {
            wx.showToast({ title: message, icon: 'none', duration: 2200 })
          }
          reject(new Error(message))
        },
        fail(err) {
          if (session && getApp().getSession && session !== getApp().getSession()) {
            return reject(Object.assign(new Error('登录会话已切换'), { code: 'SESSION_CHANGED' }))
          }
          retryOrReject(fire, baseUrl, reject, err, silent)
        }
      })
    }
    fire(getBaseUrl())
  })
}

module.exports = { request, upload, download, toLogin }
