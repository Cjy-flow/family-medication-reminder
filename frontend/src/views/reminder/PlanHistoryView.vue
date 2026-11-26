<script setup>
import { onMounted, onUnmounted, ref, watch } from 'vue'
import AppNav from '../../components/AppNav.vue'
import ProfileSwitcher from '../../components/ProfileSwitcher.vue'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { listPlanHistory } from '../../api/reminders'
const auth=useAuthStore(),profiles=useProfileStore(),switcher=ref(null)
const items=ref([]),total=ref(0),page=ref(1),status=ref('ALL'),search=ref(''),keyword=ref(''),busy=ref(false),failed=ref(false)
let version=0,alive=true
const load=async()=>{const seq=++version;items.value=[];busy.value=true;failed.value=false;try{if(!auth.profileId){total.value=0;return}const result=await listPlanHistory({profileId:auth.profileId,status:status.value,keyword:keyword.value,page:page.value});if(alive&&seq===version){items.value=result.items;total.value=result.total}}catch{if(seq===version)failed.value=true}finally{if(seq===version)busy.value=false}}
onMounted(async()=>{await profiles.ensure();await load()})
watch(()=>[auth.profileId,status.value,keyword.value],()=>{if(page.value!==1)page.value=1;else load()})
watch(page,load)
onUnmounted(()=>{alive=false;version++})
const searchPlans=()=>{keyword.value=search.value.trim()}
</script>
<template><div class="page page--plain page--footer"><AppNav title="过往用药计划"/><main class="content stack mt-12">
  <van-cell :title="profiles.current?.displayName || '请选择用药档案'" label="只查看当前授权档案的历史计划" is-link @click="switcher.open()"/>
  <p class="muted small">已结束、已停止或已删除的计划会保留在这里，供回顾和溯源。查看历史不会重新创建提醒。</p>
  <van-search v-model="search" placeholder="按药品名称查找" maxlength="160" @search="searchPlans" @clear="keyword=''" show-action><template #action><button type="button" class="search-action" @click="searchPlans">搜索</button></template></van-search>
  <van-tabs v-model:active="status"><van-tab title="全部" name="ALL"/><van-tab title="已结束" name="ENDED"/><van-tab title="已停止" name="STOPPED"/><van-tab title="已删除" name="DELETED"/></van-tabs>
  <van-loading v-if="busy" class="history-loading"/><div v-else-if="failed" class="card"><p>加载失败，请重试。</p><van-button size="small" @click="load">重新加载</van-button></div>
  <van-empty v-else-if="!items.length" description="暂无符合条件的过往计划"/>
  <router-link v-for="p in items" :key="p.id" :to="`/reminders/plan-history/${p.id}`" class="card history-item"><div class="row-between"><h3>{{p.medicineName}}</h3><van-tag :type="p.historyStatus==='ENDED' ? 'success' : 'default'">{{p.statusLabel}}</van-tag></div><p>{{p.startDate}} — {{p.endDate || '未记录结束日期'}}</p><p class="muted small">{{p.dosageText}} · {{p.times.join('、') || p.frequencyText}}</p><p class="muted small">{{p.sourceLabel}}<span v-if="p.providerName"> · {{p.providerName}}</span></p><span class="history-link">查看完整计划、服药记录与来源 <van-icon name="arrow"/></span></router-link>
  <van-pagination v-if="total>20 && !busy" v-model="page" :total-items="total" :items-per-page="20" :show-page-size="3"/>
</main><ProfileSwitcher ref="switcher"/></div></template>
<style scoped>.history-item{display:block;color:inherit}.history-item h3{margin:0;font-size:16px;overflow-wrap:anywhere}.history-item p{line-height:1.7;margin:10px 0}.history-link{color:#338eae;font-size:12px}.search-action{border:0;background:transparent;color:#1684e8;font:inherit}.history-loading{text-align:center;padding:32px}.row-between{gap:10px}.van-tag{flex:none}</style>
