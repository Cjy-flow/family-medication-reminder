import test from 'node:test'
import assert from 'node:assert/strict'
import { keyboardViewportState as state } from '../src/utils/keyboardViewport.js'
const base={referenceHeight:800,innerHeight:800,visualHeight:800,width:375,focused:true,touch:true}
test('keyboard resizing the whole viewport hides navigation without adding a second inset',()=>assert.deepEqual(state({...base,innerHeight:450,visualHeight:450}),{open:true,inset:0}))
test('visual-only keyboard resize lifts only the composer above the obscured area',()=>assert.deepEqual(state({...base,visualHeight:450}),{open:true,inset:350}))
test('browser chrome changes, pinch zoom and desktop resizing are not keyboard events',()=>{assert.equal(state({...base,visualHeight:730}).open,false);assert.equal(state({...base,visualHeight:400,scale:2}).open,false);assert.equal(state({...base,visualHeight:450,touch:false}).open,false)})
test('navigation remains hidden while keyboard dismisses after blur, then returns',()=>{assert.equal(state({...base,visualHeight:450,focused:false,wasOpen:true}).open,true);assert.deepEqual(state({...base,focused:false,wasOpen:true}),{open:false,inset:0});assert.equal(state({...base,visualHeight:450,focused:false}).open,false)})
