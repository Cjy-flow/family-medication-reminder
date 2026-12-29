// 消息接口的预警也是 SYSTEM 类。只用于阅读顺序，不据此推断授权、路由或申请仍然有效。
function important(item) {
  if (item.read || /^已解除/.test(item.title || '')) return false
  return /家庭|申请|接收|邀请|待核对|漏服|未记录|库存|余量|过期|有效期|临期|不足|即将到期/.test(item.title || '') ||
    /family|plan-code|plan-invitations/.test(item.link || '')
}
module.exports = { important }
