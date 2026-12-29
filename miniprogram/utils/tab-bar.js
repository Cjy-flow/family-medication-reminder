/**
 * 同步底部标签栏高亮与显隐。
 * 优先调用组件内的 activate：只提交真正变化的字段，值相同时不触发 setData；
 * 测试桩或没有 activate 的场景回退到普通 setData。
 */
function sync (page, selected, hidden) {
  if (!page || typeof page.getTabBar !== 'function') return null
  const tab = page.getTabBar()
  if (!tab) return null
  if (typeof tab.activate === 'function') {
    tab.activate(selected, hidden)
  } else {
    const patch = {}
    if (typeof selected === 'number') patch.selected = selected
    if (typeof hidden === 'boolean') patch.hidden = hidden
    if (Object.keys(patch).length) tab.setData(patch)
  }
  return tab
}

module.exports = { sync }