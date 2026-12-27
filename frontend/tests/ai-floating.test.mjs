import assert from 'node:assert/strict'
import { test } from 'node:test'

// Web 用户端已下线，用户侧逻辑由小程序覆盖。
// 本文件只覆盖已移除的 src/utils/aiFloatingPreferences.js（Web 悬浮球偏好），整文件条件跳过。
const WEB_USER_CLIENT_ACTIVE = false
const webTest = WEB_USER_CLIENT_ACTIVE ? test : test.skip
let prefs, setAiFloatingOwner, resetAiFloatingPosition
if (WEB_USER_CLIENT_ACTIVE) {
  ({ aiFloatingPreferences: prefs, setAiFloatingOwner, resetAiFloatingPosition } = await import('../src/utils/aiFloatingPreferences.js'))
}

function storage() {
  const data=new Map()
  return {getItem:key=>data.get(key) || null,setItem:(key,value)=>data.set(key,value),data}
}
webTest('悬浮球开关和拖动位置按账号保存，切换账号或退出不会串用',()=>{
  setAiFloatingOwner(''); globalThis.localStorage=storage()
  setAiFloatingOwner('a'); prefs.enabled=false; prefs.muted=true; prefs.edge='left'; prefs.ratio=.2
  setAiFloatingOwner('b'); assert.equal(prefs.enabled,true); assert.equal(prefs.edge,'right'); assert.equal(prefs.muted,false)
  prefs.ratio=.9
  setAiFloatingOwner('a'); assert.equal(prefs.enabled,false); assert.equal(prefs.edge,'left'); assert.equal(prefs.ratio,.2); assert.equal(prefs.muted,true)
  setAiFloatingOwner(''); assert.equal(prefs.enabled,true)
  setAiFloatingOwner('b'); assert.equal(prefs.enabled,true); assert.equal(prefs.ratio,.9)
})
webTest('重置位置保留开关，损坏的本机偏好不会破坏悬浮球',()=>{
  setAiFloatingOwner(''); globalThis.localStorage=storage()
  localStorage.setItem('medremind.ai-floating:broken','invalid json')
  setAiFloatingOwner('broken'); assert.equal(prefs.enabled,true)
  prefs.enabled=false; prefs.edge='left'; prefs.ratio=.1; resetAiFloatingPosition()
  assert.equal(prefs.enabled,false); assert.equal(prefs.edge,'right'); assert.equal(prefs.ratio,.55)
})
webTest('本机存储被浏览器禁用时开关仍可即时操作',()=>{
  setAiFloatingOwner('')
  globalThis.localStorage={getItem(){throw new Error('disabled')},setItem(){throw new Error('disabled')}}
  assert.doesNotThrow(()=>setAiFloatingOwner('private-mode'))
  assert.doesNotThrow(()=>{prefs.enabled=false})
  assert.equal(prefs.enabled,false)
})
