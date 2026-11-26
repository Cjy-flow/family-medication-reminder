<script setup>
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '../../stores/auth'
import AiModuleNav from '../../components/AiModuleNav.vue'
import AppTabbar from '../../components/AppTabbar.vue'
import PlanImportView from './PlanImportView.vue'
const route=useRoute(), router=useRouter(), auth=useAuthStore(), busy=ref(false)
const forOthers=computed(()=>route.query.family==='1')
const switchPurpose = kind => router.replace({path:'/plan-assistant',query:kind==='family' ? {family:'1'} : {}})
</script>
<template>
  <div class="page plan-assistant">
    <header class="assistant-header"><div class="assistant-heading"><span class="assistant-brand"><van-icon name="edit" /></span><div><h1>计划录入助手</h1><p>整理资料 · 提取草稿 · 人工核对</p></div><router-link :to="forOthers ? '/plan-codes' : '/reminders/plans'" class="assistant-plans-link">{{forOthers ? '已发计划' : '计划列表'}} <van-icon name="arrow" /></router-link></div><AiModuleNav active="plans" :disabled="busy" /></header>
    <main class="assistant-body">
      <section class="assistant-intro"><span>用药计划智能体</span><h2>把用药资料，整理成计划</h2><p>说一段、拍一张，或粘贴原文。<br />先生成草稿，再由你核对保存。</p></section>
      <div v-if="!route.query.replacesPlanId" class="assistant-purpose" aria-label="计划用途"><button type="button" :class="{active:!forOthers}" :disabled="busy" @click="switchPurpose('own')">本人用药计划</button><button type="button" :class="{active:forOthers}" :disabled="busy" @click="switchPurpose('family')">为家人代录非处方药</button></div>
      <p class="purpose-note">{{forOthers ? '为家人代录后只生成家庭计划码，不加入你的提醒。对方输入码并确认后，才创建对方的计划和提醒。' : '为本人建立计划，核对后直接保存到本人的提醒，不生成计划码。'}}</p>
      <router-link v-if="forOthers" to="/plan-codes" class="assistant-plans-link issued-codes">我发出的家庭计划码 <van-icon name="arrow" /></router-link>
      <PlanImportView :key="`${auth.user?.id}:${route.fullPath}`" assistant @busy="busy=$event" />
    </main>
    <AppTabbar active="ai" />
  </div>
</template>
<style scoped>
.plan-assistant { background:linear-gradient(160deg,#f8fbfc,#f1f8f6); padding-bottom:calc(100px + env(safe-area-inset-bottom)); }
.assistant-header { position:sticky; top:0; z-index:20; padding:19px 22px 15px; background:#fbfdfdf5; backdrop-filter:blur(16px); border-bottom:1px solid #e9f0ef; }
.assistant-heading { max-width:730px; margin:auto; display:flex; align-items:center; gap:12px; }
.assistant-brand { flex:none; width:40px; height:40px; display:grid; place-items:center; border-radius:13px; background:#e0f3ee; color:#489987; font-size:23px; }
.assistant-heading h1 { margin:0; font-size:19px; color:#29464e; }
.assistant-heading p { margin:5px 0 0; font-size:10px; color:#8a9e9e; }
.assistant-plans-link { margin-left:auto; flex:none; color:#6c9198; font-size:11px; }
.assistant-body { max-width:730px; padding:0 20px; margin:auto; }
.assistant-intro { padding:27px 3px 24px; }
.assistant-intro > span { display:inline-block; color:#589584; font-size:11px; letter-spacing:1px; }
.assistant-intro h2 { margin:11px 0 9px; color:#28494c; font-size:23px; line-height:1.5; letter-spacing:-.5px; }
.assistant-intro p { margin:0; font-size:12px; line-height:1.9; color:#8a9c9e; }
.assistant-purpose { display:flex; padding:5px; background:#eaf0ef; border-radius:14px; margin-bottom:16px; }
.assistant-purpose button { flex:1; border:0; border-radius:10px; background:transparent; color:#819493; padding:10px 5px; font-size:12px; cursor:pointer; }
.assistant-purpose button.active { color:#377b6d; background:white; }
.purpose-note { margin:-4px 2px 16px; color:#78908b; font-size:12px; line-height:1.8; }
.issued-codes { display:block; margin:0 2px 16px; }
.assistant-purpose--types { background:#edf4f1; }
@media(min-width:1024px) { .plan-assistant { padding-bottom:40px; } .assistant-header { padding-top:25px; } .assistant-intro { padding-top:34px; } }
@media(max-width:360px) { .assistant-header { padding-left:16px; padding-right:16px; } .assistant-body { padding:0 15px; } .assistant-intro h2 { font-size:21px; } }
</style>
