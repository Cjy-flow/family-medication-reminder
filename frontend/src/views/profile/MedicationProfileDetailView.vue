<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import EmptyState from '../../components/EmptyState.vue'
import { updateMedicationProfile } from '../../api/profiles'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'
import {
  PROFILE_TYPE_LABELS,
  ageText,
  formatDateTime
} from '../../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()

const loading = ref(true)
const saving = ref(false)

const showEdit = ref(false)
const showDate = ref(false)
const dateValue = ref(['1990', '01', '01'])
const editForm = ref({ displayName: '', birthDate: '', medicalHistory: '', allergyHistory: '', emergencyContactName: '', emergencyContactPhoneMasked: '' })

const profile = computed(() => profileStore.items.find((item) => item.id === route.params.id) || null)
const isOwner = computed(() => profile.value?.ownerUserId === auth.user?.id)
const isCurrent = computed(() => profile.value?.id === auth.profileId)

/**
 * 可编辑字段由服务端返回（演示层对应 demoListProfiles 的 editableFields）：
 * 本人 / 监护人拿到全部字段，其他授权关系可能只有部分字段。
 * 前端据此决定入口与表单项，服务端在提交时会再校验一次。
 */
const editableFields = computed(() => profile.value?.editableFields || [])
const canEdit = computed(() => editableFields.value.length > 0)
const can = (field) => editableFields.value.includes(field)

const editHint = computed(() => {
  if (!canEdit.value) return ''
  return can('displayName')
    ? '修改会写入审计日志。出生日期只用于提醒时的年龄提示；病史与过敏史用于用药风险提示，不参与用量判断。'
    : '当前账号只能补充出生日期；档案名称、病史、过敏史与紧急联系人仍由患者本人或监护人维护。'
})

const age = computed(() => ageText(profile.value?.birthDate))

const load = async () => {
  loading.value = true
  try {
    await profileStore.ensure(true)
  } catch (error) {
    // 忽略
  } finally {
    loading.value = false
  }
}

onMounted(load)

const switchTo = async () => {
  try {
    await auth.switchProfile(profile.value.id)
    reminderStore.reset()
    showSuccessToast('已设为当前档案')
  } catch (error) {
    // 已提示
  }
}

const openEdit = () => {
  const item = profile.value
  editForm.value = {
    displayName: item.displayName || '',
    birthDate: item.birthDate || '',
    medicalHistory: item.medicalHistory || '',
    allergyHistory: item.allergyHistory || '',
    emergencyContactName: item.emergencyContactName || '',
    emergencyContactPhoneMasked: item.emergencyContactPhoneMasked || ''
  }
  if (item.birthDate) dateValue.value = String(item.birthDate).slice(0, 10).split('-')
  showEdit.value = true
}

const onDateConfirm = ({ selectedValues }) => {
  editForm.value.birthDate = selectedValues.join('-')
  showDate.value = false
}

const submitEdit = async () => {
  if (can('displayName') && !editForm.value.displayName.trim()) {
    showToast('请填写档案名称')
    return
  }
  // 只提交有权限的字段，避免把无权字段混进请求
  const payload = {}
  editableFields.value.forEach((field) => {
    const raw = editForm.value[field]
    // 空值传空串而不是 null：后端把 null 当作「本次不改这一项」，
    // 传 null 会让「清空病史/过敏史」被静默忽略（界面提示"内容没有变化"）。
    payload[field] = typeof raw === 'string' ? raw.trim() : (raw ?? '')
  })
  saving.value = true
  try {
    const result = await updateMedicationProfile(profile.value.id, payload)
    if (result?.changed === false) showToast('内容没有变化')
    else showSuccessToast('档案已更新')
    showEdit.value = false
    await profileStore.ensure(true)
  } catch (error) {
    // 请求层已统一提示
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="page page--plain">
    <AppNav title="档案详情" />
    <div class="content">
      <van-skeleton v-if="loading" title :row="5" style="padding: 16px;" />

      <template v-else-if="profile">
        <div class="hero hero--tight">
          <p>{{ PROFILE_TYPE_LABELS[profile.profileType] || profile.profileType }}</p>
          <h1>{{ profile.displayName }}</h1>
          <small>
            {{ isOwner ? '本人档案' : '被授权访问的档案' }}
            <span v-if="age"> · {{ age }}</span>
          </small>
        </div>

        <div class="card card--lift">
          <div class="kv"><span class="kv-label">档案状态</span><span class="kv-value">{{ profile.status === 'ACTIVE' ? '可用' : '已归档' }}</span></div>
          <div class="kv">
            <span class="kv-label">出生日期</span>
            <span class="kv-value">
              {{ profile.birthDate || '未填写' }}
              <span v-if="age" class="muted small">（{{ age }}）</span>
            </span>
          </div>
          <div class="kv"><span class="kv-label">病史</span><span class="kv-value kv-value--wrap">{{ profile.medicalHistory || '未填写' }}</span></div>
          <div class="kv"><span class="kv-label">过敏史</span><span class="kv-value kv-value--wrap">{{ profile.allergyHistory || '未填写' }}</span></div>
          <div class="kv"><span class="kv-label">紧急联系人</span><span class="kv-value">{{ profile.emergencyContactName || '未填写' }}</span></div>
          <div class="kv"><span class="kv-label">联系方式</span><span class="kv-value">{{ profile.emergencyContactPhoneMasked || '未填写' }}</span></div>
          <div class="kv"><span class="kv-label">创建原因</span><span class="kv-value">{{ profile.creationReason }}</span></div>
          <div v-if="profile.updatedBy" class="kv">
            <span class="kv-label">最后修改</span>
            <span class="kv-value">{{ profile.updatedBy }} · {{ formatDateTime(profile.updatedAt) }}</span>
          </div>

          <div class="row-wrap mt-12">
            <van-button size="small" type="primary" :disabled="isCurrent" @click="switchTo">
              {{ isCurrent ? '当前档案' : '设为当前档案' }}
            </van-button>
            <van-button size="small" plain type="primary" @click="router.push('/reminders/new')">添加提醒</van-button>
            <van-button v-if="canEdit" size="small" plain @click="openEdit">编辑档案</van-button>
          </div>

          <p v-if="canEdit && can('displayName')" class="muted small" style="margin: 10px 0 0;">
            档案名称、出生日期、病史、过敏史、紧急联系人与联系方式可以修改；病史与过敏史会用于问答的用药风险提示，请只填写本人已确认的信息。创建原因与档案类型在创建时写入审计日志，不支持修改。
          </p>
          <p v-if="canEdit && !can('displayName')" class="muted small" style="margin: 10px 0 0;">
            当前账号只能补充出生日期；档案名称、归属与紧急联系人仍由患者本人或监护人维护。
          </p>
        </div>

        <div class="section-title">该档案的用药入口</div>
        <div class="card card--flat" style="padding: 0;">
          <van-cell title="用药提醒" label="查看、确认或延后本人的服药任务" icon="clock-o" is-link @click="router.push('/reminders')" />
          <van-cell title="服药记录" label="不可覆盖的服药事实记录" icon="records" is-link @click="router.push('/records')" />
          <van-cell title="录入用药计划" label="整理线下医嘱或非处方药说明，核对后生成计划" icon="edit" is-link @click="router.push('/plan-assistant')" />
        </div>

      </template>

      <EmptyState v-else title="档案不存在或无权访问" description="请返回档案列表重新选择" icon="warning-o" />
    </div>

    <van-popup v-model:show="showEdit" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>编辑档案</span></div>
        <van-cell-group inset>
          <van-field
            v-if="can('displayName')"
            v-model="editForm.displayName"
            label="档案名称"
            placeholder="例如：本人或家人的称呼"
          />
          <van-field
            v-if="can('birthDate')"
            :model-value="editForm.birthDate"
            label="出生日期"
            placeholder="用于提醒时的年龄提示"
            readonly
            is-link
            @click="showDate = true"
          />
          <van-field
            v-if="can('medicalHistory')"
            v-model="editForm.medicalHistory"
            label="病史"
            type="textarea"
            rows="2"
            autosize
            maxlength="1000"
            placeholder="已确诊疾病、长期用药等；没有可留空"
            show-word-limit
          />
          <van-field
            v-if="can('allergyHistory')"
            v-model="editForm.allergyHistory"
            label="过敏史"
            type="textarea"
            rows="2"
            autosize
            maxlength="1000"
            placeholder="药物或食物过敏，例如：青霉素过敏"
            show-word-limit
          />
          <van-field
            v-if="can('emergencyContactName')"
            v-model="editForm.emergencyContactName"
            label="紧急联系人"
            placeholder="紧急联系人称呼"
          />
          <van-field
            v-if="can('emergencyContactPhoneMasked')"
            v-model="editForm.emergencyContactPhoneMasked"
            label="联系方式"
            placeholder="建议填写掩码形式，如 138****0000"
          />
        </van-cell-group>
        <p class="muted small" style="margin: 10px 0 0;">{{ editHint }}</p>
        <p class="muted small" style="margin: 6px 0 0;">创建原因与档案类型属于创建时的留痕信息，此处不提供修改。</p>
        <div class="row mt-16">
          <van-button block round plain @click="showEdit = false">取消</van-button>
          <van-button block round type="primary" :loading="saving" @click="submitEdit">保存</van-button>
        </div>
      </div>
    </van-popup>

    <van-popup v-model:show="showDate" position="bottom" round>
      <van-date-picker
        v-model="dateValue"
        title="选择出生日期"
        :min-date="new Date(1900, 0, 1)"
        :max-date="new Date()"
        @confirm="onDateConfirm"
        @cancel="showDate = false"
      />
    </van-popup>
  </div>
</template>

<style scoped>
/* 病史/过敏史是多行自由文本，右对齐会挤成窄条，这里改为左对齐、限高滚动 */
.kv-value--wrap { text-align: left; white-space: pre-wrap; line-height: 1.6; max-height: 120px; overflow-y: auto; }
</style>
