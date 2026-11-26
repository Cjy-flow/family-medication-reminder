<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'
import { getPlanOrigin, getSourceImage } from '../api/planImports'
import { formatDateTime } from '../utils/format'
const props=defineProps({planId:String})
const source=ref(null), expanded=ref(false), imageUrl=ref(''), busy=ref(false)
const types={MANUAL:'填表录入',VOICE:'语音转写资料',LONG_TEXT:'长文本资料',DRUG_PACKAGE:'药盒／药袋',PAPER:'纸质医嘱或手写纸条',SCREENSHOT:'电子医嘱或聊天截图'}
const actionLabel=(action)=>({PLAN_IMPORT_CONFIRM:'核对并保存计划',DOCTOR_PLAN_REVISION_ACCEPT:'接收计划新版本',REMINDER_PLAN_UPDATE:'调整计划时间与用量',REMINDER_PLAN_CYCLE_UPDATE:'调整计划周期',REMINDER_PLAN_MEDICINE_UPDATE:'更正计划药品',REMINDER_PLAN_DELETE:'停止计划后续提醒'}[action] || '计划操作')
const original=computed(()=>{const text=source.value?.originalText || '';if(source.value?.sourceType==='MANUAL'){try{const items=JSON.parse(text);if(Array.isArray(items)&&items.every(p=>p.medicineName))return items.map(p=>`${p.medicineName}\n用法用量：${p.dosageText}\n时刻：${(p.times || []).join('、')}\n${p.startDate}起，共${p.durationDays}天，每${p.intervalDays}天服用。`).join('\n\n')}catch{}}return text})
const clear=()=>{if(imageUrl.value) URL.revokeObjectURL(imageUrl.value);imageUrl.value=''}
watch(()=>props.planId,()=>{source.value=null;expanded.value=false;clear()})
onUnmounted(clear)
const load=async(id=props.planId)=>{if(busy.value)return;busy.value=true;clear();try {source.value=await getPlanOrigin(typeof id==='string'?id:props.planId);expanded.value=true}catch{}finally{busy.value=false}}
const image=async()=>{try{clear();imageUrl.value=URL.createObjectURL(await getSourceImage(source.value.sourceId))}catch{}}
</script>
<template><div class="card mt-12"><van-cell title="来源与操作留痕" label="查看资料、提供者、机构和核对记录" is-link clickable @click="expanded ? expanded=false : load()"/>
  <div v-if="expanded && source" class="stack"><p>{{source.note}}</p><van-button v-if="source.previousPlanId" size="small" plain round @click="load(source.previousPlanId)">查看上一版来源</van-button><van-button size="small" plain round @click="load()">查看当前计划来源</van-button><template v-if="source.sourceId"><p v-if="source.providerType==='FAMILY_OTC'">亲友代录 · 非处方药计划</p><p>提供者：{{source.providedName}}<span v-if="source.institutionName"> · {{source.institutionName}}</span></p><p>资料类型：{{types[source.sourceType] || '录入资料'}}；核对时间：{{formatDateTime(source.confirmedAt)}}</p><p class="origin-text">{{original}}</p><van-button v-if="source.imageAvailable" size="small" plain round @click="image">查看原始图片</van-button><img v-if="imageUrl" :src="imageUrl" style="max-width:100%;max-height:360px;object-fit:contain" alt="计划原始资料"/></template><p v-for="(item,i) in source.operations" :key="i" class="muted small">{{formatDateTime(item.createdAt)}} · {{item.actorName || '历史操作者'}} · {{actionLabel(item.action)}}</p></div>
</div></template>
<style scoped>.origin-text{white-space:pre-wrap;overflow-wrap:anywhere;max-height:260px;overflow:auto}</style>
