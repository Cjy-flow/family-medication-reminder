<script setup>
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppNav from '../../components/AppNav.vue'
import PlanOrigin from '../../components/PlanOrigin.vue'
import { getPlanHistory } from '../../api/reminders'
import { formatDateTime } from '../../utils/format'
import { useAuthStore } from '../../stores/auth'
const route=useRoute(),router=useRouter(),auth=useAuthStore(),plan=ref(null),busy=ref(false),failed=ref(false),page=ref(1)
let seq=0,alive=true
const load=async()=>{const current=++seq;busy.value=true;failed.value=false;plan.value=null;try{const value=await getPlanHistory(route.params.id,{recordPage:page.value});if(alive&&current===seq)plan.value=value}catch{if(current===seq)failed.value=true}finally{if(current===seq)busy.value=false}}
onMounted(load);watch(page,load);watch(()=>route.params.id,()=>{page.value=1;load()});onUnmounted(()=>{alive=false;seq++})
watch(()=>auth.user?.id,()=>{seq++;plan.value=null})
const ask=async()=>{if(!plan.value)return;const p=plan.value;if(auth.profileId!==p.profileId)await auth.switchProfile(p.profileId);router.push({path:'/ai',query:{historyPlan:p.id}})}
const actions={TAKEN:'已服用',PARTIAL:'部分服用',MISSED:'标记漏服',SKIPPED:'跳过',POSTPONED:'延后',CANCEL_POSTPONE:'取消延后'}
</script>
<template><div class="page page--plain page--footer"><AppNav title="过往计划详情"/><main class="content stack mt-12">
  <van-loading v-if="busy"/><div v-else-if="failed" class="card"><p>计划不存在、无权访问或暂时加载失败。</p><van-button @click="load">重试</van-button></div>
  <template v-else-if="plan"><section class="card stack"><div class="row-between"><h2>{{plan.medicineName}}</h2><van-tag>{{plan.statusLabel}}</van-tag></div><p class="muted small">本页为历史信息，不会恢复提醒，也不代表当前应继续用药。</p><van-cell title="起止日期" :value="`${plan.startDate} 至 ${plan.endDate || '未记录'}`"/><van-cell title="用法用量" :label="plan.dosageText"/><van-cell title="服用时刻" :value="plan.times.join('、') || '未记录'"/><van-cell title="服用间隔" :value="`每 ${plan.intervalDays} 天`"/><van-cell title="来源" :label="plan.sourceLabel"/><van-cell title="提供人" :value="plan.providerName || '未记录'"/><van-cell v-if="plan.institutionName" title="机构" :value="plan.institutionName"/><p class="muted small">计划编号：{{plan.id}}</p><van-button block round type="primary" @click="ask">询问 AI · 溯源这份计划</van-button></section>
    <PlanOrigin :plan-id="plan.id"/>
    <section class="card stack"><h3>已登记的服药记录</h3><p v-if="!plan.canViewRecords" class="muted small">当前授权不包含服药记录查看权限。</p><template v-else><p class="muted small">共 {{plan.records.total}} 条记录；未登记不代表未服药，以下仅展示实际保存的操作。</p><van-empty v-if="!plan.records.items.length" description="该计划暂无已登记的服药记录"/><div v-for="r in plan.records.items" :key="r.id" class="history-record"><strong>{{actions[r.action] || r.action}}</strong><p>{{formatDateTime(r.actualAt)}} · {{r.actorName || '历史操作者'}}</p><p class="muted small">原定：{{formatDateTime(r.scheduledAt)}}<span v-if="r.note"> · {{r.note}}</span></p></div><van-pagination v-if="plan.records.total>20" v-model="page" :total-items="plan.records.total" :items-per-page="20" :show-page-size="3"/></template></section>
  </template>
</main></div></template>
<style scoped>h2{margin:0;font-size:20px;overflow-wrap:anywhere}.row-between{gap:10px}.van-tag{flex:none}p{line-height:1.8;margin:0;overflow-wrap:anywhere}.history-record{padding:14px 0;border-bottom:1px solid #edf1f5}.history-record p{font-size:12px;color:#8897a6}h3{margin:0}</style>
