<script setup>
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { showToast } from 'vant'

/**
 * note / privacy：不同入口的提示文案。
 * 计划录入是"拍完进识别页"，问答是"拍完挂到输入条"——流程不同，提示必须分开，
 * 否则用户在问答里拍完照会去找一个不存在的"识别页"。
 */
const props = defineProps({ show: Boolean, note: String, privacy: String })
const emit = defineEmits(['update:show', 'select'])
const video = ref(null), gallery = ref(null), streamReady = ref(false), busy = ref(false)
const errorText = ref(''), preview = ref(''), facing = ref('environment'), torch = ref(false), torchSupported = ref(false)
let stream = null, selectedFile = null, generation = 0
const stop = () => {
  generation++
  stream?.getTracks().forEach(track => track.stop())
  stream = null; streamReady.value = false; torch.value = false; torchSupported.value = false
}
const clearPreview = () => {
  if (preview.value) URL.revokeObjectURL(preview.value)
  preview.value = ''; selectedFile = null
}
const start = async () => {
  stop(); errorText.value = ''; busy.value = true
  const current = generation
  try {
    if (!navigator.mediaDevices?.getUserMedia) throw new Error('UNSUPPORTED')
    const media = await navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: facing.value }, width: { ideal: 1600 }, height: { ideal: 1200 } }, audio: false })
    if (current !== generation || !props.show) { media.getTracks().forEach(t => t.stop()); return }
    stream = media
    await nextTick()
    video.value.srcObject = media
    await video.value.play()
    if (current !== generation) return
    streamReady.value = true
    torchSupported.value = Boolean(media.getVideoTracks()[0]?.getCapabilities?.().torch)
  } catch (error) {
    if (current !== generation) return
    stop()
    errorText.value = error.name === 'NotAllowedError' ? '相机权限未开启，可允许访问相机或从相册选择图片。' : '当前无法打开相机，请从相册选择图片，或使用支持相机的手机浏览器。'
  } finally { if (current === generation || !stream) busy.value = false }
}
watch(() => props.show, async (show) => {
  if (show) { clearPreview(); await nextTick(); start() }
  else { stop(); clearPreview() }
})
onBeforeUnmount(() => { stop(); clearPreview() })
const close = () => emit('update:show', false)
const choose = (file) => {
  if (!file) return
  if (!['image/jpeg','image/png','image/webp'].includes(file.type) || file.size > 6 * 1024 * 1024) return showToast('请选择6MB以内的JPG、PNG或WEBP图片')
  clearPreview(); selectedFile = file; preview.value = URL.createObjectURL(file); stop()
}
const pick = event => { choose(event.target.files?.[0]); event.target.value = '' }
const capture = async () => {
  if (!streamReady.value || busy.value) return
  const current = generation
  const canvas = document.createElement('canvas'), source = video.value
  if (!source?.videoWidth) return
  canvas.width = source.videoWidth; canvas.height = source.videoHeight
  canvas.getContext('2d').drawImage(source, 0, 0)
  busy.value = true
  try {
    const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', .9))
    if (blob && props.show && current === generation) choose(new File([blob], '用药资料.jpg', { type:'image/jpeg' }))
  } finally { busy.value = false }
}
const flip = () => { facing.value = facing.value === 'environment' ? 'user' : 'environment'; start() }
const toggleTorch = async () => {
  try { await stream?.getVideoTracks()[0]?.applyConstraints({ advanced: [{ torch: !torch.value }] }); torch.value = !torch.value }
  catch { showToast('当前设备无法切换补光灯') }
}
const confirm = () => { if (selectedFile) { emit('select', selectedFile); close() } }
const retake = () => { clearPreview(); start() }
</script>

<template>
  <van-popup :show="show" teleport="body" :style="{width:'100%',height:'100%',background:'#080a0d'}" @update:show="emit('update:show',$event)">
    <section class="scanner" role="dialog" aria-modal="true" aria-labelledby="scanner-title">
      <header class="scanner-header"><button type="button" aria-label="关闭扫描" @click="close"><van-icon name="cross" /></button><h2 id="scanner-title">扫描用药资料</h2><button type="button" :aria-label="torch ? '关闭补光灯' : '开启补光灯'" :disabled="!torchSupported || Boolean(preview)" :class="{active:torch}" @click="toggleTorch"><van-icon name="fire-o" /></button></header>
      <div class="scanner-view">
        <video v-show="!preview" ref="video" autoplay playsinline muted aria-label="相机预览" />
        <img v-if="preview" :src="preview" alt="待识别的用药资料" />
        <div v-if="!preview && !streamReady" class="scanner-empty"><van-icon name="photograph" /><p>{{ busy ? '正在打开相机…' : errorText }}</p><button v-if="!busy" type="button" @click="start">重新打开相机</button></div>
        <div v-if="!preview && streamReady" class="scanner-guide" aria-hidden="true"><i/><i/><i/><i/></div>
        <p class="scanner-label">{{ preview ? '请确认文字清晰、内容完整' : '药盒 · 药袋 · 医嘱 · 用药纸条' }}</p>
      </div>
      <p class="scanner-note">{{ note || (preview ? '下一步进入识别页，核对后再保存用药计划' : '将文字放入取景框，保持光线充足') }}</p>
      <div class="scanner-actions">
        <template v-if="!preview"><button class="scanner-side" type="button" aria-label="从相册选择" @click="gallery.click()"><van-icon name="photo-o" /><span>相册</span></button><button type="button" class="scanner-shutter" aria-label="拍摄用药资料" :disabled="!streamReady || busy" @click="capture"><span /></button><button class="scanner-side" type="button" aria-label="切换摄像头" :disabled="busy || !streamReady" @click="flip"><van-icon name="replay" /><span>翻转</span></button></template>
        <template v-else><button type="button" class="scanner-retake" @click="retake">重新拍摄</button><button type="button" class="scanner-confirm" @click="confirm">使用图片 <van-icon name="arrow" /></button></template>
      </div>
      <input ref="gallery" type="file" accept="image/jpeg,image/png,image/webp" aria-label="选择用药资料图片" hidden @change="pick" />
      <p class="scanner-privacy">{{ privacy || '图片将在你确认后进入识别页' }}</p>
    </section>
  </van-popup>
</template>

<style scoped>
.scanner { height:100%; display:flex; flex-direction:column; padding:16px 18px calc(18px + env(safe-area-inset-bottom)); color:#fff; max-width:900px; margin:auto; }
.scanner button { border:0; font:inherit; cursor:pointer; color:inherit; }
.scanner button:disabled { opacity:.35; cursor:default; }
.scanner-header { display:flex; align-items:center; justify-content:space-between; gap:12px; padding:0 0 20px; }
.scanner-header button { width:44px; height:44px; border-radius:50%; background:#24272c; font-size:23px; }
.scanner-header h2 { font-size:16px; font-weight:500; margin:0; }
.scanner-header button.active { color:#fbd46b; }
.scanner-view { position:relative; flex:1; min-height:120px; overflow:hidden; border-radius:24px; background:#171b20; }
.scanner-view video,.scanner-view img { width:100%; height:100%; object-fit:contain; position:absolute; inset:0; }
.scanner-view video { object-fit:cover; }
.scanner-empty { position:absolute; inset:0; display:flex; flex-direction:column; align-items:center; justify-content:center; padding:36px; text-align:center; }
.scanner-empty > .van-icon { font-size:48px; color:#778390; }
.scanner-empty p { font-size:13px; color:#b2bac5; line-height:1.8; }
.scanner-empty button { padding:10px 16px; border-radius:20px; background:#29313b; font-size:12px; }
.scanner-label { position:absolute; bottom:16px; left:50%; transform:translateX(-50%); white-space:nowrap; margin:0; padding:8px 14px; border-radius:20px; background:rgba(17,70,63,.75); color:#d9fff5; font-size:12px; border:1px solid rgba(150,240,218,.35); }
.scanner-guide { position:absolute; inset:14% 8%; pointer-events:none; }
.scanner-guide i { position:absolute; width:24px; height:24px; border:2px solid #c7fff1; }
.scanner-guide i:nth-child(1){top:0;left:0;border-right:0;border-bottom:0;border-radius:9px 0 0;}
.scanner-guide i:nth-child(2){top:0;right:0;border-left:0;border-bottom:0;border-radius:0 9px 0 0;}
.scanner-guide i:nth-child(3){bottom:0;left:0;border-top:0;border-right:0;border-radius:0 0 0 9px;}
.scanner-guide i:nth-child(4){bottom:0;right:0;border-top:0;border-left:0;border-radius:0 0 9px;}
.scanner-note { text-align:center; font-size:12px; color:#a2abb8; margin:18px 0; line-height:1.7; }
.scanner-actions { display:flex; justify-content:space-around; align-items:center; min-height:82px; gap:24px; max-width:440px; width:100%; margin:0 auto; }
.scanner-side { background:transparent; display:flex; flex-direction:column; align-items:center; gap:6px; font-size:11px!important; width:60px; }
.scanner-side .van-icon { font-size:26px; padding:13px; border-radius:50%; background:#24272c; }
.scanner-shutter { flex:none; display:grid; place-items:center; width:78px; height:78px; padding:4px; border:2px solid #fff!important; border-radius:50%; background:transparent; }
.scanner-shutter span { width:100%; height:100%; border-radius:50%; background:#fff; }
.scanner-retake,.scanner-confirm { padding:14px 23px; border-radius:26px; font-size:14px!important; }
.scanner-retake { background:#24272c; }
.scanner-confirm { background:#b4f5e3; color:#17473d!important; }
.scanner-privacy { font-size:10px; color:#77808d; text-align:center; margin:18px 0 0; }
.scanner button:focus-visible { outline:2px solid #9cffe2; outline-offset:4px; }
</style>
