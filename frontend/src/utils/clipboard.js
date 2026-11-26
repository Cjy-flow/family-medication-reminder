/**
 * 复制文本到剪贴板。
 *
 * 两条路都留着，因为 navigator.clipboard 只在"安全上下文"里存在：
 * https 与 localhost 有，而局域网 IP（http://192.168.x.x）没有——
 * 本项目提供 dev:lan，家属拿手机扫局域网地址访问是常规用法，
 * 那种场景下只有 execCommand 这条老路能用得上。
 *
 * @param {string} text 要复制的文本
 * @returns {Promise<boolean>} 是否复制成功；调用方据此决定提示语，不要静默失败
 */
export async function copyText(text) {
  const value = text == null ? '' : String(text)
  if (!value) return false

  if (navigator.clipboard && window.isSecureContext) {
    try {
      await navigator.clipboard.writeText(value)
      return true
    } catch (error) {
      // 用户拒绝授权、或非用户手势触发：落到下面的兜底再试一次，
      // 而不是把"复制失败"直接甩给用户
    }
  }
  return legacyCopy(value)
}

/** 兜底：临时插一个透明 textarea，选中后交给 execCommand */
function legacyCopy(value) {
  const area = document.createElement('textarea')
  area.value = value
  area.setAttribute('readonly', 'readonly')
  // 不能用 display:none 或移出视口——那样选不中，iOS Safari 会直接失败
  area.style.position = 'fixed'
  area.style.top = '0'
  area.style.left = '0'
  area.style.opacity = '0'
  area.style.pointerEvents = 'none'
  document.body.appendChild(area)
  try {
    area.select()
    // iOS 上 select() 不一定选中全部内容，补一次 range
    area.setSelectionRange(0, value.length)
    return document.execCommand('copy')
  } catch (error) {
    return false
  } finally {
    document.body.removeChild(area)
  }
}
