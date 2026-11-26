<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { aiFloatingPreferences as prefs } from '../utils/aiFloatingPreferences'
import VoiceHoldInput from './VoiceHoldInput.vue'
import VoiceInputIcon from './VoiceInputIcon.vue'
import SendArrowIcon from './SendArrowIcon.vue'
import { askAi } from '../api/ai'
import { useAuthStore } from '../stores/auth'
import { useProfileStore } from '../stores/profile'
import { showToast } from 'vant'
import { createQuickAiSession } from '../utils/quickAiSession'
import { createAssistantSpeech } from '../utils/assistantSpeech'

const route=useRoute(), router=useRouter()
const auth=useAuthStore(),profiles=useProfileStore()
const opened=ref(false), expanded=ref(false), dragging=ref(false), ball=ref(null), panel=ref(null)
const draft=ref(''),messages=ref([]),sending=ref(false),voiceMode=ref(false),voiceBusy=ref(false),speaking=ref(false),failure=ref(''),speechHint=ref(''),list=ref(null)
const latestAnswer=computed(()=>[...messages.value].reverse().find(item=>item.role==='ASSISTANT')?.content || '')
let lastQuestion=''
const scroll=async()=>{await nextTick();if(list.value)list.value.scrollTop=list.value.scrollHeight}
const reader=createAssistantSpeech({synthesis:window.speechSynthesis,Utterance:window.SpeechSynthesisUtterance,onState:value=>{speaking.value=value},onError:message=>{speechHint.value=message}})
const say=text=>{speechHint.value='';if(prefs.muted){showToast('请先取消静音，再朗读回答');return}if(voiceBusy.value){showToast('请先完成语音输入，再朗读回答');return}reader.speak(text)}
const session=createQuickAiSession({
  ask:askAi,getContext:()=>({userId:auth.user?.id,profileId:profiles.fromDemo ? undefined : auth.profileId,token:auth.token}),
  onSending:value=>{sending.value=value},
  onReply:result=>{messages.value.push({role:'ASSISTANT',content:result.answer,citations:result.citations || [],refusal:result.refusal});if(messages.value.length>20)messages.value.splice(0,messages.value.length-20);scroll();if(opened.value && !prefs.muted && !document.hidden)say(result.answer)},
  onError:()=>{failure.value='暂时无法回答，请稍后重试。';scroll()}
})
const cancelPending=()=>{if(sending.value)failure.value='本次请求已取消，可重新发送。';session.cancel()}
const newConversation=()=>{session.reset();reader.stop();messages.value=[];draft.value='';lastQuestion='';failure.value='';speechHint.value='';voiceMode.value=false}
watch(()=>[auth.user?.id,auth.profileId,auth.token],newConversation)
watch(()=>prefs.muted,value=>{if(value){reader.stop();speechHint.value=''}})
watch(voiceBusy,value=>{if(value)reader.stop()})
watch(opened,value=>{if(!value){expanded.value=false;voiceMode.value=false;cancelPending();reader.stop()}})
/* 展开/还原只改变面板尺寸；切换后把最新回答滚进视野，否则大面板里会停在旧位置 */
watch(expanded,value=>{if(value)scroll()})
const mute=()=>{speechHint.value='';prefs.muted=!prefs.muted;if(!prefs.muted && latestAnswer.value)say(latestAnswer.value)}
const submit=async(text=draft.value)=>{
  const question=String(text).trim()
  if(!question || sending.value || voiceBusy.value)return
  if(question.length>2000){showToast('问题请控制在2000字以内');return}
  reader.stop();failure.value='';speechHint.value='';lastQuestion=question;draft.value='';voiceMode.value=false
  messages.value.push({role:'USER',content:question});scroll();await session.send(question)
}
const voiceResult=text=>{const combined=[draft.value.trim(),text.trim()].filter(Boolean).join(' ');draft.value=combined.slice(0,2000);voiceMode.value=false;showToast(combined.length>2000 ? '文字已达2000字，请核对后发送' : '语音已转文字，请核对后发送')}
const onEnter=event=>{if(event.isComposing || event.shiftKey)return;event.preventDefault();submit()}
const onVisibility=()=>{if(document.hidden){reader.stop();cancelPending();voiceMode.value=false}}
const x=ref(0),y=ref(0),view=ref({width:window.innerWidth,height:window.innerHeight,top:0})
const size=50, gap=12
let pointer=null, moved=false, dragClickUntil=0
const bounds=computed(()=>{
  const v=view.value
  const left=v.width>=1024 ? 228 : gap
  return {left,right:Math.max(left,v.width-size-gap),top:v.top+78,bottom:Math.max(v.top+78,v.top+v.height-size-(v.width>=1024 ? 28 : 108))}
})
const clamp=(v,min,max)=>Math.min(max,Math.max(min,v))
const place=()=>{const b=bounds.value;x.value=prefs.edge==='left' ? b.left : b.right;y.value=b.top+prefs.ratio*(b.bottom-b.top)}
const resize=()=>{const vv=window.visualViewport;view.value={width:vv?.width || window.innerWidth,height:vv?.height || window.innerHeight,top:vv?.offsetTop || 0};if(!dragging.value) place()}
watch(()=>[prefs.edge,prefs.ratio],()=>{if(!dragging.value)place()})
watch(()=>route.fullPath,()=>{opened.value=false})
onMounted(()=>{resize();window.addEventListener('resize',resize);window.visualViewport?.addEventListener('resize',resize);window.visualViewport?.addEventListener('scroll',resize);document.addEventListener('visibilitychange',onVisibility)})
onBeforeUnmount(()=>{session.cancel();reader.stop();window.removeEventListener('resize',resize);window.visualViewport?.removeEventListener('resize',resize);window.visualViewport?.removeEventListener('scroll',resize);document.removeEventListener('visibilitychange',onVisibility)})
const savePosition=()=>{const b=bounds.value;prefs.edge=x.value-b.left<=b.right-x.value ? 'left' : 'right';prefs.ratio=b.bottom===b.top ? 0 : clamp((y.value-b.top)/(b.bottom-b.top),0,1);place()}
const down=event=>{
  if(!event.isPrimary || (event.pointerType==='mouse' && event.button!==0))return
  pointer={id:event.pointerId,startX:event.clientX,startY:event.clientY,x:x.value,y:y.value};moved=false
  try {event.currentTarget.setPointerCapture(event.pointerId)} catch {pointer=null}
}
const move=event=>{
  if(!pointer || event.pointerId!==pointer.id)return
  const dx=event.clientX-pointer.startX,dy=event.clientY-pointer.startY
  if(!moved && Math.hypot(dx,dy)<6)return
  moved=true;dragging.value=true;opened.value=false
  const b=bounds.value;x.value=clamp(pointer.x+dx,b.left,b.right);y.value=clamp(pointer.y+dy,b.top,b.bottom)
}
const end=event=>{
  if(!pointer || event.pointerId!==pointer.id)return
  const wasMoved=moved;pointer=null;dragging.value=false
  if(wasMoved){dragClickUntil=Date.now()+350;savePosition()}
}
const toggle=async()=>{
  if(Date.now()<dragClickUntil)return
  opened.value=!opened.value
  if(opened.value){await nextTick();panel.value?.querySelector('button')?.focus();scroll()}
}
const close=()=>{opened.value=false;expanded.value=false;nextTick(()=>ball.value?.focus())}
/** 展开成近全屏面板 / 还原成浮球旁的小窗；面板位置仍由 panelStyle 统一计算 */
const toggleExpanded=async()=>{expanded.value=!expanded.value;await nextTick();scroll();panel.value?.querySelector('.quick-expand')?.focus()}
const go=path=>{opened.value=false;router.push(path)}
const keyMove=event=>{
  if(!['ArrowUp','ArrowDown','ArrowLeft','ArrowRight'].includes(event.key))return
  event.preventDefault();opened.value=false
  if(event.key==='ArrowLeft')prefs.edge='left'
  else if(event.key==='ArrowRight')prefs.edge='right'
  else prefs.ratio=clamp(prefs.ratio+(event.key==='ArrowUp' ? -.05 : .05),0,1)
  place()
}
const panelStyle=computed(()=>{
  const v=view.value
  /*
   * 展开态不在这里算几何：底部必须让开悬浮导航栏（tabbar 的 z-index 更高，
   * 直接铺到视口底部会把输入框压在导航下面）。这段让位距离依赖
   * --app-tabbar-height / --app-tabbar-gap / safe-area，交给 CSS 的
   * .is-expanded 用 calc 处理，长者模式放大导航时也能自动跟随。
   */
  if(expanded.value) return {}
  const width=Math.min(340,v.width-24)
  const above=y.value-v.top-24,below=v.top+v.height-y.value-size-24-(v.width>=1024 ? 0 : 88)
  const height=Math.min(420,v.height-24,Math.max(220,above,below))
  const left=clamp(prefs.edge==='left' ? x.value : x.value+size-width,12,Math.max(12,v.width-width-12))
  const top=clamp(above>=below ? y.value-height-12 : y.value+size+12,v.top+12,Math.max(v.top+12,v.top+v.height-height-12))
  return {left:left+'px',top:top+'px',width:width+'px',height:height+'px'}
})
</script>

<template>
  <Teleport to="body">
    <!-- 展开后不再挂透明遮罩：面板几乎铺满视口，边缘的点击只会变成误触关闭 -->
    <button v-if="opened && !expanded" type="button" class="ai-ball-dismiss" aria-label="关闭AI快捷问答" @click="close" />
    <section v-if="opened" ref="panel" class="ai-ball-panel" :class="{'is-expanded':expanded}" :style="panelStyle" role="dialog" aria-label="AI快捷问答" @keydown.esc.stop.prevent="close">
      <header class="quick-header"><div><strong>AI 快捷问答</strong><small>{{profiles.current?.displayName || '当前账号'}} · 只读查询</small></div><button type="button" aria-label="新建快捷对话" :disabled="sending || voiceBusy" @click="newConversation"><van-icon name="edit"/></button><button type="button" :aria-label="prefs.muted ? '取消悬浮球静音' : '开启悬浮球静音'" :aria-pressed="prefs.muted" :class="{'is-muted':prefs.muted}" @click="mute"><svg class="quick-audio-icon" viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="m11 5-5 4H3v6h3l5 4V5Z"/><path v-if="prefs.muted" d="m16 9 5 6m0-6-5 6"/><path v-else d="M15 8a5 5 0 0 1 0 8m3-11a9 9 0 0 1 0 14"/></svg></button><button type="button" class="quick-expand" :aria-label="expanded ? '还原快捷问答' : '展开快捷问答'" :aria-pressed="expanded" :title="expanded ? '还原' : '展开'" @click="toggleExpanded"><svg class="quick-expand-icon" viewBox="0 0 24 24" fill="none" aria-hidden="true"><path v-if="expanded" d="M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5"/><path v-else d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"/></svg></button><button type="button" aria-label="收起快捷问答" @click="close"><van-icon name="cross" /></button></header>
      <div ref="list" class="quick-messages" aria-live="polite" :aria-busy="sending">
        <div v-if="!messages.length" class="quick-welcome"><span><van-icon name="chat-o"/></span><strong>想查什么，直接问我</strong><p>文字输入或按住说话，<br/>帮你查询用药安排、记录与来源。</p></div>
        <article v-for="(message,index) in messages" :key="index" class="quick-message" :class="{'quick-message--user':message.role==='USER'}"><p>{{message.content}}</p><template v-if="message.role==='ASSISTANT'"><div class="quick-answer-actions"><span>AI回答 · 请核对</span><button type="button" aria-label="朗读此回答" :disabled="voiceBusy" @click="say(message.content)"><van-icon name="volume-o"/> 朗读</button></div><details v-if="message.citations?.length"><summary>引用来源 · {{message.citations.length}} 项</summary><p v-for="(citation,i) in message.citations" :key="i">{{citation.sourceTitle}}<br/>{{citation.excerpt}}</p></details></template></article>
        <p v-if="sending" class="quick-status"><van-loading size="13px"/> 正在查阅已授权资料…</p>
        <div v-if="failure" class="quick-error" role="alert">{{failure}}<button type="button" :disabled="sending || voiceBusy" @click="submit(lastQuestion)">重试</button></div>
      </div>
      <div v-if="speaking || speechHint" class="quick-speech-status"><span>{{speaking ? '正在朗读回答…' : speechHint}}</span><button v-if="speaking" type="button" aria-label="停止朗读" @click="reader.stop()">停止</button></div>
      <div class="quick-input"><VoiceHoldInput v-if="voiceMode" :disabled="sending" :context-key="`${auth.user?.id}:${auth.profileId}`" @result="voiceResult" @busy="voiceBusy=$event"/><textarea v-else v-model="draft" aria-label="悬浮球文字输入" placeholder="输入想查询的用药问题…" rows="1" maxlength="2000" autocomplete="off" :disabled="sending" @keydown.enter="onEnter"/><button type="button" class="quick-input-mode" :aria-label="voiceMode ? '切换悬浮球文字输入' : '切换悬浮球语音输入'" :disabled="sending" @click="voiceMode=!voiceMode"><svg v-if="voiceMode" viewBox="0 0 24 24" fill="none" aria-hidden="true"><rect x="2" y="5" width="20" height="14" rx="3"/><path d="M5 9h2m3 0h2m3 0h2m-12 3h2m3 0h2m3 0h4M7 15h10"/></svg><VoiceInputIcon v-else/></button><button v-if="!voiceMode" type="button" class="quick-send" aria-label="发送快捷问题" :disabled="sending || voiceBusy || !draft.trim()" @click="submit()"><SendArrowIcon/></button></div>
      <footer><span>{{voiceMode ? '松开转文字 · 上滑取消 · 核对后发送' : prefs.muted ? '已静音 · 仍显示文字回答' : '文字回答 + 语音播报'}}</span><button type="button" aria-label="悬浮球设置" @click="go('/settings')"><van-icon name="setting-o"/></button></footer>
    </section>
    <!-- 展开时收起悬浮球：此时它已被大面板盖住，留着只会在边缘露出半截 -->
    <button v-show="!expanded" ref="ball" type="button" class="ai-floating-ball" :class="{'is-dragging':dragging,'is-open':opened}" :style="{left:x+'px',top:y+'px'}" :aria-label="opened ? '收起AI助手' : '打开AI助手'" :aria-expanded="opened" aria-haspopup="dialog" title="AI助手：点击打开，拖动调整位置" @pointerdown="down" @pointermove="move" @pointerup="end" @pointercancel="end" @lostpointercapture="pointer && end($event)" @click="toggle" @keydown="keyMove" @keydown.esc.stop.prevent="close" @contextmenu.prevent>
      <svg viewBox="0 0 26 23" fill="none" aria-hidden="true"><path d="M21 10.5c0 4.7-4.2 8.5-9.3 8.5-1.2 0-2.4-.2-3.5-.6L3 20l1.7-4.2A8 8 0 0 1 2.5 10.5C2.5 5.8 6.6 2 11.7 2S21 5.8 21 10.5Z" stroke="currentColor" stroke-width="1.5" stroke-linejoin="round"/><path d="M23 1v5m-2.5-2.5h5" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/><circle cx="8" cy="10.5" r="1" fill="currentColor"/><circle cx="12" cy="10.5" r="1" fill="currentColor"/><circle cx="16" cy="10.5" r="1" fill="currentColor"/></svg><span>AI</span>
    </button>
  </Teleport>
</template>

<style scoped>
.ai-floating-ball { position:fixed; z-index:46; width:50px; height:50px; padding:7px 8px 5px; border:1px solid #ffffffb3; border-radius:50%; background:linear-gradient(145deg,#57baa9,#318bc7); color:white; box-shadow:0 5px 18px #275c7033,0 1px 3px #fff9 inset; display:flex; flex-direction:column; align-items:center; justify-content:center; gap:1px; cursor:grab; touch-action:none; user-select:none; -webkit-user-select:none; -webkit-touch-callout:none; transition:box-shadow .15s; }
.ai-floating-ball svg { width:25px; height:23px; }
.ai-floating-ball > span { font-size:9px; font-weight:700; letter-spacing:1px; line-height:11px; }
.ai-floating-ball.is-dragging { cursor:grabbing; box-shadow:0 8px 24px #285e7655; }
.ai-floating-ball.is-open { background:linear-gradient(145deg,#439b8c,#2375ae); }
.ai-floating-ball:focus-visible,.ai-ball-panel button:focus-visible { outline:2px solid #1684e8; outline-offset:3px; }
.ai-ball-dismiss { position:fixed; inset:0; z-index:44; border:0; background:transparent; cursor:default; }
.ai-ball-panel { position:fixed; z-index:48; display:flex; flex-direction:column; padding:12px; background:#fffffffa; border:1px solid #e8eeef; border-radius:23px; box-shadow:0 12px 45px #21495c24; backdrop-filter:blur(18px); }
.ai-ball-panel header { display:flex; align-items:center; justify-content:space-between; gap:3px; padding:2px 3px 11px; font-size:12px; color:#8a9da4; border-bottom:1px solid #edf2f3; }
.ai-ball-panel button { border:0; background:transparent; font:inherit; cursor:pointer; }
.ai-ball-panel header button { display:grid; place-items:center; width:25px; height:25px; padding:0; color:#96a7ac; font-size:16px; }
.quick-expand-icon { width:17px; height:17px; stroke:currentColor; stroke-width:1.7; stroke-linecap:round; stroke-linejoin:round; }
/*
 * 展开态：近全屏的大面板。
 *
 * 底部不能让到视口边缘：悬浮导航栏固定在底部且 z-index 更高，
 * 面板铺下去会把输入框压在导航下面。这里按导航高度 + 间隙 + 安全区留出空间，
 * 与页面里固定输入条的让位公式保持一致；长者模式导航变高时也自动跟随。
 */
.ai-ball-panel.is-expanded {
  top: calc(12px + env(safe-area-inset-top));
  bottom: calc(var(--app-tabbar-height) + var(--app-tabbar-gap) + env(safe-area-inset-bottom) + 12px);
  left: 50%;
  width: min(560px, calc(100% - 24px));
  height: auto;
  transform: translateX(-50%);
  border-radius: 18px;
  box-shadow: 0 18px 60px #21495c33;
}
.ai-ball-panel.is-expanded .quick-messages { padding:16px 4px 14px; }
/* 桌面端没有底部导航，展开时铺满可用高度并垂直居中 */
@media (min-width: 1024px) {
  .ai-ball-panel.is-expanded {
    top: max(12px, calc(50% - 360px));
    bottom: auto;
    height: min(720px, calc(100vh - 24px));
  }
}
.quick-header > div { flex:1; min-width:0; display:flex; flex-direction:column; gap:5px; }
.quick-header strong { color:#3c6572; font-size:13px; font-weight:600; }
.quick-header small { color:#a1b0b6; font-size:9px; white-space:nowrap; text-overflow:ellipsis; overflow:hidden; }
.quick-header button { flex:none; }
.quick-header button.is-muted { color:#bd9a65; background:#fff6e8; border-radius:50%; }
.quick-audio-icon { width:18px; height:18px; stroke:currentColor; stroke-width:1.6; stroke-linecap:round; stroke-linejoin:round; }
.quick-messages { flex:1; min-height:0; display:flex; flex-direction:column; gap:11px; overflow-y:auto; overscroll-behavior:contain; padding:14px 2px 12px; scrollbar-width:thin; }
.quick-welcome { margin:auto; text-align:center; padding:12px 5px; }
.quick-welcome > span { display:grid; place-items:center; width:40px; height:40px; border-radius:14px; margin:0 auto 13px; color:#63a69a; background:#ebf7f4; font-size:24px; }
.quick-welcome strong { color:#54747b; font-size:14px; font-weight:500; }
.quick-welcome p { margin:9px 0 0; color:#9caeb3; font-size:11px; line-height:1.8; }
.quick-message { flex:none; align-self:flex-start; max-width:100%; border:1px solid #eaf0f1; border-radius:5px 15px 15px; background:#f8fbfc; padding:10px 11px; }
.quick-message > p { margin:0; white-space:pre-wrap; overflow-wrap:anywhere; color:#52707a; font-size:12px; line-height:1.8; }
.quick-message--user { align-self:flex-end; max-width:90%; border-color:#dceee9; background:#edf7f2; border-radius:15px 15px 5px; }
.quick-answer-actions { display:flex; align-items:center; justify-content:space-between; gap:10px; margin-top:9px; font-size:9px; color:#9aafb6; }
.quick-answer-actions button { display:flex; align-items:center; gap:3px; color:#81a0a9; font-size:10px; }
.quick-message details { margin-top:8px; padding-top:8px; border-top:1px solid #e6eef0; font-size:10px; color:#8ba5ae; }
.quick-message summary { cursor:pointer; }
.quick-message details p { max-height:120px; overflow:auto; white-space:pre-wrap; line-height:1.8; }
.quick-status { display:flex; gap:7px; align-items:center; color:#96a9b0; font-size:11px; }
.quick-error { flex:none; padding:9px; border-radius:10px; background:#fff7ee; color:#ae8c66; font-size:11px; line-height:1.8; }
.quick-error button { margin-left:8px; color:#487d92; font-size:11px; }
.quick-speech-status { flex:none; display:flex; align-items:center; justify-content:space-between; gap:5px; padding:5px 3px; color:#98aeb6; font-size:9px; line-height:1.6; }
.quick-speech-status button { color:#6d98a6; white-space:nowrap; }
.quick-input { display:flex; align-items:center; flex:none; min-height:44px; gap:4px; padding:4px 5px 4px 10px; border:1px solid #e4ecee; border-radius:20px; background:#f7fafb; }
.quick-input textarea { flex:1; min-width:0; max-height:74px; resize:none; padding:6px 0; border:0; outline:0; background:transparent; color:#426775; font:inherit; font-size:12px; line-height:20px; }
.quick-input textarea::placeholder { color:#a5b5bb; }
.quick-input:focus-within { border-color:#8fc4ce; }
.quick-input-mode { flex:none; width:27px; height:30px; display:grid; place-items:center; padding:2px; color:#729ba8; }
.quick-input-mode svg { width:20px; height:20px; stroke:currentColor; stroke-width:1.6; stroke-linecap:round; stroke-linejoin:round; }
.ai-ball-panel .quick-send { flex:none; display:grid; place-items:center; width:29px; height:29px; padding:0; border-radius:50%; color:white; background:#08b978; font-size:18px; transition:background-color .18s ease; }
.ai-ball-panel button:disabled { opacity:.4; cursor:default; }
.ai-ball-panel footer { flex:none; display:flex; align-items:center; justify-content:space-between; padding:7px 3px 0; gap:3px; font-size:9px; color:#9aadb4; }
.ai-ball-panel footer button { display:grid; place-items:center; width:20px; height:18px; color:#9aadb4; font-size:13px; }
.quick-input :deep(.voice-hold) { font-size:13px; min-height:30px; padding:2px 0; }
@media(prefers-reduced-motion:reduce) { .ai-floating-ball { transition:none; } }
</style>

<style scoped>
.quick-send svg { width:19px; height:19px; }
.ai-ball-panel .quick-send:disabled { background:#dcebe5; color:white; opacity:1; cursor:not-allowed; }
.ai-ball-panel .quick-send:not(:disabled):hover { background:#009e65; }
.quick-send:focus-visible { outline:2px solid #08b978; outline-offset:3px; }
</style>
