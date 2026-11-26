<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import { formatDateTime } from '../../utils/format'
import { previewPlanInvitation, acceptPlanInvitation } from '../../api/planImports'
import { useProfileStore } from '../../stores/profile'
import { useAuthStore } from '../../stores/auth'
import { useReminderStore } from '../../stores/reminder'
const profiles=useProfileStore(), auth=useAuthStore(), reminders=useReminderStore(), router=useRouter()
const code=ref(''), preview=ref(null), profileId=ref(''), busy=ref(false), checkedCode=ref('')
onMounted(async()=>{ await profiles.ensure(); profileId.value=profiles.items.find(p=>p.ownerUserId===auth.user?.id || p.primaryContactUserId===auth.user?.id)?.id || '' })
const load=async()=>{ busy.value=true;preview.value=null;try { const value=code.value.trim().toUpperCase(); preview.value=await previewPlanInvitation(value);checkedCode.value=value } catch{}finally{busy.value=false} }
const accept=async()=>{
  const kind = preview.value.codeType === 'FAMILY_OTC' ? '家属代录非处方药' : '历史医嘱计划'
  try { await showConfirmDialog({title:'确认接收用药计划',message:`提供人：${preview.value.providerName}；类型：${kind}。确认导入到当前所选档案？`}) }catch{return}
  busy.value=true
  try { await acceptPlanInvitation(checkedCode.value,{profileId:profileId.value,confirmed:true});reminders.reset();await profiles.ensure(true);showSuccessToast('已接收计划并生成提醒');router.replace('/reminders') }catch{}finally{busy.value=false}
}
</script>
<template><div class="page page--plain page--footer"><AppNav title="接收家庭用药计划"/><div class="content stack mt-12">
  <div class="card"><p>输入家人或照护者提供的家庭计划码。仅指定接收账号可核对并领取，确认前不会创建提醒。</p><van-field v-model="code" class="plan-code-input" label="家庭计划码" label-width="5.5em" placeholder="16位家庭计划码" maxlength="16" :disabled="busy" @update:model-value="preview=null"/><van-button round block type="primary" :loading="busy" @click="load">核对计划</van-button></div>
  <div v-if="preview" class="card stack"><h3>{{preview.providerName}}<span v-if="preview.institutionName"> · {{preview.institutionName}}</span></h3><p class="muted small">有效期：{{formatDateTime(preview.expiresAt)}}</p><p v-if="preview.accepted">此家庭计划码已领取，重复确认不会生成重复提醒。</p>
    <div v-for="(p,i) in preview.plans" :key="i"><strong>{{p.medicineName}}</strong><p>{{p.dosageText}}</p><p>{{p.startDate}} 起 {{p.durationDays}} 天，每 {{p.intervalDays}} 天：{{p.times.join('、')}}</p></div>
    <van-cell v-if="!profiles.items.length" title="请先创建用药档案" is-link to="/profiles/new"/><van-radio-group v-model="profileId"><van-cell v-for="p in profiles.items.filter(p=>p.ownerUserId===auth.user?.id || p.primaryContactUserId===auth.user?.id)" :key="p.id" :title="p.displayName" clickable @click="profileId=p.id"><template #right-icon><van-radio :name="p.id"/></template></van-cell></van-radio-group>
    <p class="muted small">家属代录的非处方药计划：请核对实际药品、说明和用量，确认后由你管理；不向提供人开放档案、记录或聊天权限。</p>
    <p v-if="preview.codeType!=='FAMILY_OTC'" class="muted small">该码来自历史医嘱记录，仅用于核对与溯源；系统当前不提供医生角色，后续调整请按新的医嘱重新录入计划。</p>
    <van-button round block type="primary" :loading="busy" :disabled="!profileId" @click="accept">确认档案并接收</van-button>
  </div>
  <router-link to="/plan-assistant?family=1" class="muted small">为家人代录非处方药并生成计划码 →</router-link>
</div></div></template>

<style scoped>.plan-code-input :deep(.van-field__control){font-family:monospace;font-size:13px}</style>
