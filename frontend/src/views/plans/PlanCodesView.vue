<script setup>
import { onMounted, ref } from 'vue'
import { showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import { listPlanCodes } from '../../api/planImports'
import { formatDateTime } from '../../utils/format'
const codes=ref([]), busy=ref(false)
onMounted(async()=>{busy.value=true;try{codes.value=await listPlanCodes() || []}catch{}finally{busy.value=false}})
const copy=async(code)=>{try{await navigator.clipboard.writeText(code);showSuccessToast('家庭计划码已复制')}catch{showToast('请长按计划码复制')}}
const expired=code=>new Date(String(code.expiresAt).replace(' ','T')).getTime()<Date.now()
</script>
<template><div class="page page--plain page--footer"><AppNav title="我发出的家庭计划码"/><main class="content stack mt-12">
  <van-button block round type="primary" to="/plan-assistant?family=1">为家人代录非处方药</van-button>
  <p class="muted small">这里只展示你发出的计划副本与领取状态。家人接收后可自行管理计划，不向你开放其档案、服药记录或聊天。</p>
  <van-loading v-if="busy"/><van-empty v-else-if="!codes.length" description="尚未生成家庭计划码"/>
  <section v-for="code in codes" :key="code.id" class="card stack">
    <div class="row-between"><strong>{{code.codeType==='FAMILY_OTC' ? '家属代录 · 非处方药' : '历史医嘱计划'}}</strong><van-tag :type="code.accepted ? 'success' : expired(code) ? 'default' : 'primary'">{{code.accepted ? '已接收' : expired(code) ? '已过期' : '待接收'}}</van-tag></div>
    <p class="code">{{code.inviteCode}}</p><p>指定接收账号：{{code.recipientUsername}}</p><p class="muted small">有效期至 {{formatDateTime(code.expiresAt)}}</p>
    <details><summary>查看已发送的计划内容（{{code.plans.length}} 种药品）</summary><div v-for="(p,i) in code.plans" :key="i"><h4>{{p.medicineName}}</h4><p>{{p.dosageText}}</p><p>{{p.startDate}} 起，共 {{p.durationDays}} 天，每 {{p.intervalDays}} 天：{{p.times.join('、')}}</p></div></details>
    <van-button round plain type="primary" @click="copy(code.inviteCode)">复制家庭计划码</van-button>
  </section>
</main></div></template>
<style scoped>.code{font-weight:700;letter-spacing:2px;overflow-wrap:anywhere;color:#1684e8;user-select:all}summary{cursor:pointer;color:#567b82}details p{overflow-wrap:anywhere}</style>
