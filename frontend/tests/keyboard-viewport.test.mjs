import test from 'node:test'
import assert from 'node:assert/strict'

// Web 用户端已下线，用户侧逻辑由小程序覆盖。
// 本文件只覆盖已移除的 src/utils/keyboardViewport.js（Web 页面键盘视口），整文件条件跳过。
const WEB_USER_CLIENT_ACTIVE = false
const webTest = WEB_USER_CLIENT_ACTIVE ? test : test.skip
let state
if (WEB_USER_CLIENT_ACTIVE) {
  ({ keyboardViewportState: state } = await import('../src/utils/keyboardViewport.js'))
}
const base={referenceHeight:800,innerHeight:800,visualHeight:800,width:375,focused:true,touch:true}
webTest('keyboard resizing the whole viewport hides navigation without adding a second inset',()=>assert.deepEqual(state({...base,innerHeight:450,visualHeight:450}),{open:true,inset:0}))
webTest('visual-only keyboard resize lifts only the composer above the obscured area',()=>assert.deepEqual(state({...base,visualHeight:450}),{open:true,inset:350}))
webTest('browser chrome changes, pinch zoom and desktop resizing are not keyboard events',()=>{assert.equal(state({...base,visualHeight:730}).open,false);assert.equal(state({...base,visualHeight:400,scale:2}).open,false);assert.equal(state({...base,visualHeight:450,touch:false}).open,false)})
webTest('navigation remains hidden while keyboard dismisses after blur, then returns',()=>{assert.equal(state({...base,visualHeight:450,focused:false,wasOpen:true}).open,true);assert.deepEqual(state({...base,focused:false,wasOpen:true}),{open:false,inset:0});assert.equal(state({...base,visualHeight:450,focused:false}).open,false)})
