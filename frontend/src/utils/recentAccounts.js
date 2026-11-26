/**
 * 记住登录过的账号名。
 *
 * 只存用户名，**绝不存密码**。密码留在浏览器本地是纯粹的负债：
 * 一处 XSS、一台共用设备，代价就是账号本身；而省下的只是敲几个字。
 * 这也是这里不做"记住密码/自动登录"的原因——只提供"账号名回忆"这一件事。
 *
 * 只在登录**成功**之后才写入：否则打错的用户名会把列表污染成一串拼写错误，
 * 而这个列表的全部价值恰恰在于"点一下就填对"。
 *
 * 去重不区分大小写：后端 username 列的排序规则是 ci，
 * `Demo` 与 `demo` 登录的是同一个账号，留两条只会让人以为有两个号。
 */
const KEY = 'medremind_recent_accounts'
const MAX_ACCOUNTS = 5

/**
 * 读记录。
 * localStorage 在隐私模式或被策略禁用时可能直接抛错，
 * 这里一律降级为"没有记录"——记住账号只是便利功能，不该因为它让登录页打不开。
 */
function read() {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) || '[]')
    return Array.isArray(raw) ? raw.filter((item) => typeof item === 'string' && item.trim()) : []
  } catch (error) {
    return []
  }
}

export const getRecentAccounts = () => read()

/** 登录成功后调用；返回更新后的列表 */
export function rememberAccount(username) {
  const name = String(username || '').trim()
  if (!name) return read()

  const others = read().filter((item) => item.toLowerCase() !== name.toLowerCase())
  const next = [name, ...others].slice(0, MAX_ACCOUNTS)
  try {
    localStorage.setItem(KEY, JSON.stringify(next))
  } catch (error) {
    // 写不进去就算了，不打断登录流程
  }
  return next
}

/**
 * 忘掉某个账号名。改名之后必须调它：
 * 否则「切换用户」里会一直留着一个已经登不进去的旧用户名，
 * 点过去只会得到一句"账号不存在"，而这个列表存在的意义恰恰是"点一下就填对"。
 */
export function forgetAccount(username) {
  const name = String(username || '').trim().toLowerCase()
  if (!name) return read()

  const next = read().filter((item) => item.toLowerCase() !== name)
  try {
    localStorage.setItem(KEY, JSON.stringify(next))
  } catch (error) {
    // 同上：写不进去不影响任何流程
  }
  return next
}
