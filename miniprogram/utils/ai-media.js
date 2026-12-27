// 原生相机、相册和大图预览可能触发宿主页 hide/show。只标记发起操作的页面。
const pending = new WeakMap()
function current() {
  const pages = typeof getCurrentPages === 'function' ? getCurrentPages() : []
  return pages[pages.length - 1]
}
function launch(method, options) {
  const host = current()
  const token = {}
  if (host) pending.set(host, token)
  const finish = () => {
    if (host && pending.get(host) === token) pending.delete(host)
  }
  try {
    wx[method]({ ...options, complete() {
      // 兼容 complete 先于 onShow 以及预览大图先回调成功的情况。
      if (!token.hidden) setTimeout(finish, 500)
    } })
  } catch (error) {
    finish()
    if (options.fail) options.fail(error)
  }
}
function hide(host) {
  const token = pending.get(host)
  if (!token) return false
  token.hidden = true
  return true
}
function returning(host) {
  const token = pending.get(host)
  if (!token || !token.hidden) return false
  setTimeout(() => { if (pending.get(host) === token) pending.delete(host) }, 0)
  return true
}
function preview(src) {
  if (src) launch('previewImage', { current: src, urls: [src] })
}
module.exports = { current, launch, preview, hide, returning }
