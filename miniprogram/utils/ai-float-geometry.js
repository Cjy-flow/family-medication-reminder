// 悬浮球/悬浮窗的纯几何计算。不依赖 wx，供组件与 Node 测试共用。
// 所有坐标均为逻辑 px：球的 100–108rpx 直径、tabBar 预留等在这里统一换算。
const clamp = (n, min, max) => Math.max(min, Math.min(max, n))
const rpxToPx = (n, width) => n * width / 750

// 球直径取 104rpx（375 宽屏约 52px），并限制在 100–108rpx 对应的像素区间，图标更清楚。
function ballSize(width) {
  return Math.round(clamp(rpxToPx(104, width), rpxToPx(100, width), rpxToPx(108, width)))
}

// 自定义 tabBar 的 CSS 占位约 136rpx + 底部安全区。
function tabBarReserve(width, insetBottom) {
  return Math.round(rpxToPx(136, width) + insetBottom)
}

// 位移阈值：小于 6px 视为点击，大于等于 6px 视为拖动。
function isTap(from, to, slop = 6) {
  return Math.hypot(to.x - from.x, to.y - from.y) < slop
}

function fitBall(point, g) {
  return {
    x: clamp(point.x, g.minX, Math.max(g.minX, g.maxX)),
    y: clamp(point.y, g.minY, Math.max(g.minY, g.maxY))
  }
}

function fitWindow(point, size, g) {
  const maxX = Math.max(g.minX, (g.right || g.width - g.minX) - size.w)
  const maxY = Math.max(g.minY, g.tabBarTop - size.h - g.gap)
  return {
    x: clamp(point.x, g.minX, maxX),
    y: clamp(point.y, g.minY, maxY)
  }
}

// 在球的右/左/下/上四个方位里挑一个不越界、不压球且离球最近的位置。
function placeWindow(ball, size, g) {
  const gap = g.gap || 10
  const cx = ball.x + g.ballSize / 2
  const cy = ball.y + g.ballSize / 2
  const centreY = clamp(cy - size.h / 2, g.minY, Math.max(g.minY, g.tabBarTop - size.h - gap))
  const centreX = clamp(cx - size.w / 2, g.minX, Math.max(g.minX, g.width - g.minX - size.w))
  const candidates = [
    { key: 'right', origin: 'left center', x: cx + g.ballSize / 2 + gap, y: centreY },
    { key: 'left', origin: 'right center', x: cx - g.ballSize / 2 - gap - size.w, y: centreY },
    { key: 'down', origin: 'center top', x: centreX, y: cy + g.ballSize / 2 + gap },
    { key: 'up', origin: 'center bottom', x: centreX, y: cy - g.ballSize / 2 - gap - size.h }
  ]
  const geometry = { ...g, gap }
  const scored = candidates.map(c => {
    const fit = fitWindow(c, size, geometry)
    const overlap = !(fit.x + size.w <= ball.x || fit.x >= ball.x + g.ballSize ||
      fit.y + size.h <= ball.y || fit.y >= ball.y + g.ballSize)
    const offset = Math.abs(fit.x - c.x) + Math.abs(fit.y - c.y)
    const distance = Math.hypot(fit.x + size.w / 2 - cx, fit.y + size.h / 2 - cy)
    // 越界和压球只作为惩罚，保证极端窄屏也有可用位置。
    const score = offset + (overlap ? 600 : 0) + distance / 100
    return { ...fit, key: c.key, origin: c.origin, score, overlap }
  })
  scored.sort((a, b) => a.score - b.score)
  const chosen = scored[0]
  return { x: chosen.x, y: chosen.y, key: chosen.key, origin: chosen.origin }
}

// 上下边只改高度，左右边只改宽度。角落以对角为锚，分别限制两轴，触边后不能带动锚点。
// 右上角（tr）锚定左边与底边：向右拖动变宽、向上拖动变高，可同时拉大或缩小。
function resizeWindow(rect, edge, dx, dy, g) {
  const left = edge === 'tl' || edge === 'bl'
  const rightEdge = edge === 'tr' || edge === 'br'
  const top = edge === 'tl' || edge === 'tr' || edge === 'top'
  const right = rect.x + rect.w
  const bottom = rect.y + rect.h
  const minW = Math.min(g.care ? 304 : 264, g.right - g.minX)
  const minH = Math.min(g.care ? 332 : 224, g.tabBarTop - g.gap - g.minY)
  const x = left ? clamp(rect.x + dx, g.minX, right - minW) : rect.x
  const y = top ? clamp(rect.y + dy, g.minY, bottom - minH) : rect.y
  const w = rightEdge ? clamp(rect.w + dx, minW, g.right - x) : right - x
  const h = top ? bottom - y : clamp(rect.h + dy, minH, g.tabBarTop - g.gap - y)
  return { x, y, w, h }
}

function initialWindow(point, g) {
  const available = g.tabBarTop - g.minY - g.gap
  const w = Math.min(g.right - g.minX, Math.max(g.care ? 304 : 284, Math.round(g.width * .8)))
  const h = Math.min(available, Math.max(g.care ? 332 : 248, Math.ceil(g.screen / 3), Math.round(available * .45)))
  // 初开为角落留出可继续放大的空间。拖动后允许贴到可用区域的边界。
  const marginX = Math.min(16, (g.right - g.minX - w) / 2)
  const marginY = Math.min(16, (available - h) / 2)
  const pos = placeWindow(point, { w, h }, { ...g, minX: g.minX + marginX, right: g.right - marginX,
    minY: g.minY + marginY, tabBarTop: g.tabBarTop - marginY })
  return { x: pos.x, y: pos.y, w, h }
}

module.exports = { clamp, rpxToPx, ballSize, tabBarReserve, isTap, fitBall, fitWindow, resizeWindow, initialWindow, placeWindow }
