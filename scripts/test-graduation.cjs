const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = {}
require.cache[require.resolve('../miniprogram/utils/api')] = { exports: api }
let definition, modal, destination, exits
const app = { logout(){exits++}, getSession(){return this.session}, session:'test-only' }
global.getApp=()=>app
global.Page=def=>{definition=def}
global.wx={showModal:o=>{modal=o},navigateTo:o=>{destination=o.url},removeStorageSync(){}}
require('../miniprogram/pages/reminder-settings/reminder-settings')
function screen(){
  exits=0
  return {...definition,data:structuredClone(definition.data),setData(patch){Object.assign(this.data,patch)}}
}

test('关系阻断时引导解除，注销二次确认、取消、后端拒绝与成功',async()=>{
  const p=screen()
  api.accountClosure=async()=>({canCloseAccount:false,activeRelationCount:1,message:'仍有照护关系'})
  await p.checkClosure()
  modal.success({confirm:true})
  assert.equal(destination,'/pages/family/family')
  assert.ok(!p.data.showClosure)
  api.accountClosure=async()=>({canCloseAccount:true,passwordSet:true})
  await p.checkClosure()
  p.closureInput({detail:{value:'synthetic-test'}})
  p.confirmClosure()
  await modal.success({confirm:false})
  assert.equal(exits,0)
  api.closeMembership=async()=>{throw new Error('关系状态已变化')}
  p.confirmClosure()
  await modal.success({confirm:true})
  assert.equal(exits,0)
  assert.match(modal.content,/关系状态/)
  api.closeMembership=async()=>{}
  p.confirmClosure()
  await modal.success({confirm:true})
  assert.equal(exits,1)
  assert.equal(p.closurePassword,'')
})

test('拒绝媒体传输及确认前切换会话均不会放行',async()=>{
  const approve=require('../miniprogram/utils/media-approval')
  const a=approve('voice')
  modal.success({confirm:false})
  assert.equal(await a,false)
  const b=approve('image')
  app.session='other'
  modal.success({confirm:true})
  assert.equal(await b,false)
})
