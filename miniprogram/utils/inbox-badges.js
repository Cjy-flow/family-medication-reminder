// 只同步个人收件箱的服务端计数。公告另有按账号保存的阅读状态。
const { accountId } = require('./announcement-read')
const listeners = new Set()

function watch(fn) {
  const owner = accountId()
  const receive = (count, important) => {
    if (owner === accountId()) fn(count, important)
  }
  listeners.add(receive)
  return () => listeners.delete(receive)
}

function publish(count, important) {
  listeners.forEach(fn => fn(count, important))
}

module.exports = { watch, publish }
