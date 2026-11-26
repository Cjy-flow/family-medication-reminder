<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import MedicinePicker from '../../components/MedicinePicker.vue'
import MedicationScanner from '../../components/MedicationScanner.vue'
import VoiceHoldInput from '../../components/VoiceHoldInput.vue'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'
import { listMedicines } from '../../api/medicines'
import { createManualDraft, extractPlan, confirmPlanDraft } from '../../api/planImports'
import { takeScan } from '../../utils/scanHandoff'
import { formatDateTime } from '../../utils/format'

const props=defineProps({assistant:Boolean})
const emit=defineEmits(['busy'])
const route = useRoute(), router = useRouter(), auth = useAuthStore(), profiles = useProfileStore(), reminders = useReminderStore()
const familyMode = computed(() => route.query.family === '1')
const codeMode = computed(() => familyMode.value)
const ownProfiles = computed(() => profiles.items.filter(p => p.ownerUserId===auth.user?.id && p.profileType==='SELF'))
const copyCode = async () => { try { await navigator.clipboard.writeText(result.value.inviteCode); showSuccessToast('家庭计划码已复制') } catch { showToast('请长按计划码复制') } }
const sourceType = ref(props.assistant ? 'LONG_TEXT' : 'MANUAL'), text = ref(''), file = ref(null), preview = ref(''), consent = ref(false)
const profileId = ref(auth.profileId || ''), recipientUsername = ref(''), busy = ref(false), draft = ref(null), result = ref(null)
const candidates = ref([]), medicines = ref([]), showPicker = ref(false), pickerIndex = ref(0)
const scannerOpen=ref(false), voiceBusy=ref(false)
const methods=[{id:'VOICE',icon:'volume-o',name:'语音录入',description:'说出已有用药说明'},{id:'DRUG_PACKAGE',icon:'photograph',name:'药盒／药袋',description:'拍照或选择图片'},{id:'PAPER',icon:'scan',name:'纸质扫描',description:'医嘱与手写纸条'},{id:'SCREENSHOT',icon:'photo-o',name:'电子截图',description:'聊天记录与短信'},{id:'LONG_TEXT',icon:'description-o',name:'长文本录入',description:'粘贴医嘱或聊天原文'},{id:'MANUAL',icon:'edit',name:'表单填写',description:'逐项手动录入'}]
const working=computed(()=>busy.value || voiceBusy.value || scannerOpen.value)
watch(working,value=>emit('busy',value),{immediate:true})
const voiceContext=computed(()=>`${auth.user?.id}:${profileId.value}:${familyMode.value}:${sourceType.value}`)
const voiceResult=value=>{const combined=[text.value.trim(),value.trim()].filter(Boolean).join('\n');text.value=combined.slice(0,12000);showToast(combined.length>12000 ? '资料已达12000字，请核对内容' : '语音已转成文字，请核对后提取计划')}
const changeMethod=id=>{if(!working.value){sourceType.value=id;consent.value=false}}
watch([sourceType, text, profileId], () => { draft.value = null; result.value = null })
const imageMode = computed(() => ['DRUG_PACKAGE', 'PAPER', 'SCREENSHOT'].includes(sourceType.value))
const fresh = () => ({ medicineId: '', medicineName: '', dosageText: '', timesText: '', startDate: '', durationDays: '', intervalDays: '', customOtcConfirmed: false, uncertainties: [] })
const addCandidate = () => { if (candidates.value.length < 12) candidates.value.push(fresh()) }
onMounted(async () => {
  try {
    if (!codeMode.value) { await profiles.ensure(); if (!ownProfiles.value.some(p => p.id === profileId.value)) profileId.value = ownProfiles.value[0]?.id || '' }
    if (route.query.scan === '1') {
      const image = takeScan(auth.user?.id, auth.profileId)
      if (image) { sourceType.value = 'DRUG_PACKAGE'; selectImage(image) }
      else showToast('图片已失效，请重新选择')
    } else if (methods.some(item=>item.id===route.query.mode)) sourceType.value = route.query.mode
    medicines.value = await listMedicines({}) || []
  } catch { /* request layer presents the error */ }
  if (!candidates.value.length) addCandidate()
})
onUnmounted(() => { if (preview.value) URL.revokeObjectURL(preview.value) })
const changeFile = (event) => {
  const selected = event.target.files?.[0]
  if (!selected) return
  selectImage(selected)
  event.target.value = ''
}
const selectImage = (selected) => {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(selected.type) || selected.size > 6 * 1024 * 1024) { showToast('请选择6MB以内的JPG、PNG或WEBP图片'); return }
  if (preview.value) URL.revokeObjectURL(preview.value)
  preview.value = URL.createObjectURL(selected); file.value = selected; draft.value = null
}
const recognize = async () => {
  if (working.value) return
  if (!codeMode.value && !profileId.value) return showToast('请先选择用药档案')
  if (!consent.value) return showToast('请确认允许将本次资料发送到外部模型')
  if (imageMode.value && !file.value) return showToast('请拍照或选择图片')
  if (!imageMode.value && !text.value.trim()) return showToast('请粘贴用药资料')
  busy.value = true
  try {
    const data = new FormData()
    if (!codeMode.value) data.append('profileId', profileId.value)
    data.append('doctorMode', 'false'); data.append('familyMode', String(familyMode.value)); data.append('sourceType', sourceType.value)
    data.append('text', text.value); data.append('consent', 'true'); if (imageMode.value) data.append('file', file.value)
    draft.value = await extractPlan(data)
    candidates.value = (draft.value.candidates || []).map(p => {
      const match = medicines.value.find(m => m.displayName === p.medicineName || m.genericName === p.medicineName)
      return { ...fresh(), ...p, medicineId: match?.id || '', startDate: p.startDate || '', durationDays: p.durationDays || '', intervalDays: p.intervalDays || '', timesText: (p.times || []).join('、') }
    })
    if (!candidates.value.length) { addCandidate(); showToast('没有识别到完整计划，请对照原始资料手动填写') }
    else showSuccessToast('已生成草稿，请逐项核对')
  } catch { /* preserve the original file/text and editable fields */ }
  finally { busy.value = false }
}
const pickMedicine = (medicine) => {
  Object.assign(candidates.value[pickerIndex.value], { medicineId: medicine.id, medicineName: medicine.displayName })
  showPicker.value = false
}
const save = async () => {
  if (working.value) return
  if (sourceType.value !== 'MANUAL' && !draft.value) return showToast('请先识别当前资料并核对草稿；也可切换填表录入')
  if (!codeMode.value && !profileId.value) return showToast('请选择档案')
  const plans = candidates.value.map(p => ({ medicineId: p.medicineId || null, medicineName: p.medicineName.trim(), dosageText: p.dosageText.trim(), times: p.timesText.split(/[、,，;；\s]+/).filter(Boolean), startDate: p.startDate, durationDays: Number(p.durationDays), intervalDays: Number(p.intervalDays), customOtcConfirmed: p.customOtcConfirmed }))
  if (!plans.length || plans.some(p => !p.medicineName || !p.dosageText || !p.startDate || !p.durationDays || !p.intervalDays || !p.times.length || p.times.some(t => !/^([01]\d|2[0-3]):[0-5]\d$/.test(t)))) return showToast('请补齐药名、用量、日期、疗程、间隔和具体时刻（HH:mm）')
  if (plans.some(p => !p.medicineId && !p.customOtcConfirmed)) return showToast('目录外药品需确认属于非处方药；处方药请按线下医嘱处理，本系统不提供处方药计划的在线创建')
  if (codeMode.value && !/^[A-Za-z0-9_]{4,64}$/.test(recipientUsername.value.trim())) return showToast('请填写接收人的登录用户名')
  try { await showConfirmDialog({ title: '核对并确认', message: `${codeMode.value ? '将为指定账号生成家庭计划码' : '将为所选档案创建提醒'}，共${plans.length}个药品。请确认药名、用量、疗程和时间均与原始资料一致。` }) } catch { return }
  busy.value = true
  try {
    if (!codeMode.value && auth.profileId!==profileId.value) await auth.switchProfile(profileId.value)
    const manualText=plans.map(p=>`${p.medicineName}\n用法用量：${p.dosageText}\n时刻：${p.times.join('、')}\n${p.startDate}起，共${p.durationDays}天，每${p.intervalDays}天服用。`).join('\n\n')
    if (!draft.value) draft.value = await createManualDraft({ profileId: codeMode.value ? null : profileId.value, doctorMode: false, familyMode: familyMode.value, text: manualText })
    result.value = await confirmPlanDraft(draft.value.id, { confirmed: true, recipientUsername: recipientUsername.value.trim(), plans, replacesPlanId: null })
    reminders.reset()
    if (!codeMode.value) { showSuccessToast('计划和提醒已保存'); router.replace('/reminders') }
    else showSuccessToast('家庭计划码已生成')
  } catch { /* error is shown centrally */ } finally { busy.value = false }
}
</script>

<template>
  <div :class="assistant ? 'plan-import--embedded' : 'page page--plain page--footer'">
    <AppNav v-if="!assistant" :title="familyMode ? '为家人代录非处方药' : '导入用药计划'" />
    <div class="content stack mt-12">
      <template v-if="result?.inviteCode">
        <div class="card stack"><h3>家庭计划码已生成</h3><p class="import-code">{{ result.inviteCode }}</p><p>接收账号：{{ result.recipientUsername || recipientUsername }}</p><p class="muted small">有效期：{{ formatDateTime(result.expiresAt) }}。接收人进入首页“家庭计划码”，核对药品、用量和时间后接收。</p><van-button block round type="primary" @click="copyCode">复制家庭计划码</van-button><van-button block round plain to="/plan-codes">我发出的计划码</van-button></div>
      </template>
      <template v-else>
        <div v-if="assistant" class="assistant-steps" aria-label="录入流程"><span :class="{active:!draft && sourceType!=='MANUAL'}">1 提交资料</span><van-icon name="arrow"/><span :class="{active:draft || sourceType==='MANUAL'}">2 核对草稿</span><van-icon name="arrow"/><span>3 确认{{codeMode ? '计划码' : '保存'}}</span></div>
        <section v-if="assistant" class="import-methods"><h3>选择录入方式</h3><div class="import-method-grid"><button v-for="method in methods" :key="method.id" type="button" :class="{selected:sourceType===method.id}" :disabled="working" :aria-pressed="sourceType===method.id" @click="changeMethod(method.id)"><van-icon :name="method.icon"/><strong>{{method.name}}</strong><small>{{method.description}}</small></button></div></section>
        <van-cell-group inset v-if="!codeMode" title="本人用药档案">
          <van-cell v-if="!ownProfiles.length" title="请先创建本人的用药档案" is-link to="/profiles/new" />
          <van-radio-group v-model="profileId" :disabled="Boolean(draft) || working"><van-cell v-for="p in ownProfiles" :key="p.id" :title="p.displayName" clickable @click="!draft && !working && (profileId=p.id)"><template #right-icon><van-radio :name="p.id" /></template></van-cell></van-radio-group>
        </van-cell-group>
        <van-cell-group inset v-else title="指定接收账号"><van-field v-model="recipientUsername" label="接收人账号" placeholder="填写已注册的登录用户名" maxlength="64" :disabled="busy" /></van-cell-group>
        <p v-if="familyMode" class="muted small">为家人代录非处方药：仅代录已核对的非处方药说明，不创建本人提醒。接收人确认后取得完整计划；不会向你开放对方的档案或聊天记录。</p>
        <van-tabs v-if="!assistant" v-model:active="sourceType" shrink :disabled="working">
          <van-tab v-for="method in methods" :key="method.id" :title="method.name" :name="method.id" :disabled="working" />
        </van-tabs>
        <div v-if="sourceType !== 'MANUAL'" class="card stack">
          <h3 class="import-source-title">{{methods.find(item=>item.id===sourceType)?.name}}资料</h3>
          <p class="muted small">{{sourceType==='VOICE' ? '请复述已有医嘱或非处方药说明。语音先转文字，你核对后再提取计划；缺失的剂量与时间不会自动补全。' : '提交已有医嘱、用药说明或聊天原文。识别结果只作为草稿，模糊或缺失内容需要人工补齐。'}}</p>
          <div v-if="sourceType==='VOICE'" class="import-voice"><VoiceHoldInput :disabled="busy" :context-key="voiceContext" @result="voiceResult" @busy="voiceBusy=$event"/><small>浏览器语音服务识别，可能需联网；松开转文字，上滑取消。</small></div>
          <template v-if="imageMode">
            <div class="import-file-actions"><button type="button" class="import-file-button" :disabled="working" @click="scannerOpen=true"><van-icon name="photograph"/> 拍照扫描</button><label class="import-file-button">选择图片<input aria-label="选择图片" type="file" accept="image/jpeg,image/png,image/webp" :disabled="working" @change="changeFile" /></label></div>
            <img v-if="preview" :src="preview" class="import-preview" alt="待识别原始资料" />
          </template>
          <van-field v-model="text" type="textarea" rows="5" maxlength="12000" show-word-limit :placeholder="imageMode ? '可补充本张图片的说明' : sourceType==='VOICE' ? '语音识别文字显示在这里，请核对药名、剂量和时间；也可手动更正' : '粘贴原始医嘱或用药聊天记录'" :disabled="busy || voiceBusy" />
          <van-checkbox v-model="consent" :disabled="working">允许将本次资料发送至配置的外部模型，提取计划草稿</van-checkbox>
          <van-button round type="primary" :loading="busy" :disabled="voiceBusy" @click="recognize">提取用药计划草稿</van-button>
        </div>
        <div v-if="draft?.originalText" class="card"><h4>原始资料</h4><p class="import-original">{{ draft.originalText }}</p><p class="muted small">{{ draft.model ? `识别模型：${draft.model}；结果待人工核对` : '手动录入资料' }}</p></div>
        <template v-if="sourceType==='MANUAL' || draft">
        <div class="import-review-title"><h3>核对用药计划草稿</h3><p>核对每一种药品的用量、日期和时间，确认后才会保存。</p></div>
        <div v-for="(p,index) in candidates" :key="index" class="card import-candidate">
          <div class="row-between"><h3>药品 {{ index+1 }} · 核对草稿</h3><van-button v-if="candidates.length > 1" size="mini" plain type="danger" :disabled="busy" @click="candidates.splice(index,1)">移除</van-button></div>
          <p v-if="p.uncertainties?.length" class="text-danger small">待核对：{{ p.uncertainties.join('；') }}</p>
          <van-field v-model="p.medicineName" label="药品名称" placeholder="按原始资料填写" maxlength="160" :disabled="busy" @update:model-value="p.medicineId=''" />
          <van-cell title="从药品目录选择" is-link clickable @click="pickerIndex=index; showPicker=true" />
          <van-field v-model="p.dosageText" label="用法用量" type="textarea" rows="2" maxlength="200" placeholder="仅填写已有医嘱或说明，不自行推断" :disabled="busy" />
          <van-field v-model="p.timesText" label="具体时刻" placeholder="例如08:00、18:00；请自行核对" :disabled="busy" />
          <van-field v-model="p.startDate" label="开始日期" type="date" :disabled="busy" />
          <van-field v-model="p.durationDays" label="持续天数" type="digit" placeholder="1至365，请明确填写" :disabled="busy" />
          <van-field v-model="p.intervalDays" label="间隔天数" type="digit" placeholder="1为每天，2为隔天；不自动推断" :disabled="busy" />
          <van-checkbox v-if="!p.medicineId" v-model="p.customOtcConfirmed" :disabled="busy">已核对该药属于非处方药；目录外录入不会发布为公共药品资料</van-checkbox>
        </div>
        <van-button block plain round :disabled="busy || candidates.length>=12" @click="addCandidate">＋ 添加另一种药品</van-button>
        <van-button block round type="primary" :loading="busy" @click="save">{{ codeMode ? '核对并生成家庭计划码' : '核对并保存用药计划' }}</van-button>
        <p class="muted small">识别只生成草稿，计划以你的核对结果为准。不会把说明书通用用法自动认定为个人医嘱。</p>
        </template>
      </template>
    </div>
    <MedicinePicker v-model:show="showPicker" :selected-id="candidates[pickerIndex]?.medicineId || ''" @select="pickMedicine" />
    <MedicationScanner v-model:show="scannerOpen" @select="selectImage" />
  </div>
</template>

<style scoped>
.import-file-actions { display:flex; gap:12px; flex-wrap:wrap; }
.import-file-button { position:relative; padding:10px 18px; color:#1684e8; background:#edf5ff; border:0; font:inherit; font-size:13px; border-radius:22px; cursor:pointer; overflow:hidden; }
.import-file-button input { position:absolute; inset:0; opacity:0; width:100%; cursor:pointer; }
.import-preview { max-width:100%; max-height:300px; object-fit:contain; border-radius:12px; }
.import-original { white-space:pre-wrap; overflow-wrap:anywhere; max-height:220px; overflow:auto; }
.import-code { font-size:clamp(14px,4.5vw,21px); font-weight:700; letter-spacing:1px; overflow-wrap:anywhere; color:#1684e8; user-select:all; }
.import-candidate :deep(.van-checkbox) { margin-top:12px; font-size:13px; }
.plan-import--embedded > .content { margin-top:0; padding:0; max-width:none; }
.plan-import--embedded :deep(.van-cell-group--inset) { margin-left:0; margin-right:0; }
.assistant-steps { display:flex; justify-content:space-between; align-items:center; gap:5px; font-size:11px; color:#a7b7b4; padding:0 1px 7px; }
.assistant-steps .active { color:#378b79; font-weight:600; }
.assistant-steps .van-icon { font-size:10px; }
.import-methods { padding:18px; border:1px solid #e6eeeb; border-radius:20px; background:#fff; }
.import-methods h3,.import-source-title { margin:0 0 15px; color:#42635f; font-size:14px; font-weight:600; }
.import-method-grid { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:9px; }
.import-method-grid button { display:flex; flex-direction:column; align-items:center; justify-content:center; gap:7px; padding:13px 3px; min-height:98px; border:1px solid #eaf0ee; border-radius:14px; background:#fbfdfc; font:inherit; cursor:pointer; }
.import-method-grid button.selected { border-color:#72b9a6; background:#edf8f3; box-shadow:0 0 0 1px #9dd5c44a; }
.import-method-grid .van-icon { font-size:23px; color:#71a797; }
.import-method-grid strong { font-size:12px; font-weight:500; color:#52716a; }
.import-method-grid small { font-size:9px; color:#9bada8; white-space:nowrap; }
.import-method-grid button:disabled { opacity:.5; cursor:default; }
.import-method-grid button:focus-visible { outline:2px solid #1684e8; outline-offset:2px; }
.import-voice { display:flex; flex-direction:column; align-items:stretch; padding:12px; border:1px solid #dceee5; border-radius:16px; background:#f1faf5; }
.import-voice small { font-size:10px; color:#94a89d; line-height:1.7; text-align:center; margin-top:7px; }
.import-review-title h3 { margin:9px 0; color:#3d625b; font-size:16px; }
.import-review-title p { font-size:11px; color:#8ba39b; line-height:1.7; margin:0; }
@media(max-width:360px) { .import-methods { padding:13px; } .import-method-grid { gap:6px; } .import-method-grid small { font-size:8px; } }
</style>
