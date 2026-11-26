/**
 * 登录后的落地页。
 *
 * 管理员落到管理后台，而不是手机端首页。原因是 `/admin` 用的是**独立桌面布局**，
 * 移动端界面里没有任何入口指向它——ADMIN 登录后被送到手机端首页，
 * 就变成"登得进去、却找不到后台"，只能靠手动敲地址。
 *
 * 医生工作台本身就是手机端页面，从首页的「角色功能」入口进得去，
 * 给它单独分流反而会把人从熟悉的入口上带走。
 */
const LANDING_BY_ROLE = {
  ADMIN: '/admin'
}

/**
 * @param {string[]} roles 账号角色代码列表，来自登录响应或 /me
 * @returns {string} 落地路由
 */
export function landingFor(roles) {
  const list = Array.isArray(roles) ? roles : []
  const hit = Object.keys(LANDING_BY_ROLE).find((role) => list.includes(role))
  return hit ? LANDING_BY_ROLE[hit] : '/'
}
