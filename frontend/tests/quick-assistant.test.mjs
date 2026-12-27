import assert from 'node:assert/strict'
import { test } from 'node:test'

// Web 用户端已下线，用户侧逻辑由小程序覆盖。
// 本文件只覆盖已移除的 src/utils/quickAiSession.js 与 src/utils/assistantSpeech.js
// （Web 悬浮球快速提问与朗读），整文件条件跳过。
const WEB_USER_CLIENT_ACTIVE = false
const webTest = WEB_USER_CLIENT_ACTIVE ? test : test.skip
let createQuickAiSession, createAssistantSpeech
if (WEB_USER_CLIENT_ACTIVE) {
  ({ createQuickAiSession } = await import('../src/utils/quickAiSession.js'))
  ({ createAssistantSpeech } = await import('../src/utils/assistantSpeech.js'))
}

function quick() {
  let context={userId:'a',profileId:'p',token:'test-token'}
  const calls=[],replies=[],errors=[],states=[]
  const session=createQuickAiSession({getContext:()=>context,ask:(data,options)=>new Promise((resolve,reject)=>calls.push({data,options,resolve,reject})),onReply:r=>replies.push(r),onError:e=>errors.push(e),onSending:s=>states.push(s)})
  return {session,calls,replies,errors,states,setContext:value=>{context=value}}
}
webTest('悬浮球只发送文字问题和授权档案，连续提问沿用自己的对话',async()=>{
  const f=quick(), first=f.session.send(' 用药来源？ ')
  assert.deepEqual(f.calls[0].data,{question:'用药来源？',profileId:'p',conversationId:undefined})
  f.calls[0].resolve({answer:'来源说明',conversationId:'quick-only'});assert.equal(await first,true)
  const next=f.session.send('继续查询');assert.equal(f.calls[1].data.conversationId,'quick-only')
  f.calls[1].resolve({answer:'继续回答'});await next;assert.equal(f.replies.length,2)
})
webTest('切换档案或账号后不接收旧问题的迟到回答',async()=>{
  const f=quick(), pending=f.session.send('原档案问题')
  f.setContext({userId:'b',profileId:'other',token:'new-token'})
  f.calls[0].resolve({answer:'原账号私有信息'});assert.equal(await pending,false);assert.deepEqual(f.replies,[])
})
webTest('收起面板取消请求，重新打开后的新请求不受旧回调影响',async()=>{
  const f=quick(), old=f.session.send('旧问题');f.session.cancel();assert.equal(f.calls[0].options.signal.aborted,true)
  const fresh=f.session.send('新问题');f.calls[0].resolve({answer:'不应显示'});await old
  assert.equal(f.states.at(-1),true)
  f.calls[1].resolve({answer:'当前回答'});await fresh;assert.deepEqual(f.replies,[{answer:'当前回答'}])
})
webTest('失败与空回答显示错误，空问题和重复发送不会调用接口',async()=>{
  const f=quick();assert.equal(await f.session.send(' '),false);assert.equal(f.calls.length,0)
  const pending=f.session.send('问题');assert.equal(await f.session.send('重复问题'),false)
  f.calls[0].resolve({answer:''});assert.equal(await pending,false);assert.equal(f.errors.length,1)
})
function speech() {
  const spoken=[],states=[],errors=[],timers=new Map();let cancels=0,id=0
  class Utterance { constructor(text){this.text=text} }
  const synthesis={speak:value=>spoken.push(value),cancel:()=>{cancels++},getVoices:()=>[{lang:'zh-CN',name:'test'}]}
  const reader=createAssistantSpeech({synthesis,Utterance,onState:value=>states.push(value),onError:value=>errors.push(value),setTimer:fn=>{const key=++id;timers.set(key,fn);return key},clearTimer:key=>timers.delete(key)})
  return {reader,spoken,states,errors,timers,cancels:()=>cancels}
}
webTest('回答朗读使用中文，移除标记但保留可读文字',()=>{
  const f=speech();assert.equal(f.reader.speak('**回答**：[来源](https://example.test)'),true)
  const u=f.spoken[0];assert.equal(u.lang,'zh-CN');assert.equal(u.text,'回答：来源');u.onstart();assert.equal(f.states.at(-1),true);u.onend();assert.equal(f.states.at(-1),false)
})
webTest('静音、关闭或退出时停止自己的朗读，迟到事件不能重新播报',()=>{
  const f=speech();f.reader.stop();assert.equal(f.cancels(),0)
  f.reader.speak('原回答');const late=f.spoken[0].onstart;f.reader.stop();late()
  assert.equal(f.cancels(),1);assert.equal(f.states.at(-1),false);assert.equal(f.timers.size,0)
})
webTest('新回答替换旧朗读，旧结束事件不能影响新回答',()=>{
  const f=speech();f.reader.speak('第一条');const end=f.spoken[0].onend
  f.reader.speak('第二条');f.spoken[1].onstart();end();assert.equal(f.states.at(-1),true);assert.equal(f.cancels(),1)
})
webTest('设备不支持或自动播放未启动时明确提示，长回答限制朗读长度',()=>{
  const errors=[];const unsupported=createAssistantSpeech({onError:text=>errors.push(text)})
  assert.equal(unsupported.speak('回答'),false);assert.equal(errors.length,1)
  const f=speech();f.reader.speak('字'.repeat(3000));assert.ok(f.spoken[0].text.length<1300)
  const timeout=[...f.timers.values()][0];timeout();assert.equal(f.cancels(),1);assert.equal(f.errors.length,1)
})
webTest('已有其他语音播放时不取消或覆盖用药提醒',()=>{
  let canceled=0,spoken=0;const errors=[]
  const reader=createAssistantSpeech({synthesis:{speaking:true,speak(){spoken++},cancel(){canceled++}},Utterance:class{},onError:text=>errors.push(text)})
  assert.equal(reader.speak('问答内容'),false);assert.equal(canceled,0);assert.equal(spoken,0);assert.equal(errors.length,1)
})
