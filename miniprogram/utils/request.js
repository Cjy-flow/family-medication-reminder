const { getBaseUrl } = require('./config')

function toLogin() {
  wx.removeStorageSync('token')
  wx.removeStorageSync('user')
  const pages = getCurrentPages()
  const current = pages.length ? pages[pages.length - 1].route : ''
  if (current === 'pages/login/login') return
  wx.reLaunch({ url: '/pages/login/login' })
}

/**
 * 统一请求入口。
 * 后端返回体直接是业务数据（登录是 TokenResponse，列表是数组），没有 code/data 包装。
 */
function request(options) {
  const { url, method = 'GET', data, auth = true, silent = false, timeout = 15000 } = options
  const token = wx.getStorageSync('token')

  return new Promise((resolve, reject) => {
    wx.request({
      url: getBaseUrl() + url,
      method,
      data,
      timeout,
      header: {
        'Content-Type': 'application/json',
        ...(auth && token ? { Authorization: 'Bearer ' + token } : {})
      },
      success(res) {
        const status = res.statusCode
        if (status >= 200 && status < 300) {
          resolve(res.data)
          return
        }
        if (status === 401 && auth) {
          toLogin()
          reject(new Error('登录已过期'))
          return
        }
        const body = res.data || {}
        const message = body.message || body.error || '请求失败（' + status + '）'
        if (!silent) {
          wx.showToast({ title: message, icon: 'none', duration: 2200 })
        }
        reject(new Error(message))
      },
      fail(err) {
        if (!silent) {
          const host = getBaseUrl().replace(/^https?:\/\//, '').replace(/\/api\/v1\/?$/, '')
          wx.showToast({ title: '连不上后端 ' + host, icon: 'none', duration: 3000 })
        }
        reject(err)
      }
    })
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
  const token = wx.getStorageSync('token')

  return new Promise((resolve, reject) => {
    wx.uploadFile({
      url: getBaseUrl() + url,
      filePath,
      name,
      formData,
      timeout,
      header: {
        ...(auth && token ? { Authorization: 'Bearer ' + token } : {})
      },
      success(res) {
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
        const host = getBaseUrl().replace(/^https?:\/\//, '').replace(/\/api\/v1\/?$/, '')
        wx.showToast({ title: '连不上后端 ' + host, icon: 'none', duration: 3000 })
        reject(err)
      }
    })
  })
}

module.exports = { request, upload, toLogin }
