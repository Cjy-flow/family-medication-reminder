// 将真实原生组件的属性和事件接到测试宿主，仅替代微信渲染层。
let definition
const previous = global.Component
global.Component = value => { definition = value }
require('../miniprogram/components/ai-composer/index')
global.Component = previous
module.exports = function mountComposer(host) {
  const props = new Set(Object.keys(definition.properties))
  const data = new Proxy(structuredClone(definition.data), {
    get(target, name) { return props.has(name) ? host.data[name] : target[name] }
  })
  const child = { ...definition.methods, data,
    setData(values) { Object.assign(data, values) },
    triggerEvent(name, detail) {
      const key = { draft:'onDraft', submit:'onComposerSubmit', action:'onComposerAction',
        keyboardchange:'keyboardChange', menu:'onComposerMenu' }[name]
      if (host[key]) host[key]({ detail })
    },
    hide() { definition.pageLifetimes.hide.call(child) },
    detach() { definition.lifetimes.detached.call(child) }
  }
  definition.lifetimes.attached.call(child)
  host.selectComponent = id => id === '#composer' ? child : null
  return child
}
