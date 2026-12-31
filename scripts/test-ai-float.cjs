const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const root = '../miniprogram/'
const storage = {}
const session = { token: 'test' }
const app = { globalData: { user: { id: 'A' } }, getSession: () => session }
global.getApp = () => app
const prefs = require(root+'utils/ai-float')
const geo = require(root+'utils/ai-float-geometry')
const { parser } = require(root+'components/ai-float-ball/stream')
const { player } = require(root+'components/ai-float-ball/playback')
// 语音转写走后端；测试里替身为固定文字，仍走真实录音回调与 WAV 检查
let transcript = '怎么填写'
const transcribeCalls = []
const historyRows = [{ id: 'h1', title: '历史会话', profileId: 'p1', pinned: false }]
const historyDetail = { id: 'h1', profileId:'p1', messages: [
  { id: 'm1', role: 'USER', content: '旧问题' },
  { id: 'm2', role: 'ASSISTANT', content: '旧回复' }
] }
const apiPath = require.resolve(root+'utils/api.js')
require.cache[apiPath] = {
  id: apiPath, filename: apiPath, loaded: true,
  exports: {
    transcribeAudio: (filePath) => { transcribeCalls.push(filePath); return Promise.resolve({ text: transcript }) },
    listAiConversations: () => Promise.resolve(historyRows),
    getAiConversation: () => Promise.resolve(historyDetail)
  }
}
const api = require(apiPath)
const mountComposer = require('./ai-composer-fixture.cjs')
let def
global.Component = value => { def = value }
require(root+'components/ai-float-ball/index')
const tick = () => new Promise(resolve => setImmediate(resolve))
const touch = (x,y) => ({ touches:[{clientX:x, clientY:y}],changedTouches:[{clientX:x,clientY:y}] })
const change = (x,y) => ({detail:{x,y,source:'touch'}})
const input = value => ({detail:{value}})
const delta = text => 'event: delta\r\ndata: '+JSON.stringify({content:text})+'\r\n\r\n'
const end = 'event: done\ndata: {"conversationId":"test-id"}\n\n'
const url = '/ai/reply-speech/12345678-abcd-1234-abcd-123456789012.mp3'
const riff = new Uint8Array([0x52,0x49,0x46,0x46,0,0,0,0,0x57,0x41,0x56,0x45]).buffer
const manager = {
  onStart(fn) { this.startFn = fn },
  onStop(fn) { this.stopFn = fn },
  onError(fn) { this.errorFn = fn },
  start(opts) { this.lastOptions = opts; this.starts++; if (this.startFn) this.startFn() },
  stop() { this.stops++ },
  fireStop(res = { tempFilePath: '/tmp/voice.wav', duration: 1200 }) { if (this.stopFn) this.stopFn(res) },
  fireError(err = {}) { if (this.errorFn) this.errorFn(err) },
  starts: 0, stops: 0
}

function setup(t) {
  app.globalData.user.id = 'A'
  for (const key of Object.keys(storage)) delete storage[key]
  const requests=[], downloads=[], listeners=new Set(), events=[], writes=[], bar={}
  const info={windowWidth:375,windowHeight:812,screenTop:0,screenHeight:812,safeArea:{bottom:778}}
  const audio={ plays:0, paused:0,stops:0, destroyed:0, created:0,
    onPlay(fn){this.played=fn},onError(fn){this.error=fn},onEnded(fn){this.ended=fn},
    play(){this.plays++; this.played()},pause(){this.paused++},stop(){this.stops++},destroy(){this.destroyed++} }
  const tips=[]
  const host={form:{medicine:'PRIVATE',qty:5},scroll:123, getTabBar:()=>({setData:d=>Object.assign(bar,d)})}
  global.getCurrentPages=()=>[host]
  global.wx={
    getWindowInfo:()=>info,getSystemInfoSync:()=>info,
    getStorageSync:key=>storage[key],setStorageSync:(key,v)=>{storage[key]=v},removeStorageSync:k=>delete storage[k],
    getSetting:o=>o.success({authSetting:{'scope.record':true}}),
    getRecorderManager:()=>manager,
    getFileSystemManager:()=>({readFile:o=>o.success({data:riff}),writeFile:o=>o.success&&o.success()}),
    onKeyboardHeightChange:fn=>listeners.add(fn),offKeyboardHeightChange:fn=>listeners.delete(fn),
    showModal:o=>o.success({confirm:true}),showToast(o){tips.push(o.title)},hideKeyboard(){},openSetting(){},
    createInnerAudioContext(){audio.created++;return audio},
    request(o){
      const job={...o,onChunkReceived(fn){this.receive=fn},abort(){this.aborted=true},
        reply(text){this.receive({data:Buffer.from(delta(text)+end)});this.success({statusCode:200})}}
      requests.push(job);return job
    },
    downloadFile(o){downloads.push(o);return {abort(){o.aborted=true}}}
  }
  function mount(props={}) {
    const c={...def.methods,data:{...structuredClone(def.data),scene:'HOME',scope:'',profileId:'p1',...props},
      triggerEvent(name,detail){events.push({name,detail})},
      setData(data,cb){
        writes.push(data)
        for(const [key,value] of Object.entries(data)){
          const m=key.match(/^messages\[(\d+)\](?:\.(\w+))?$/)
          if(!m)this.data[key]=value
          else if(m[2])this.data.messages[m[1]][m[2]]=value
          else this.data.messages[m[1]]=value
        }
        if(cb)cb()
      }}
    c.composer=mountComposer(c)
    def.lifetimes.attached.call(c)
    t.after(()=>{c.composer.detach();if(c.alive)def.lifetimes.detached.call(c)})
    return c
  }
  prefs.setEnabled(true)
  const c=mount()
  return {mount,c,requests,downloads,listeners,events,audio,bar,host,info,writes,tips}
}

test('业务页各挂载一次新悬浮球，fixed+translate3d 小窗无遮罩，tabBar 不隐藏',()=>{
  const read=file=>fs.readFileSync(__dirname+'/'+root+file,'utf8')
  const cfg=JSON.parse(read('app.json'))
  assert.equal(cfg.plugins,undefined,'不声明未获批的微信同声传译插件')
  assert.doesNotMatch(read('components/ai-composer/voice.js'),/requirePlugin/,'语音转写走后端，不依赖插件')
  assert.equal(cfg.usingComponents['ai-float-ball'],'/components/ai-float-ball/index')
  assert.equal(cfg.usingComponents['ai-assistant'],undefined,'旧组件名不再全局注册')
  for(const page of cfg.pages.concat('components/plan-assistant/plan-assistant','custom-tab-bar/index')){
    const xml=read(page+'.wxml')
    const count=/login|password-reset|custom-tab-bar|plan-entry/.test(page)?0:1
    if(page.includes('plan-entry')) assert.match(xml,/<plan-assistant /)
    assert.equal((xml.match(/<ai-float-ball /g)||[]).length,count,page)
    assert.equal((xml.match(/<ai-assistant /g)||[]).length,0,page)
    if(count){assert.match(xml,/bind:open="onAssistantOpen"/);assert.match(read(page+'.js'),/onAssistantOpen:/)}
  }
  const xml=read('components/ai-float-ball/index.wxml')
  assert.match(xml,/<movable-area class="ball-area"/)
  assert.match(xml,/<movable-view class="ball"/)
  assert.match(xml,/direction="all" inertia="{{false}}" out-of-bounds="{{false}}" animation="{{false}}"/)
  assert.match(xml,/bindchange="changeBall"/)
  assert.match(xml,/bindtouchend="endBall"/)
  assert.doesNotMatch(xml,/moveBall|tapBall/)
  assert.doesNotMatch(xml,/>AI<[/]movable-view>/,'悬浮球不再直接写 AI 文字')
  assert.match(xml,/<view class="ball-icon"[^>]*aria-hidden="true" \/>/,'居中展示线性图标')
  assert.match(xml,/aria-label="\{\{open \? '收起助手' : 'AI问答'\}\}"/,'保留无障碍名称')
  assert.match(xml,/height:{{winH}}px/)
  assert.match(xml,/>用药问答<[/]view>/)
  assert.match(xml,/openHistory[\s\S]*switchThread[\s\S]*用药问答[\s\S]*toggleSound[\s\S]*closePanel/)
  assert.match(xml,/data-edge="{{item}}"/)
  assert.match(xml,/catchtouchmove="handleMove"/,'标题和边角热区能拖动')
  assert.match(xml,/<scroll-view class="window-feed"/,'内容区内部滚动')
  assert.doesNotMatch(xml,/scroll-view[^>]*touchmove/,'内容区不触发窗口拖动')
  assert.match(xml,/catchtap="closePanel"/)
  assert.match(xml,/catchtap="openHistory"/,'窗内打开历史对话')
  assert.doesNotMatch(xml,/class="mask"|bindtap="closePanel"[^>]*mask/,'没有全屏遮罩')
  assert.match(xml,/class="topbar"/)
  assert.match(xml,/class="top-actions"/)
  assert.match(xml,/class="dock"/)
  const shared=read('components/ai-composer/index.wxml')
  assert.match(xml,/<ai-composer /)
  assert.match(read('pages/ai/ai.wxml'),/<ai-composer /)
  assert.match(shared,/bindconfirm="submit"/)
  assert.match(shared,/bindtap="submit"/)
  assert.match(shared,/bindtap="pickImage"/)
  assert.match(shared,/bindlongpress="startRecordFromBar"/)
  assert.deepEqual([...shared.matchAll(/data-key="(\w+)"/g)].map(m=>m[1]), ['camera','album','file','camera','album','file','assistant'],'页内面板为相机/相册/文件，浮窗多一个录入计划')
  assert.match(xml,/bindtap="toggleConsult"/)
  assert.match(xml,/catchtap="toggleSound"/)
  const css=read('components/ai-float-ball/index.wxss')
  assert.match(css,/\.ball-area\s*\{[^}]*position: fixed[^}]*z-index: 9000[^}]*pointer-events: none/)
  assert.match(css,/\.ball\s*\{[^}]*pointer-events: auto/)
  assert.match(css,/\.ball\s*\{[^}]*radial-gradient\(circle at 32% 26%, #7FB5F2 0%, #5A97EC 27%, #2B7DE9 55%, #1E6FD8 80%, #1E6FD8 100%\)/,'球体为玻璃感径向蓝渐变')
  assert.match(css,/\.ball\s*\{[^}]*radial-gradient\(ellipse[^)]*rgba\(255,255,255/,'左上角带高光')
  assert.doesNotMatch(css,/#539dff|#246cfa|#1057db/,'旧的偏深三段蓝渐变已移除')
  assert.match(css,/\.ball\s*\{[^}]*border: 4rpx solid #fff/)
  assert.match(css,/\.ball\s*\{[^}]*inset 2rpx 3rpx 6rpx rgba\(255,255,255,\.42\)[^}]*inset -4rpx -6rpx 12rpx rgba\(15,60,175,\.34\)/,'内外投影形成立体球感')
  assert.match(css,/\.ball-icon\s*\{[^}]*width: 44px; height: 44px/)
  const ballIcon = css.match(/\.ball-icon\s*\{[^}]*base64,([^")]+)/)[1]
  const svg = Buffer.from(ballIcon, 'base64').toString()
  assert.match(svg,/<linearGradient id="w"[\s\S]*#d2e2fb/,'气泡白色渐变到浅蓝阴影')
  assert.match(svg,/<g transform="translate\(1\.8 0\)">[\s\S]*A11\.1 11\.1 0 0 0 10\.59 27\.88l-1\.31 4\.47 5-\.84A11\.1 11\.1 0 0 0 30\.77 19\.31[\s\S]*<\/g>/,'气泡与胶囊整体右移 1.8 居中')
  assert.match(svg,/stroke="url\(#w\)" stroke-width="3\.1"/,'气泡为白色粗线')
  assert.match(svg,/width="16" height="7\.2" rx="3\.6" transform="rotate\(-42 19\.8 22\)" fill="url\(#p\)"/,'气泡内是实心斜放胶囊药丸')
  assert.match(svg,/stroke="#2B7DE9" stroke-width="1\.05"/,'胶囊中间有细蓝色分隔线')
  assert.match(svg,/M31\.3 7\.8c[^>]*fill="url\(#s\)"/,'带右上角实心四角星光')
  assert.equal(geo.ballSize(375),52,'375 屏球体放大到 52px')
  assert.equal(geo.ballSize(320),44,'窄屏仍按比例收敛')
  assert.equal(geo.ballSize(414),57,'大屏按比例收敛')
  assert.match(css,/\.window\s*\{[^}]*z-index: 8999/)
  assert.match(css,/translateX\(-100%\)/)
  assert.match(css,/border-radius: 24rpx/)
  assert.match(css,/\.18s/)
  assert.match(css,/\.grip-br/)
  assert.match(css,/\.grip-tr\s*\{[^}]*top:\s*0/)
  assert.match(css,/\.grip-br,\s*\.grip-tr\s*\{[^}]*right:\s*0/)
  assert.match(css,/\.grip-tr::after\s*\{[^}]*top:\s*4px[^}]*border-width:\s*2px 2px 0 0/)
  assert.doesNotMatch(css,/^\s*\.mask/m,'没有全屏遮罩样式')
  assert.match(read('components/ai-composer/index.wxss'), /\.bar-send/)
  assert.doesNotMatch(read('custom-tab-bar/index.wxml'),/aiFloatOpen/,'tabBar 常显')
  assert.doesNotMatch(read('custom-tab-bar/index.js'),/aiFloatOpen/)
})

test('6px 阈值区分点击与拖动，松手停在原地，关闭后保留位置且不进 tabBar',t=>{
  const {c,events}=setup(t)
  const {x,y}=c.data
  // 位移 5px 仍算点击：toggle 打开由宿主接 onAssistantOpen。
  c.startBall(touch(x,y));c.endBall(touch(x+5,y))
  assert.equal(events.filter(e=>e.name==='open').length,1)
  assert.equal(c.data.x,x);assert.equal(c.data.y,y)
  prefs.onAssistantOpen.call({selectComponent:()=>c})
  // 再次轻点关闭。
  c.startBall(touch(x,y));c.endBall(touch(x+5,y))
  assert.equal(events.filter(e=>e.name==='close').length,1)
  // 位移 9px 算拖动：不 toggle，松手停在新位置。
  c.startBall(touch(x,y));c.changeBall(change(x+9-c.bounds.minX,y-8-c.bounds.minY));c.endBall(touch(x+9,y-8))
  assert.equal(events.filter(e=>e.name==='open').length,1)
  assert.equal(c.data.x,x+9);assert.equal(c.data.y,y-8)
  assert.deepEqual(storage.float_ball_pos,{x:x+9,y:y-8})
  assert.ok(c.data.y<=c.bounds.maxY)
  const kept={x:c.data.x,y:c.data.y}
  c.startBall(touch(kept.x,kept.y));c.endBall(touch(kept.x,kept.y))
  assert.equal(events.filter(e=>e.name==='open').length,2)
  prefs.onAssistantOpen.call({selectComponent:()=>c})
  c.startBall(touch(kept.x,kept.y));c.endBall(touch(kept.x,kept.y))
  assert.equal(events.filter(e=>e.name==='close').length,2)
  assert.deepEqual({x:c.data.x,y:c.data.y},kept)
})
test('拖动后的物理坐标跨页、跨窗口高度保留，越界时收敛到 tabBar 上方',t=>{
  const {c,info,mount}=setup(t)
  const {x,y}=c.data
  c.startBall(touch(x,y));c.changeBall(change(x-12-c.bounds.minX,y-20-c.bounds.minY));c.endBall(touch(x-12,y-20))
  const stored=storage.float_ball_pos
  assert.ok(stored)
  for(const scene of ['REMINDERS','AI','PLAN','ACCOUNT','PROFILE','HOME']){
    info.screenTop=scene==='HOME'?0:88
    info.windowHeight=812-info.screenTop
    const p=mount({scene})
    assert.equal(p.data.y+info.screenTop,stored.y)
    assert.equal(p.data.x,stored.x)
    assert.ok(p.data.y<=p.bounds.maxY)
  }
  info.windowHeight=300
  def.pageLifetimes.show.call(c)
  assert.ok(c.data.y<=c.bounds.maxY)
  assert.equal(storage.float_ball_pos.y,stored.y)
  info.windowHeight=812
  delete wx.getWindowInfo
  def.pageLifetimes.resize.call(c)
  assert.deepEqual({x:c.data.x,y:c.data.y},stored)
  app.globalData.user.id='B'
  def.pageLifetimes.show.call(c)
  assert.equal(c.data.enabled,false)
  prefs.setEnabled(true)
  assert.notEqual(c.data.y,stored.y)
})
test('小窗四向定位、标题栏拖动与内容区不拖动',t=>{
  const {c}=setup(t)
  c.openPanel()
  const g=c.bounds
  assert.ok(c.data.winX>=g.minX)
  assert.ok(c.data.winX+c.data.winW<=g.width-g.minX+1)
  assert.ok(c.data.winY>=g.minY)
  assert.ok(c.data.winY+c.data.winH<=g.tabBarTop+1)
  const bounds={width:375,height:812,minX:0,minY:12,maxX:329,maxY:656,tabBarTop:710,ballSize:46,gap:8}
  for(const ball of [{x:0,y:12},{x:329,y:12},{x:0,y:656},{x:329,y:656}]){
    const placed=geo.placeWindow(ball,{w:300,h:360},bounds)
    assert.ok(placed.x>=0 && placed.x+300<=375,'窗口不越左右边界')
    assert.ok(placed.y>=12 && placed.y+360<=710,'窗口不进入 tabBar')
    assert.ok(['left','right','up','down'].includes(placed.key))
  }
  c.setData({winW:120,winH:200,winX:100,winY:120})
  c.handleStart(touch(200,200));c.handleMove(touch(240,190));c.handleEnd()
  assert.equal(c.data.winX,140);assert.equal(c.data.winY,110)
})
test('键盘与窗口尺寸变化重排小窗，保留草稿且与 tabBar 不相交',t=>{
  const {c,info}=setup(t)
  c.openPanel()
  c.composer.onInput(input('之前的草稿'))
  c.keyboard(360)
  info.windowHeight=452
  def.pageLifetimes.resize.call(c)
  assert.equal(c.data.question,'之前的草稿')
  assert.equal(storage.float_ball_pos,undefined)
  assert.ok(c.data.winY+c.data.winH<=c.bounds.tabBarTop+1)
  assert.ok(c.data.winH<=c.data.maxWinH)
})
test('按住说话模式与文字模式切换保留草稿',t=>{
  const {c}=setup(t)
  c.openPanel()
  c.composer.onInput(input('草稿'))
  c.composer.toggleVoice()
  assert.equal(c.data.voiceMode,true)
  assert.equal(c.data.question,'草稿')
  c.composer.toggleVoice()
  assert.equal(c.data.voiceMode,false)
  assert.equal(c.data.question,'草稿')
})
test('UTF-8 中文、四字节、半行、多事件及中断',()=>{
  const body=Buffer.from(': alive\n\n'+delta('中🙂')+delta('文')+end)
  for(let n=1;n<=body.length;n++){
    let value=''
    const parse=parser(s=>{value+=s})
    for(let i=0;i<body.length;i+=n)parse(body.slice(i,i+n))
    assert.equal(parse(null,true).conversationId,'test-id')
    assert.equal(value,'中🙂文')
  }
  assert.throws(()=>parser(()=>{})(Buffer.from(delta('半截')),true))
  assert.throws(()=>parser(()=>{})(Buffer.from([0xe4,0xb8]),true))
  assert.throws(()=>parser(()=>{})('event: error\ndata: {"code":"BROKEN"}\n\n'))
})

test('发送通知一次，页面参数白名单，增量更新，完成才播，收起保存会话',async t=>{
  const {c,requests,events,host,writes}=setup(t)
  c.openPanel();c.composer.onInput(input('  '));c.composer.submit()
  assert.equal(requests.length,0)
  c.composer.onInput(input('  如何录入？  '));c.composer.submit();c.composer.submit()
  assert.equal(c.data.question,'')
  assert.deepEqual(events.filter(e=>e.name==='send'),[{name:'send',detail:{text:'如何录入？'}}])
  assert.equal(requests.length,1)
  const req=requests[0]
  assert.deepEqual(req.data,{question:'如何录入？',profileId:'p1'})
  assert.match(req.url,/ai\/ask\/stream$/,'默认档案咨询写历史')
  assert.ok(req.enableChunked)
  req.receive({data:Buffer.from(delta('先'))})
  await new Promise(r=>setTimeout(r,70))
  assert.equal(c.data.messages[1].content,'先')
  assert.equal(c.data.messages[1].status,'loading')
  assert.equal(requests.length,1)
  req.reply('填写')
  assert.equal(c.data.messages[1].content,'先填写')
  assert.equal(c.data.messages[1].status,'done')
  assert.equal(requests[1].data.text,'先填写')
  assert.equal(writes.filter(x=>x.messages).length,1)
  c.closePanel();c.openPanel()
  assert.equal(c.data.messages.length,2)
  assert.equal(host.form.qty,5)
})
test('断流可重试，半截不播，档案切换作废旧请求，权限过期不退回本人',t=>{
  const {c,requests}=setup(t)
  c.openPanel();c.composer.onInput(input('你好'));c.composer.submit()
  requests[0].receive({data:Buffer.from(delta('未完成'))})
  requests[0].success({statusCode:200})
  assert.equal(c.data.retryable,true)
  assert.equal(requests.length,1)
  c.retry()
  c.setData({profileId:'p2'})
  def.observers['scene, scope, profileId'].call(c)
  assert.equal(requests[1].aborted,true)
  requests[1].reply('旧档案')
  assert.deepEqual(c.data.messages,[])
  c.openPanel();c.composer.onInput(input('问题'));c.composer.submit()
  assert.match(requests[2].url,/ask\/stream$/)
  requests[2].receive({data:Buffer.from('event: error\ndata: {"code":"NOT_AUTHORIZED"}\n\n')})
  assert.match(c.data.notice,/重新选择/)
  assert.equal(requests.length,3)
})
test('短按、取消、收起、切页、迟到回调不发送，正常按住回填文字后手动发送一次',async t=>{
  const {c,requests,events,mount,tips}=setup(t)
  const now=Date.now
  let ms=1000
  Date.now=()=>ms
  t.after(()=>{Date.now=now})
  for(const op of ['short','cancel','hide','close']){
    def.pageLifetimes.show.call(c);c.openPanel();c.composer.startRecord(touch(1,100));await tick()
    assert.equal(c.data.recording,true)
    ms+=op==='short'?599:1000
    if(op==='cancel')c.composer.cancelRecord()
    else c.composer.stopRecord()
    if(op==='close')c.closePanel()
    if(op==='hide')def.pageLifetimes.hide.call(c)
    manager.fireStop({tempFilePath:'/tmp/voice.wav',duration:1200})
    await tick()
  }
  assert.equal(requests.length,0)
  c.openPanel();c.composer.onInput(input('未发文字'));c.composer.startRecord(touch(1,100));await tick()
  const other=mount({initialOpen:true})
  other.composer.startRecord(touch(1,100));await tick()
  assert.match(tips.at(-1),/上次录音/)
  ms+=800;c.composer.stopRecord()
  assert.equal(manager.lastOptions.format,'PCM')
  transcript='  怎么填写  '
  const stop={tempFilePath:'/tmp/voice.wav',duration:1200}
  manager.fireStop(stop);manager.fireStop(stop)
  await tick()
  assert.equal(requests.length,0)
  assert.equal(transcribeCalls.length,1)
  assert.equal(c.data.question,'未发文字怎么填写')
  c.composer.submit(); c.composer.submit()
  assert.equal(requests.length,1)
  assert.equal(requests[0].data.question,'未发文字怎么填写')
  assert.equal(events.filter(e=>e.name==='send').length,1)
})
test('拒绝麦克风、识别失败仍可打字',async t=>{
  const {c,requests,tips}=setup(t)
  c.openPanel();c.composer.startRecord(touch(1,100));await tick()
  manager.fireError({});assert.equal(tips.at(-1),'识别失败，请重试')
  wx.getSetting=o=>o.success({authSetting:{'scope.record':false}})
  c.composer.startRecord(touch(1,100));await tick()
  assert.match(tips.at(-1),/未授权/)
  c.composer.onInput(input('文字'));c.composer.submit()
  assert.equal(requests[0].data.question,'文字')
})
test('TTS 单实例串行、暂停继续不重设 src，长按不切开关，取消后迟到下载无效',t=>{
  const {c,audio,requests,downloads}=setup(t)
  c.openPanel()
  c.audio.add('第一条');c.audio.add('第二条')
  assert.equal(requests.length,1)
  requests[0].success({statusCode:200,data:{url}})
  downloads[0].success({statusCode:200,tempFilePath:'local.mp3'})
  assert.equal(audio.obeyMuteSwitch,false)
  assert.equal(audio.plays,1)
  audio.currentTime=4.5
  c.playback();assert.equal(audio.paused,1)
  c.playback();assert.equal(audio.plays,2)
  assert.equal(audio.currentTime,4.5)
  audio.ended()
  assert.equal(requests.length,2)
  requests[1].success({statusCode:200,data:{url}})
  c.soundStart();c.stopSound();c.toggleSound()
  assert.equal(c.data.ttsEnabled,true)
  downloads[1].success({statusCode:200,tempFilePath:'late.mp3'})
  assert.equal(audio.plays,2)
  c.audio.add('第三条')
  c.soundStart();c.toggleSound()
  assert.equal(c.data.ttsEnabled,false)
  requests[2].success({statusCode:200,data:{url}})
  assert.equal(downloads.length,2)
  def.lifetimes.detached.call(c)
  assert.equal(audio.created,1);assert.equal(audio.destroyed,1)
})
test('播报合成失败跳过，离页中止请求，销毁后不再播放',t=>{
  const {c,requests,audio}=setup(t)
  c.openPanel()
  c.audio.add('请求一');c.audio.add('请求二')
  requests[0].fail()
  assert.equal(requests[1].data.text,'请求二')
  def.pageLifetimes.hide.call(c)
  assert.ok(requests[1].aborted)
  assert.equal(audio.plays,0)
})

test('键盘缩短窗口时避免重复抬升，并保持原始位置和输入',t=>{
  const {c,info}=setup(t)
  c.openPanel()
  c.composer.onInput(input('之前的草稿'))
  c.keyboard(360)
  info.windowHeight=452
  def.pageLifetimes.resize.call(c)
  assert.equal(c.data.keyboard,0)
  assert.equal(c.data.question,'之前的草稿')
  assert.equal(storage.float_ball_pos,undefined)
})
test('关闭开关撤销在途语音，收起后授权弹窗迟到不发问题',async t=>{
  const {c,requests}=setup(t)
  c.openPanel()
  c.composer.startRecord(touch(1,100));await tick()
  prefs.setEnabled(false)
  manager.fireStop({tempFilePath:'/tmp/voice.wav',duration:1200})
  await tick()
  assert.equal(requests.length,0)
  prefs.setEnabled(true)
  c.openPanel()
  let confirm
  wx.showModal=opts=>{confirm=opts.success}
  c.composer.onInput(input('不要发送'));c.composer.submit()
  c.closePanel()
  c.openPanel()
  confirm({confirm:true})
  assert.equal(requests.length,0)
  assert.equal(c.data.question,'不要发送')
})
test('无分块回调时单次响应也严格校验结束事件',t=>{
  const {c,requests}=setup(t)
  c.openPanel()
  c.composer.onInput(input('输入'));c.composer.submit()
  requests[0].success({statusCode:200,data:Buffer.from(delta('回答')+end)})
  assert.equal(c.data.messages[1].content,'回答')
  assert.equal(c.data.messages[1].status,'done')
  assert.equal(requests.filter(r => r.url.endsWith('/ai/ask/stream')).length,1)
  assert.deepEqual(requests[1].data,{text:'回答'})
})

test('用户首次播放需要手势时保留文件，点击播放继续',t=>{
  const {c,requests,downloads,audio}=setup(t)
  c.openPanel()
  audio.play=()=>audio.error({errMsg:'permission requires gesture'})
  c.audio.add('语音')
  requests[0].success({statusCode:200,data:{url}})
  downloads[0].success({statusCode:200,tempFilePath:'test.mp3'})
  assert.equal(c.data.sound,'ready')
  audio.play=()=>audio.played()
  c.playback()
  assert.equal(c.data.sound,'playing')
})

const menu = (bar, key) => {
  bar.toggleMore()
  assert.equal(bar.data.moreOpen, true)
  bar.moreAction({ currentTarget: { dataset: { key } } })
  assert.equal(bar.data.moreOpen, false)
}
for (const expanded of [false, true]) {
  const label = expanded ? '放大' : '半屏'
  test(label+'：相机与菜单选图、取消、预览、删除、纯图和图文发送，页面栈不变',async t=>{
    const {c,host,requests,events}=setup(t)
    c.openPanel()
    if(expanded)c.toggleSize()
    const bar=c.composer
    const height=c.data.winH
    if (expanded) assert.equal(height,c.data.maxWinH)
    else assert.ok(height >= Math.ceil(c.bounds.screen/3) && height <= c.data.maxWinH)
    const opts=[], uploads=[]
    wx.chooseMedia=o=>opts.push(o)
    api.uploadAiImage=async path=>{uploads.push(path);return {id:'id-'+uploads.length}}
    bar.onInput(input('草稿'))
    bar.keyboardChange({detail:{height:370}})
    assert.equal(c.data.keyboard,370)
    assert.ok(c.data.winH+c.data.keyboard<=812)
    bar.keyboardChange({detail:{height:0}})
    bar.pickImage(); bar.pickImage()
    assert.equal(opts.length,1)
    const picker=opts.shift()
    assert.deepEqual(picker.sourceType,['camera','album'])
    assert.deepEqual(picker.mediaType,['image'])
    assert.deepEqual(picker.sizeType,['compressed'])
    assert.equal(picker.count,1)
    def.pageLifetimes.hide.call(c)
    bar.hide()
    assert.equal(c.data.open,true)
    await picker.success({tempFiles:[{tempFilePath:'photo.jpg',size:320}]})
    picker.complete()
    def.pageLifetimes.show.call(c)
    assert.equal(c.data.winH,height)
    assert.deepEqual(c.data.attachment,{id:'id-1',path:'photo.jpg'})
    assert.equal(requests.length,0)
    wx.previewImage=o=>{assert.equal(o.current,'photo.jpg');o.complete()}
    bar.previewImage({currentTarget:{dataset:{src:'photo.jpg'}}})
    bar.pickImage()
    const cancel=opts.shift()
    def.pageLifetimes.hide.call(c)
    def.pageLifetimes.show.call(c)
    cancel.fail({errMsg:'chooseMedia:fail cancel'});cancel.complete()
    assert.equal(c.data.question,'草稿')
    assert.equal(c.data.attachment.id,'id-1')
    c.toggleSize()
    assert.equal(c.data.expanded,!expanded)
    c.toggleSize()
    assert.equal(c.data.question,'草稿')
    assert.equal(c.data.attachment.id,'id-1')
    assert.equal(c.data.winH,height)
    assert.equal(c.data.open,true)
    bar.removeAttachment()
    assert.equal(c.data.attachment,null)
    bar.onInput(input(''))
    menu(bar,'camera')
    const again=opts.shift()
    await again.success({tempFiles:[{tempFilePath:'album.jpg'}]});again.complete()
    bar.submit();bar.submit()
    assert.deepEqual(requests[0].data,{profileId:'p1',question:'',imageId:'id-2'})
    requests[0].reply('识别完成')
    bar.onInput(input('说明'))
    bar.pickImage()
    const photo=opts.shift()
    await photo.success({tempFiles:[{tempFilePath:'last.jpg'}]});photo.complete()
    bar.submit(input('说明'));bar.submit()
    const questions=requests.filter(r => r.url.endsWith('/ai/ask/stream'))
    assert.equal(questions.length,2)
    assert.equal(questions[1].data.imageId,'id-3')
    assert.equal(questions[1].data.question,'说明')
    assert.equal(events.filter(e=>e.name==='send').length,2)
    assert.equal(c.data.open,true)
    assert.equal(c.data.expanded,expanded)
    assert.equal(host.scroll,123)
    assert.deepEqual(host.form,{medicine:'PRIVATE',qty:5})
    assert.equal(getCurrentPages()[0],host)
  })
  test(label+'：上滑取消、长按转写、手动发送、四项菜单的会话和计划入口',async t=>{
    const {c,requests,host}=setup(t)
    const now=Date.now; let ms=2000; Date.now=()=>ms
    t.after(()=>{Date.now=now})
    c.openPanel()
    if(expanded)c.toggleSize()
    const bar=c.composer
    const before=transcribeCalls.length
    bar.toggleVoice()
    bar.startRecord(touch(12,150));await tick()
    assert.equal(manager.lastOptions.duration,60000)
    bar.onRecordMove(touch(12,60));ms+=1000;bar.stopRecord()
    manager.fireStop();await tick()
    assert.equal(transcribeCalls.length,before)
    bar.toggleVoice()
    bar.startRecordFromBar(touch(12,130));await tick()
    ms+=1000;bar.stopRecord();manager.fireStop();manager.fireStop();await tick()
    assert.equal(transcribeCalls.length,before+1)
    assert.equal(c.data.question,transcript.trim())
    assert.equal(requests.length,0)
    bar.onInput(input('已核对'));bar.submit(input('已核对'));bar.submit()
    assert.equal(requests.length,1); requests[0].reply('第一轮')
    menu(bar,'new')
    assert.equal(c.data.messages.length,0)
    menu(bar,'history')
    assert.equal(c.data.historyOpen,true)
    await tick()
    assert.equal(c.data.history[0].title,'历史会话')
    const id=c.data.history[0].id
    c.openConversation({currentTarget:{dataset:{id}}})
    await tick()
    assert.equal(c.data.messages[1].content,'旧回复','历史消息来自后端会话')
    assert.equal(c.data.conversationId,'h1')
    assert.equal(c.data.historyOpen,false)
    assert.equal(c.data.expanded,expanded)
    menu(bar,'new')
    c.setData({profileId:'other'})
    def.observers['scene, scope, profileId'].call(c)
    c.openPanel();menu(bar,'history')
    await tick()
    assert.deepEqual(c.data.history,[],'按当前档案过滤历史会话')
    c.closeHistory()
    const urls=[]
    wx.navigateTo=o=>urls.push(o.url)
    menu(bar,'assistant')
    assert.deepEqual(urls,['/pages/plan-entry/plan-entry'])
    assert.equal(host.form.medicine,'PRIVATE')
  })
}
test('选图失败、超限和档案切换后的迟到上传都不带入问题',async t=>{
  const {c,requests,tips}=setup(t)
  c.openPanel()
  const bar=c.composer
  let picker,resolve
  wx.chooseMedia=o=>{picker=o}
  bar.pickImage()
  await picker.success({tempFiles:[{tempFilePath:'too-big',size:6300000}]})
  assert.match(tips.at(-1),/6MB/)
  api.uploadAiImage=async()=>{throw new Error('network')}
  bar.pickImage();await picker.success({tempFiles:[{tempFilePath:'error'}]})
  assert.match(tips.at(-1),/上传失败/)
  api.uploadAiImage=()=>new Promise(r=>{resolve=r})
  bar.pickImage()
  const late=picker.success({tempFiles:[{tempFilePath:'old'}]})
  await tick()
  c.setData({profileId:'p2'})
  def.observers['scene, scope, profileId'].call(c)
  resolve({id:'previous'});await late
  assert.equal(c.data.attachment,null)
  assert.equal(requests.length,0)
})

test('正在代录计划时只收起浮窗，智能问答中的浮窗交给原页切换，均不另建计划',t=>{
  const {mount,host,events}=setup(t)
  const plan=mount({scene:'PLAN',profileId:'family',initialOpen:true})
  menu(plan.composer,'assistant')
  assert.equal(plan.data.open,false)
  assert.equal(plan.data.profileId,'family')
  assert.deepEqual(host.form,{medicine:'PRIVATE',qty:5})
  const chat=mount({scene:'AI',initialOpen:true})
  menu(chat.composer,'assistant')
  assert.equal(chat.data.open,false)
  assert.equal(events.filter(e=>e.name==='planentry').length,1)
})
test('档案查图取消确认后保留草稿和附件，确认一次只发当前图片 ID，失败重试不带新图',t=>{
  const {c,requests}=setup(t)
  c.openPanel()
  c.onDraft({detail:{attachment:{id:'first',path:'local.png'},question:'核对图片'}})
  let confirm
  wx.showModal=o=>{confirm=o.success}
  c.composer.submit()
  confirm({confirm:false})
  assert.equal(requests.length,0)
  assert.equal(c.data.attachment.id,'first')
  c.composer.submit()
  confirm({confirm:true});confirm({confirm:true})
  assert.equal(requests.length,1)
  assert.deepEqual(requests[0].data,{imageId:'first',profileId:'p1',question:'核对图片'})
  requests[0].fail({errMsg:'network'})
  c.onDraft({detail:{attachment:{id:'second',path:'new.png'},question:'另一条'}})
  c.retry();confirm({confirm:true})
  assert.equal(requests[1].data.imageId,'first')
  assert.equal(c.data.attachment.id,'second')
  assert.equal(c.data.question,'另一条')
})
test('默认写历史并从 done 记录会话 ID，后续提问带上 conversationId 续聊',t=>{
  const {c,requests}=setup(t)
  c.openPanel()
  c.composer.onInput(input('第一问'));c.composer.submit()
  assert.deepEqual(requests[0].data,{question:'第一问',profileId:'p1'})
  requests[0].reply('第一答')
  assert.equal(c.conversationId,'test-id')
  assert.equal(c.data.conversationId,'test-id')
  c.composer.onInput(input('第二问'));c.composer.submit()
  const questions=requests.filter(r => r.url.endsWith('/ai/ask/stream'))
  assert.equal(questions.length,2)
  assert.deepEqual(questions[1].data,{question:'第二问',profileId:'p1',conversationId:'test-id'})
})

// 原生 movable-view 的 change 是相对 movable-area 的坐标，touch 使用视口坐标。
function dragBall(c,x,y) {
  c.startBall(touch(c.point.x,c.point.y))
  c.changeBall(change(x-c.bounds.minX,y-c.bounds.minY))
  c.endBall(touch(x,y))
}
function rect(c) {
  return {x:c.data.winX,y:c.data.winY,w:c.data.winW,h:c.data.winH}
}
function resize(c,edge,dx,dy) {
  c.handleStart({...touch(120,150),currentTarget:{dataset:{edge}}})
  c.handleMove(touch(120+dx,150+dy))
  c.handleEnd()
}

test('四个标签页与详情页共用屏幕坐标，只在当前页按胶囊、实测底栏和安全区限位', t=>{
  const {c,mount,host,info}=setup(t)
  const bar={data:{hidden:false}}
  host.getTabBar=()=>bar
  host.route='pages/home/home'
  wx.getMenuButtonBoundingClientRect=()=>({bottom:83})
  prefs.reportBar(bar,{width:375,height:812,top:688})
  assert.equal(c.bounds.tabBarTop,688)
  assert.ok(c.bounds.minY>=83)
  assert.ok(c.data.areaY+c.data.areaHeight<=688)
  dragBall(c,137,325)
  assert.deepEqual(storage.float_ball_pos,{x:137,y:325})
  for(const [route,scene] of [['reminders','REMINDERS'],['ai','AI'],['ai','PLAN'],['profile','ACCOUNT'],['profile-detail','PROFILE']]){
    host.route='pages/'+route+'/'+route
    info.screenTop=88
    info.windowHeight=724
    const page=mount({scene})
    assert.deepEqual(page.point,{x:137,y:237})
    assert.equal(page.bounds.tabBarTop,scene==='PROFILE'?690:622)
  }
  host.route='pages/plan-entry/plan-entry'
  const detail=mount({scene:'PLAN'})
  dragBall(detail,155,detail.bounds.maxY)
  const saved={...storage.float_ball_pos}
  assert.ok(saved.y+detail.data.ballSize<=778 && saved.y+detail.data.ballSize>710)
  info.windowHeight=812; info.screenTop=0; host.route='pages/home/home'
  def.pageLifetimes.show.call(c)
  assert.ok(c.data.y+c.data.ballSize<=688)
  assert.deepEqual(storage.float_ball_pos,saved)
  host.route='pages/plan-entry/plan-entry'
  info.windowHeight=724; info.screenTop=88
  def.pageLifetimes.show.call(detail)
  assert.equal(detail.data.y+88,saved.y)
  assert.deepEqual(storage.float_ball_pos,saved)
})

test('拖出再拖回不触发开关，不在原生拖动中回写，球不会跟着窗口改变',t=>{
  const {c,events,writes,mount}=setup(t)
  dragBall(c,112,310)
  const before=writes.length
  c.startBall(touch(120,320))
  c.changeBall(change(160,182))
  c.changeBall(change(c.data.nativeX,c.data.nativeY))
  assert.equal(writes.length,before)
  c.endBall({touches:[]})
  assert.equal(events.some(e=>e.name==='open'),false)
  c.openPanel()
  dragBall(c,109,238)
  assert.equal(c.data.open,true)
  const point=()=>[c.data.nativeX,c.data.nativeY,c.data.ballSize]
  const kept=point()
  c.toggleSize();c.toggleSize()
  resize(c,'tl',10,10)
  assert.deepEqual(point(),kept)
  c.startBall(touch(130,255))
  c.endBall({touches:[]})
  assert.equal(c.data.open,false)
  assert.deepEqual(point(),kept)
  const other=mount()
  c.openPanel();other.openPanel()
  prefs.setEnabled(false)
  assert.ok([c,other].every(p=>!p.data.enabled&&!p.data.open&&!p.data.mounted))
  prefs.setEnabled(true)
  assert.ok([c,other].every(p=>p.data.enabled&&!p.data.open))
  assert.deepEqual(point(),kept)
})

test('初次至少三分之一屏，六个热区可双向缩放，固定另一边或对角，保留会话和草稿',t=>{
  const {c,host}=setup(t)
  c.openPanel()
  const initial=rect(c)
  assert.ok(initial.h>=Math.ceil(c.bounds.screen/3))
  c.setData({messages:[{id:'1',role:'user',content:'已发送'}],question:'未发送'})
  const {x,y,w,h}=initial
  const targets={
    top:{x,y:y+8,w,h:h-8}, bottom:{x,y,w,h:h+8},
    tl:{x:x+8,y:y+8,w:w-8,h:h-8},bl:{x:x+8,y,w:w-8,h:h+8},br:{x,y,w:w+8,h:h+8},
    tr:{x,y:y+8,w:w+8,h:h-8}
  }
  assert.deepEqual(c.data.edges,Object.keys(targets))
  for(const edge of c.data.edges){
    resize(c,edge,8,8)
    assert.deepEqual(rect(c),targets[edge],edge)
    resize(c,edge,-8,-8)
    assert.deepEqual(rect(c),initial,edge)
  }
  resize(c,'br',-1000,-1000)
  assert.equal(c.data.winW,264)
  assert.equal(c.data.winH,224)
  const small=rect(c)
  c.keyboard(415)
  assert.ok(c.data.winY+c.data.winH<=812-415)
  c.keyboard(0)
  c.toggleSize();c.toggleSize()
  assert.deepEqual(rect(c),small)
  c.closePanel();c.openPanel()
  assert.equal(c.data.question,'未发送')
  assert.equal(c.data.messages[0].content,'已发送')
  assert.equal(host.form.qty,5)
  assert.equal(host.scroll,123)
  resize(c,'tl',-1000,-1000)
  resize(c,'br',1000,1000)
  assert.equal(c.data.winX,c.bounds.minX)
  assert.equal(c.data.winY,c.bounds.minY)
  assert.ok(c.data.winX+c.data.winW<=375)
  assert.ok(c.data.winY+c.data.winH<=c.bounds.tabBarTop)
})

test('右上角热区 tr：锚定左边和底边，可拉大缩小并在可用区域内限位',t=>{
  const {c}=setup(t)
  c.openPanel()
  const initial=rect(c)
  const bottom=initial.y+initial.h
  const g=c.windowBounds
  resize(c,'tr',24,30)
  assert.deepEqual(rect(c),{x:initial.x,y:initial.y+30,w:Math.min(initial.w+24,g.right-initial.x),h:initial.h-30})
  assert.equal(c.data.winY+c.data.winH,bottom,'底边保持不动')
  // 向左下拖过最小尺寸：宽高收敛到最小，左边和底边仍不动
  resize(c,'tr',-1000,1000)
  assert.equal(c.data.winW,264)
  assert.equal(c.data.winH,224)
  assert.equal(c.data.winX,initial.x)
  assert.equal(c.data.winY+c.data.winH,bottom)
  // 向右上拖到边界：左边不动，右边与上边贴到可用区域边界，不越界
  resize(c,'tr',1000,-1000)
  assert.equal(c.data.winX,initial.x)
  assert.equal(c.data.winX+c.data.winW,g.right)
  assert.equal(c.data.winY,g.minY)
  assert.ok(c.data.winY+c.data.winH<=g.tabBarTop)
})

test('小屏与横屏的首次窗口在安全区内，消息区有独立高度', t=>{
  const {info,mount}=setup(t)
  for(const [w,h,top,bottom] of [[320,568,64,568],[390,844,88,810],[430,932,99,898],[812,375,32,354]]){
    Object.assign(info,{windowWidth:w,screenHeight:h,windowHeight:h-top,screenTop:top,
      safeArea:{bottom,left:w>h?44:0,right:w>h?w-44:w}})
    const c=mount({scene:'PROFILE'})
    c.openPanel()
    const r=rect(c)
    assert.ok(r.h>=Math.ceil(h/3) && r.h>=224)
    assert.ok(r.x>=info.safeArea.left && r.x+r.w<=info.safeArea.right)
    assert.ok(r.y>=0 && r.y+r.h+top<=bottom)
  }
})

test('历史严格隔离档案，禁用无档案查询，拒绝其他档案详情与迟到回调',async t=>{
  const {c,mount}=setup(t)
  const old={...api}, calls=[]
  t.after(()=>Object.assign(api,old))
  api.listAiConversations=async profileId=>{
    calls.push(profileId)
    return [...historyRows,{id:'other',profileId:'p2'},{id:'missing'}]
  }
  const other=mount({scene:'SETTINGS',profileId:''})
  other.openPanel();other.openHistory()
  assert.deepEqual(calls,[])
  assert.equal(other.data.consult,false)
  c.openPanel();c.openHistory()
  await tick()
  assert.deepEqual(calls,['p1'])
  assert.deepEqual(c.data.history.map(h=>h.id),['h1'])
  const select=id=>c.openConversation({currentTarget:{dataset:{id}}})
  api.getAiConversation=async (id,profileId)=>{
    calls.push([id,profileId])
    return {...historyDetail,profileId:'p2'}
  }
  select('missing');select('h1'); await tick()
  assert.deepEqual(calls,['p1',['h1','p1']])
  assert.equal(c.data.messages.length,0)
  assert.ok(c.data.historyError)
  let resolve
  api.getAiConversation=()=>new Promise(done=>{resolve=done})
  select('h1');c.switchThread()
  resolve(historyDetail);await tick()
  assert.equal(c.data.historyOpen,false)
  assert.equal(c.data.messages.length,0)
  c.openHistory();await tick();select('h1')
  c.setData({profileId:'p2'});c.refresh();c.openPanel()
  resolve(historyDetail);await tick()
  assert.equal(c.data.messages.length,0)
  assert.equal(c.data.conversationId,'')
  c.openHistory();await tick()
  api.getAiConversation=async()=>{throw {status:403}}
  c.setData({profileId:'p1'});c.refresh();c.openPanel();c.openHistory();await tick()
  select('h1');await tick()
  assert.match(c.data.notice,/授权已失效/)
  assert.equal(c.data.historyOpen,false)
})

test('打开历史不播旧回复，新建保留后端会话，续聊带正确 ID', async t=>{
  const {c,requests}=setup(t)
  c.openPanel()
  async function restore(){
    c.openHistory();await tick()
    c.openConversation({currentTarget:{dataset:{id:'h1'}}})
    await tick()
    assert.equal(c.data.conversationId,'h1')
    assert.equal(c.data.messages[1].content,'旧回复')
    assert.equal(c.data.historyOpen,false)
  }
  await restore()
  c.switchThread()
  assert.equal(c.data.messages.length,0)
  assert.equal(c.data.conversationId,'')
  c.submit('新问题')
  assert.equal(requests[0].data.conversationId,undefined)
  requests[0].reply('新回答')
  await restore()
  assert.equal(requests.length,2)
  c.submit('继续提问')
  assert.equal(requests[2].data.conversationId,'h1')
  assert.equal(requests[2].data.profileId,'p1')
})

test('播报默认开，静音同步所有浮窗和设置，清队列并阻止静音期间的迟到回复', t=>{
  const {c,requests,downloads,audio,mount}=setup(t)
  const second=mount({scene:'REMINDERS'})
  const changes=[]
  const unsubscribe=prefs.subscribeSpeech(value=>changes.push(value))
  t.after(unsubscribe)
  assert.equal(c.data.ttsEnabled,true)
  c.openPanel()
  c.submit('请回答');requests[0].reply('第一条')
  requests[1].success({statusCode:200,data:{url}})
  downloads[0].success({statusCode:200,tempFilePath:'first.mp3'})
  assert.equal(audio.plays,1)
  c.submit('第二问');requests[2].reply('排队中')
  assert.equal(requests.length,3)
  c.toggleSound()
  assert.equal(storage.autoSpeakAi,false)
  assert.equal(second.data.ttsEnabled,false)
  assert.equal(audio.stops,1)
  assert.equal(mount().data.ttsEnabled,false)
  c.closePanel();c.openPanel()
  c.submit('静音中');requests[3].reply('只显示文字')
  assert.equal(c.data.messages.at(-1).content,'只显示文字')
  c.submit('静音中提问')
  c.toggleSound()
  requests[4].reply('恢复后才完成')
  audio.ended()
  assert.equal(requests.length,5)
  c.submit('恢复后提问');requests[5].reply('应朗读一次')
  assert.deepEqual(requests.filter(job=>job.url.endsWith('/mp3')).map(job=>job.data.text),['第一条','应朗读一次'])
  requests[6].fail()
  assert.equal(c.data.messages.at(-1).content,'应朗读一次')
  assert.equal(c.data.messages.at(-1).status,'done')
  assert.deepEqual(changes,[false,true])
  assert.equal(second.data.ttsEnabled,true)
  prefs.setAutoSpeak(false)
  assert.equal(c.data.ttsEnabled,false)
})

test('模拟器原生导航报告 screenTop=0 时仍与自定义首页对齐，快速松手不回弹',t=>{
  const {c,host,info,mount}=setup(t)
  Object.assign(info,{windowWidth:390,windowHeight:844,screenHeight:844,screenTop:0,statusBarHeight:47,safeArea:{top:47,bottom:810}})
  wx.getMenuButtonBoundingClientRect=()=>({top:51,bottom:83})
  c.position()
  const {x,y}=c.point
  c.startBall(touch(x,y));c.endBall(touch(143,365))
  assert.deepEqual(storage.float_ball_pos,{x:143,y:365})
  for(const height of [844,753]){
    info.windowHeight=height
    host.route='pages/reminders/reminders'
    const p=mount({scene:'REMINDERS'})
    assert.equal(p.data.y+91,365)
    assert.equal(p.data.x,143)
  }
})

test('悬浮窗头部、喇叭图标与段落长按菜单和 AI 助手页统一',()=>{
  const read=file=>fs.readFileSync(__dirname+'/'+root+file,'utf8')
  const xml=read('components/ai-float-ball/index.wxml')
  const css=read('components/ai-float-ball/index.wxss')
  // 左起：两横杠历史、方框铅笔新对话；中间居中药用问答；右侧蓝色喇叭与关闭
  assert.ok(xml.indexOf('catchtap="openHistory"') < xml.indexOf('catchtap="switchThread"'))
  assert.ok(xml.indexOf('catchtap="switchThread"') < xml.indexOf('>用药问答<'))
  assert.ok(xml.indexOf('>用药问答<') < xml.indexOf('catchtap="toggleSound"'))
  assert.ok(xml.indexOf('catchtap="toggleSound"') < xml.indexOf('catchtap="closePanel"'))
  assert.equal((xml.match(/class="menu-line"/g)||[]).length,2,'历史入口为两条横杠')
  assert.match(xml,/class="compose-icon"/,'新建对话使用方框铅笔图标')
  assert.match(xml,/class="speaker-icon \{\{ttsEnabled \? 'speaker-icon--on' : 'speaker-icon--off'\}\}"/)
  assert.doesNotMatch(xml,/🔊|🔇/,'喇叭不再使用系统 emoji')
  assert.doesNotMatch(xml,/class="lines"|class="plus"/,'旧三横杠/加号图标已移除')
  const decode=s=>Buffer.from(s.match(/base64,([^")]+)/)[1],'base64').toString()
  assert.match(decode(css.match(/\.speaker-icon--on\s*\{[^}]*\}/)[0]),/#2B7DE9/,'开启态用系统主色蓝')
  assert.match(decode(css.match(/\.speaker-icon--off\s*\{[^}]*\}/)[0]),/#aab0bc/)
  assert.match(css,/\.speaker-icon--off::after\s*\{[^}]*rotate\(-45deg\)/)
  // 段落长按菜单：四项内容与顺序、绝对定位在浮窗卡片内部
  const actions=[...xml.matchAll(/data-action="(\w+)"/g)].map(m=>m[1])
  assert.deepEqual(actions,['speak','copy','followup','select'])
  for(const label of ['朗读','复制','追问','选择文字']) assert.match(xml,new RegExp('>'+label+'<'))
  assert.match(xml,/bindlongpress="onParaLongPress"/)
  assert.match(xml,/class="para-mask"[^>]*bindtap="closeParaMenu"/)
  assert.match(css,/\.para-menu\s*\{[^}]*position: absolute[^}]*z-index: 9/)
  assert.match(css,/\.bubble-para--selecting/)
})

test('悬浮窗喇叭切换给出与 AI 助手页一致的提示',t=>{
  const {c,tips}=setup(t)
  c.openPanel()
  assert.equal(c.data.ttsEnabled,true)
  c.toggleSound()
  assert.equal(c.data.ttsEnabled,false)
  assert.equal(spots(tips),'已关闭自动朗读')
  c.toggleSound()
  assert.equal(c.data.ttsEnabled,true)
  assert.equal(spots(tips),'已开启自动朗读')
})
const spots = tips => tips[tips.length-1]

test('悬浮窗 AI 回复按段长按：朗读可重听、复制、追问、选择文字与边界夹取',async t=>{
  const {c,requests,audio,tips}=setup(t)
  c.openPanel()
  c.toggleSound() // 先关自动朗读，专注手动段落操作
  c.submit('怎么吃');requests[0].reply('第一段说明\n第二段说明\n第三段说明')
  const msg=c.data.messages[1]
  assert.equal(msg.role,'assistant')
  assert.deepEqual(msg.paragraphs.map(p=>p.text),['第一段说明','第二段说明','第三段说明'])
  const press=(index,x=120,y=200)=>c.onParaLongPress({currentTarget:{dataset:{id:msg.id,index}},touches:[{clientX:x,clientY:y}]})
  // 长按第二段：菜单落在浮窗内部，不超出卡片边界
  press(1, 5, 5)
  assert.equal(c.data.paraMenu.text,'第二段说明')
  assert.ok(c.data.paraMenu.left>=6 && c.data.paraMenu.top>=6)
  c.closeParaMenu()
  assert.equal(c.data.paraMenu,null)
  press(1)
  assert.ok(c.data.paraMenu.left>=6)
  assert.ok(c.data.paraMenu.left+192<=c.data.winW-6)
  assert.ok(c.data.paraMenu.top>=6)
  assert.ok(c.data.paraMenu.top+38<=c.data.winH-6)
  // 朗读：停掉旧播报并只读该段；再次长按朗读会重新从头播该段
  c.onParaMenuAction({currentTarget:{dataset:{action:'speak'}}})
  assert.equal(c.data.paraMenu,null)
  assert.equal(requests.length,2)
  assert.equal(requests[1].url.endsWith('/ai/reply-speech/mp3'),true)
  assert.deepEqual(requests[1].data,{text:'第二段说明'})
  press(1);c.onParaMenuAction({currentTarget:{dataset:{action:'speak'}}})
  assert.equal(requests[1].aborted,true,'重听前先中止上一次播报请求')
  assert.deepEqual(requests[2].data,{text:'第二段说明'})
  // 复制
  const copied=[]
  wx.setClipboardData=o=>{copied.push(o.data);o.success&&o.success()}
  press(0);c.onParaMenuAction({currentTarget:{dataset:{action:'copy'}}})
  assert.deepEqual(copied,['第一段说明'])
  assert.equal(c.data.paraMenu,null)
  // 追问：带引用填充输入框、关闭语音并停止播报
  press(2);c.onParaMenuAction({currentTarget:{dataset:{action:'followup'}}})
  assert.equal(c.data.question,'关于「第三段说明」，')
  assert.equal(c.data.voiceMode,false)
  assert.equal(requests[2].aborted,true,'引用追问时停止正在播报的段落')
  assert.equal(spots(tips),'已引用该段，请继续输入追问')
  // 选择文字：高亮该段；再次长按让给系统原生选择；轻点恢复
  press(0);c.onParaMenuAction({currentTarget:{dataset:{action:'select'}}})
  assert.equal(c.data.messages[1].selectingKey,'p0')
  assert.equal(spots(tips),'长按该段文字即可选择部分内容')
  press(0)
  assert.equal(c.data.paraMenu,null,'选择文字模式下长按不再弹自定义菜单')
  c.onParaTap({currentTarget:{dataset:{id:msg.id}}})
  assert.equal(c.data.messages[1].selectingKey,'')
  // 历史对话中的 AI 回复也能长按分段
  c.openHistory();await tick()
  c.openConversation({currentTarget:{dataset:{id:'h1'}}});await tick()
  const old=c.data.messages[1]
  assert.equal(old.role,'assistant')
  assert.equal(old.paragraphs[0].text,'旧回复')
  c.onParaLongPress({currentTarget:{dataset:{id:old.id,index:0}},touches:[{clientX:120,clientY:200}]})
  assert.equal(c.data.paraMenu.text,'旧回复')
})
