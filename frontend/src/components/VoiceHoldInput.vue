<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { showToast } from 'vant'
import { createSpeechInput } from '../utils/speechInput'

const props = defineProps({ disabled:Boolean, contextKey:String })
const emit = defineEmits(['result','busy'])
const phase = ref('idle'), transcript = ref(''), cancelling = ref(false)
const Recognition = window.SpeechRecognition || window.webkitSpeechRecognition
const supported = Boolean(Recognition)
let pointerId = null, startY = 0, keyHeld = false
const busy = computed(() => phase.value !== 'idle')
const controller = createSpeechInput({
  Recognition,
  onState: value => { phase.value = value.phase; transcript.value = value.text; emit('busy',value.phase !== 'idle') },
  onResult: text => { cancelling.value = false; emit('result',text) },
  onError: message => { cancelling.value = false; showToast({message,duration:3500}) }
})
const cancel = () => { pointerId = null; keyHeld = false; cancelling.value = false; controller.cancel() }
watch(() => [props.disabled,props.contextKey], cancel)
const start = () => {
  if (props.disabled || busy.value) return false
  if (!window.isSecureContext) { showToast('语音输入需要HTTPS安全连接或本机localhost，请改用系统键盘语音输入'); return false }
  cancelling.value = false
  return controller.start()
}
const pointerStart = event => {
  if (!event.isPrimary || (event.pointerType === 'mouse' && event.button !== 0)) return
  if (!start()) return
  pointerId = event.pointerId; startY = event.clientY
  try { event.currentTarget.setPointerCapture(pointerId) } catch { cancel() }
}
const pointerMove = event => {
  if (event.pointerId === pointerId) cancelling.value = startY - event.clientY > 65
}
const pointerEnd = event => {
  if (event.pointerId !== pointerId) return
  const discard = cancelling.value || startY - event.clientY > 65
  pointerId = null
  if (discard) { cancel(); showToast('已取消语音输入') }
  else controller.finish()
}
const keyStart = event => { if (!event.repeat && !keyHeld && start()) keyHeld = true }
const keyEnd = () => { if (keyHeld) { keyHeld = false; controller.finish() } }
const onVisibility = () => { if (document.hidden) cancel() }
document.addEventListener('visibilitychange',onVisibility)
window.addEventListener('blur',cancel)
onBeforeUnmount(() => { cancel(); document.removeEventListener('visibilitychange',onVisibility); window.removeEventListener('blur',cancel) })
const label = computed(() => phase.value === 'processing' ? '正在转成文字…' : cancelling.value ? '松开取消' : busy.value ? '松开转文字' : supported ? '按住 说话' : '此浏览器不支持语音')
</script>

<template>
  <div class="voice-input">
    <button type="button" class="voice-hold" :class="{'voice-hold--active':busy,'voice-hold--cancel':cancelling}" :disabled="disabled || phase==='processing'" :aria-label="label" :aria-busy="phase==='processing'" @pointerdown.prevent="pointerStart" @pointermove="pointerMove" @pointerup="pointerEnd" @pointercancel="cancel" @lostpointercapture="pointerId !== null && cancel()" @contextmenu.prevent @keydown.space.prevent="keyStart" @keyup.space.prevent="keyEnd" @keydown.enter.prevent="keyStart" @keyup.enter.prevent="keyEnd" @keydown.esc.prevent="cancel">{{ label }}</button>
    <Teleport to="body">
      <div v-if="busy" class="voice-feedback" :class="{'voice-feedback--cancel':cancelling}" role="status" aria-live="polite">
        <div class="voice-feedback-card">
          <div class="voice-wave" :class="{'voice-wave--moving':phase==='listening' && !cancelling}" aria-hidden="true"><i v-for="n in 9" :key="n" :style="{'--n':n}" /></div>
          <strong>{{ cancelling ? '松开手指，取消本次输入' : phase==='starting' ? '正在连接麦克风…' : phase==='processing' ? '正在整理识别结果…' : phase==='ready' ? '松开完成本次输入' : '正在聆听…' }}</strong>
          <p class="voice-transcript">{{ cancelling ? '本次语音内容不会填入输入框' : transcript || (phase==='starting' ? '首次使用请允许麦克风权限' : '请说出你想了解的用药问题') }}</p>
          <small>{{ cancelling ? '向下移回可继续' : '松开转文字 · 向上滑动取消 · 最长60秒' }}</small>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.voice-input { flex:1; min-width:0; display:flex; align-items:center; min-height:38px; }
.voice-hold { width:100%; min-height:38px; padding:7px 2px; border:0; border-radius:18px; background:transparent; color:#344b55; font:inherit; font-size:16px; font-weight:600; text-align:center; touch-action:none; user-select:none; -webkit-user-select:none; -webkit-touch-callout:none; cursor:pointer; }
.voice-hold--active { color:#167a65; background:#e3f7ee; }
.voice-hold--cancel { color:#c85865; background:#ffeef1; }
.voice-hold:disabled { opacity:.6; }
.voice-hold:focus-visible { outline:2px solid #1684e8; outline-offset:2px; }
.voice-feedback { position:fixed; inset:0; z-index:500; pointer-events:none; display:flex; align-items:center; justify-content:center; padding:30px; background:linear-gradient(0deg,#d7f4e980,transparent 70%); }
.voice-feedback-card { width:min(100%,360px); padding:28px 24px 23px; border:1px solid #fff; border-radius:26px; background:rgba(245,255,251,.97); color:#286d5d; box-shadow:0 16px 60px #143d4926; text-align:center; }
.voice-wave { display:flex; justify-content:center; align-items:center; gap:5px; height:46px; margin:4px 0 22px; }
.voice-wave i { width:5px; height:23px; border-radius:5px; background:#60b79e; }
.voice-wave i:nth-child(3n) { height:30px; }
.voice-wave i:nth-child(3n + 1) { height:16px; }
.voice-wave--moving i { animation:voice-pulse .85s ease-in-out infinite alternate; animation-delay:calc(var(--n) * -.1s); }
.voice-feedback strong { font-size:17px; font-weight:600; }
.voice-transcript { min-height:46px; max-height:140px; overflow:hidden; overflow-wrap:anywhere; color:#6e8c81; font-size:13px; line-height:1.8; margin:15px 0; }
.voice-feedback small { color:#91a49e; font-size:10px; }
.voice-feedback--cancel .voice-feedback-card { background:#fff5f7; color:#b65464; }
.voice-feedback--cancel .voice-wave i { background:#dc8996; }
@keyframes voice-pulse { from { transform:scaleY(.5); } to { transform:scaleY(1.3); } }
@media(prefers-reduced-motion:reduce) { .voice-wave--moving i { animation:none; } }
</style>
