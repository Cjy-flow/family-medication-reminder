/**
 * 全局关闭浏览器的"已输入过的内容"悬浮框（表单历史 / 自动填充建议）。
 *
 * 为什么做成全局能力而不是逐页加 autocomplete="off"：
 * 1. 页面有几十个输入框，靠人记得加，迟早会漏——漏的那个就会像执业证号一样，
 *    在点开时弹出一列与本系统无关的历史值（药名、时间、别人的姓名）；
 * 2. 表单大量出现在弹窗、抽屉、动态创建的行里，写在模板上的属性管不到后来插入的节点。
 *
 * 例外只有登录凭证：用户名与密码显式写了 username / current-password / new-password。
 * 这三个值是浏览器"账号密码"能力的入口，关掉会让密码管理器失效；
 * 它们登录取值，不属于"把上一个用户输过的内容翻出来"。
 * 其余一律 off，包括昵称、真实姓名、科室、职称、证号、搜索、聊天输入。
 */

/** 允许浏览器记忆的语义：登录用户名与密码 */
const ALLOWED_AUTOCOMPLETE = new Set(['username', 'current-password', 'new-password', 'one-time-code'])

/** 只有这些控件会触发历史下拉；checkbox/radio/file 等设置 autocomplete 没有意义 */
const TEXT_LIKE_TYPES = new Set(['text', 'search', 'tel', 'url', 'email', 'password', 'number'])

let installed = false

const isTextLike = (el) => {
  if (el.tagName === 'TEXTAREA') return true
  const type = (el.getAttribute('type') || 'text').toLowerCase()
  return TEXT_LIKE_TYPES.has(type)
}

/**
 * 处理单个控件。
 *
 * 已有 autocomplete="off" 的不重复写；带例外语义的跳过。
 * 只改属性、不碰 name：name 是业务语义（例如 profile-username），
 * 为了让浏览器猜不中而改名，会让表单与接口字段对不上。
 */
function guard(el) {
  if (!(el instanceof HTMLElement) || !el.matches('input, textarea')) return
  if (!isTextLike(el)) return
  const current = (el.getAttribute('autocomplete') || '').toLowerCase()
  if (ALLOWED_AUTOCOMPLETE.has(current)) return
  if (current !== 'off') el.setAttribute('autocomplete', 'off')
}

function scan(root) {
  if (!(root instanceof HTMLElement)) return
  if (root.matches('input, textarea')) guard(root)
  root.querySelectorAll('input, textarea').forEach(guard)
}

/**
 * 安装守卫：先扫一遍现有控件，再监听后续插入（弹窗、动态表单）。
 *
 * 监听 childList 而不是 attributes：自己写的 autocomplete 会触发 attributes 变更，
 * 监听它就会自激。新增节点才需要处理。
 */
export function installAutofillGuard() {
  if (typeof document === 'undefined' || installed) return
  installed = true

  const start = () => {
    scan(document.body)

    const observer = new MutationObserver((mutations) => {
      for (const mutation of mutations) {
        mutation.addedNodes.forEach((node) => {
          if (node.nodeType === 1) scan(node)
        })
      }
    })
    observer.observe(document.body, { childList: true, subtree: true })

    /*
     * 再加一道焦点兜底：个别浏览器在元素插入后、聚焦前才确定建议列表，
     * 这时属性已经写好，不会再弹出。capture 是因为 focusin 会冒泡，
     * 但这里只需要拿到最内层那个控件。
     */
    document.addEventListener('focusin', (event) => guard(event.target), true)
  }

  if (document.body) start()
  else document.addEventListener('DOMContentLoaded', start, { once: true })
}
