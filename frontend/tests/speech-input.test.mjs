import assert from 'node:assert/strict'
import { test } from 'node:test'

// Web 用户端已下线，用户侧逻辑由小程序覆盖。
// 本文件只覆盖已移除的 src/utils/speechInput.js（Web 语音输入），整文件条件跳过。
const WEB_USER_CLIENT_ACTIVE = false
const webTest = WEB_USER_CLIENT_ACTIVE ? test : test.skip
let createSpeechInput
if (WEB_USER_CLIENT_ACTIVE) {
  ({ createSpeechInput } = await import('../src/utils/speechInput.js'))
}

function fixture() {
  const instances = [], texts = [], errors = [], states = [], timers = new Map()
  let timerId = 0
  class Recognition {
    constructor() { instances.push(this); this.stops=0; this.aborts=0 }
    start() {}
    stop() { this.stops++ }
    abort() { this.aborts++ }
  }
  const input = createSpeechInput({ Recognition,
    onResult: text => texts.push(text), onError: text => errors.push(text), onState: value => states.push(value),
    setTimer: (fn,delay) => { const id=++timerId; timers.set(id,{fn,delay}); return id },
    clearTimer: id => timers.delete(id)
  })
  const result = (rec, segments) => rec.onresult?.({results:segments.map(([text,final])=>Object.assign([{transcript:text}],{isFinal:final}))})
  const runTimer = delay => { for (const [id,value] of timers) if (value.delay===delay) { timers.delete(id); value.fn(); return } }
  return { input, instances, texts, errors, states, timers, result, runTimer }
}

webTest('中文语音仅在松开且收到最终结果后回填一次，临时结果不提交', () => {
  const f=fixture(); assert.equal(f.input.start(),true)
  const rec=f.instances[0]; assert.equal(rec.lang,'zh-CN'); rec.onstart()
  f.result(rec,[['今天',false]]); assert.deepEqual(f.texts,[])
  f.input.finish(); assert.equal(rec.stops,1)
  f.result(rec,[['今天吃什么药',true]])
  assert.deepEqual(f.texts,[])
  rec.onend(); assert.deepEqual(f.texts,['今天吃什么药']); assert.equal(f.timers.size,0)
  f.input.finish(); assert.deepEqual(f.texts,['今天吃什么药'])
})

webTest('识别服务提前结束时，仍等待用户松开才回填', () => {
  const f=fixture(); f.input.start(); const rec=f.instances[0]; rec.onstart()
  f.result(rec,[['第一句。',true],['第二句。',true]]); rec.onend()
  assert.deepEqual(f.texts,[])
  f.input.finish(); assert.deepEqual(f.texts,['第一句。第二句。'])
})

webTest('上滑取消或切换账号后的迟到结果不会进入下一次输入', () => {
  const f=fixture(); f.input.start(); const old=f.instances[0]; old.onstart()
  const lateResult=old.onresult, lateEnd=old.onend
  f.input.cancel(); assert.equal(old.aborts,1)
  f.input.start(); const rec=f.instances[1]; rec.onstart()
  lateResult({results:[Object.assign([{transcript:'其他账号的语音'}],{isFinal:true})]}); lateEnd()
  f.result(rec,[['当前账号的语音',true]]); f.input.finish(); rec.onend()
  assert.deepEqual(f.texts,['当前账号的语音'])
})

webTest('麦克风未获授权或网络失败会停止识别且不回填', () => {
  for (const error of ['not-allowed','audio-capture','network']) {
    const f=fixture(); f.input.start(); const rec=f.instances[0]
    rec.onerror({error})
    assert.equal(f.errors.length,1); assert.deepEqual(f.texts,[]); assert.equal(rec.aborts,1); assert.equal(f.timers.size,0)
  }
})

webTest('权限等待期间松手会取消，不能稍后自行开始收音', () => {
  const f=fixture(); f.input.start(); const rec=f.instances[0]
  f.input.finish(); assert.equal(rec.aborts,1); assert.equal(f.errors.length,1); assert.deepEqual(f.texts,[])
})

webTest('没有最终识别文本时不会把不完整的临时文本当成结果', () => {
  const f=fixture(); f.input.start(); const rec=f.instances[0]; rec.onstart()
  f.result(rec,[['可能识别有误',false]]); f.input.finish(); rec.onend()
  assert.deepEqual(f.texts,[]); assert.equal(f.errors.length,1)
})

webTest('松开后长时间无响应会超时并释放语音服务', () => {
  const f=fixture(); f.input.start(); const rec=f.instances[0]; rec.onstart(); f.input.finish()
  f.runTimer(8000); assert.equal(rec.aborts,1); assert.equal(f.errors.length,1); assert.deepEqual(f.texts,[])
})

webTest('最长60秒自动结束收音，用户可核对最终文字', () => {
  const f=fixture(); f.input.start(); const rec=f.instances[0]; rec.onstart()
  f.runTimer(60000); assert.equal(rec.stops,1)
  f.result(rec,[['一分钟的内容',true]]); rec.onend(); assert.deepEqual(f.texts,['一分钟的内容'])
})

webTest('浏览器不支持识别时给出可操作的提示', () => {
  const errors=[]; const input=createSpeechInput({onError:message=>errors.push(message)})
  assert.equal(input.start(),false); assert.match(errors[0],/键盘/)
})
