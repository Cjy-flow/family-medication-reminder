<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showSuccessToast, showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import MedicinePicker from '../../components/MedicinePicker.vue'
import { listMedicines } from '../../api/medicines'
import { listFamilyRelations } from '../../api/family'
import { createOtcReminder } from '../../api/reminders'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'
import { MAX_INTERVAL_DAYS, PROFILE_TYPE_LABELS, doseDayCount, frequencyLabel, intervalLabel } from '../../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()

const loading = ref(false)
const medicines = ref([])
const relations = ref([])
const selectedMedicine = ref(null)
const showMedicine = ref(false)

const showTime = ref(false)
const editingIndex = ref(0)
const timeValue = ref(['08', '00'])

const showDate = ref(false)
const dateValue = ref([String(new Date().getFullYear()), String(new Date().getMonth() + 1).padStart(2, '0'), String(new Date().getDate()).padStart(2, '0')])

const form = ref({
  profileId: auth.profileId,
  dosageText: '',
  startDate: `${new Date().getFullYear()}-${String(new Date().getMonth() + 1).padStart(2, '0')}-${String(new Date().getDate()).padStart(2, '0')}`,
  durationDays: 0,
  /** 服药间隔：1 = 每天，2 = 隔日，3 = 每 3 天……「持续天数」始终是日历天数 */
  intervalDays: 1
})
const times = ref(['08:00'])

const canAddFor = (profile) => {
  if (!profile) return false
  if (profile.ownerUserId === auth.user?.id) return true
  const relation = relations.value.find(
    (item) => item.profileId === profile.id && item.relatedUserId === auth.user?.id && item.status === 'ACTIVE'
  )
  return Boolean(relation && (relation.authorizations || []).includes('ADD_OTC_REMINDER'))
}

const isSpecial = computed(() => Boolean(selectedMedicine.value?.isSpecial))
const frequencyText = computed(() => frequencyLabel(form.value.intervalDays, times.value.length))
/** 隔日以上时，"每日次数"其实指每个服药日的次数，标签要跟着改，否则会误导 */
const doseCellTitle = computed(() => (Number(form.value.intervalDays) > 1 ? '服药日次数' : '每日次数'))

const todayText = () => {
  const now = new Date()
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}

/**
 * 把「开始日期 + 持续天数 + 服药间隔」换算成可见的周期与剂数。
 * 以前这些字段对后端完全不起作用，用户填了 7 天却在日历上看不到后续几天；
 * 这里先让周期在提交前就看得见。
 *
 * 特别注意「持续天数」和「剂数」是两个量：天数按日历天算（周期有多长），
 * 隔日服药时 30 天只对应约 15 剂——不写清楚，用户会按天数抓药。
 */
const durationHint = computed(() => {
  const days = Math.max(0, Math.floor(Number(form.value.durationDays) || 0))
  const interval = Math.max(1, Math.round(Number(form.value.intervalDays) || 1))
  if (days <= 0) return `填 0 表示长期提醒，${intervalLabel(interval)}按周滚动生成`
  const start = new Date(`${form.value.startDate}T00:00:00`)
  if (Number.isNaN(start.getTime())) return `共 ${days} 天`
  const end = new Date(start)
  end.setDate(end.getDate() + days - 1)
  const text = (date) => `${date.getMonth() + 1} 月 ${date.getDate()} 日`
  const doses = doseDayCount(days, interval) * times.value.length
  return `${text(start)} 起共 ${days} 天，至 ${text(end)}；${intervalLabel(interval)}服药，共 ${doses} 剂`
})

const load = async () => {
  try {
    await profileStore.ensure()
    // auth.profileId 可能已被 ensure() 修正（演示层每次加载都会重建演示档案的 id，
    // localStorage 里会残留上一次的旧 id）。这里以最新列表为准，
    // 否则表单会带着失效的档案 id 提交，被误判成"未获得授权"。
    const ids = profileStore.items.map((item) => item.id)
    if (!form.value.profileId || !ids.includes(form.value.profileId)) {
      form.value.profileId = profileStore.items[0]?.id || ''
    }
    medicines.value = (await listMedicines({})) || []
    relations.value = (await listFamilyRelations({})) || []
    // 从智能问答确认页跳转时，按预设药品初始化表单（模型不直接写库）
    const prefillMedicineId = route.query.medicineId
    if (prefillMedicineId) {
      selectedMedicine.value = medicines.value.find((item) => item.id === prefillMedicineId) || null
    }
    if (typeof route.query.dosageText === 'string') form.value.dosageText = route.query.dosageText
  } catch (error) {
    // 忽略
  }
}

onMounted(load)

/**
 * 重复计划冲突的就地说明。
 *
 * 错误本身由请求层用 toast 提示，但那条提示只活约 2 秒，
 * 而这里要传达的是"哪条计划冲突、该去哪里改"，属于需要照着做的信息，读不完就等于没提示。
 * 所以再就地留一份不会自己消失的说明，直到用户换了药品或重新提交。
 */
const conflictMedicine = ref('')

/**
 * 演示层把错误对象原样抛出，接口层则是 axios 错误，两边都要看。
 * 不去匹配文案：文案随时会改，而匹配文案的分支一旦失效是静默的——
 * 表现就是用户被拦住却看不到该怎么改。
 */
const isPlanConflict = (error) => (error?.code || error?.response?.data?.code) === 'PLAN_CONFLICT'

const pickMedicine = (medicine) => {
  selectedMedicine.value = medicine
  // 换了药品，之前的冲突结论就不再适用
  conflictMedicine.value = ''
  showMedicine.value = false
}

const openTime = (index) => {
  editingIndex.value = index
  timeValue.value = (times.value[index] || '08:00').split(':')
  showTime.value = true
}

const onTimeConfirm = ({ selectedValues }) => {
  times.value[editingIndex.value] = selectedValues.join(':')
  showTime.value = false
}

const onDateConfirm = ({ selectedValues }) => {
  form.value.startDate = selectedValues.join('-')
  showDate.value = false
}

/**
 * 服药次数与时间点一一对应：一天几次就有几个提醒时刻。
 * 分开填会出现"次数=3 但只配了 1 个时间"的矛盾状态，所以次数由时间点数量推导，
 * 通过这里的增减保证两者永远一致。
 */
const DEFAULT_TIMES = ['08:00', '12:00', '18:00', '21:00']
const MAX_DOSES = DEFAULT_TIMES.length

const addTime = () => {
  if (times.value.length >= MAX_DOSES) {
    showToast(`最多设置 ${MAX_DOSES} 个服药时间`)
    return
  }
  times.value.push(DEFAULT_TIMES[times.value.length] || '20:00')
}

const removeTime = (index) => {
  if (times.value.length <= 1) return
  times.value.splice(index, 1)
}

/** 直接改「每日次数」时自动补齐或裁掉服药时间，默认时间可再逐个点开调整 */
const onFrequencyChange = (value) => {
  const target = Math.min(MAX_DOSES, Math.max(1, Math.round(Number(value) || 1)))
  while (times.value.length < target) {
    times.value.push(DEFAULT_TIMES[times.value.length] || '20:00')
  }
  while (times.value.length > target) {
    times.value.splice(times.value.length - 1, 1)
  }
}

const submit = async () => {
  if (!form.value.profileId) {
    showToast('请选择目标用药档案')
    return
  }
  if (!selectedMedicine.value) {
    showToast('请选择需要提醒的药品')
    return
  }
  if (isSpecial.value) {
    showToast('特殊管理药品不能直接创建提醒')
    return
  }
  // 往过去补提醒没有意义；不拦的话服务端会兜底从今天开始，用户选的日子会被静默忽略
  if (form.value.startDate < todayText()) {
    showToast('开始日期不能早于今天')
    return
  }
  const targetProfile = profileStore.items.find((item) => item.id === form.value.profileId)
  if (!targetProfile) {
    showToast('所选用药档案已失效，请在上方重新选择档案')
    return
  }
  if (!canAddFor(targetProfile)) {
    showToast('未获得该档案的“添加 OTC 提醒”授权')
    return
  }
  loading.value = true
  conflictMedicine.value = ''
  try {
    const result = await createOtcReminder({
      profileId: form.value.profileId,
      medicineId: selectedMedicine.value.id,
      dosageText: form.value.dosageText,
      frequencyText: frequencyText.value,
      times: times.value,
      startDate: form.value.startDate,
      durationDays: form.value.durationDays || null,
      intervalDays: form.value.intervalDays
    })
    reminderStore.reset()
    // 首日已过的时间点会被服务端自动记为"跳过"，必须告诉用户，
    // 否则回到列表看到「已跳过」会以为系统出了错。
    const skipped = (result?.tasks || []).filter((task) => task.status === 'SKIPPED').length
    showSuccessToast(skipped ? `提醒已创建，今天已过的 ${skipped} 个时间点自动跳过` : '提醒已创建')
    router.replace('/reminders')
  } catch (error) {
    // 请求层已统一 toast 提示；重复计划冲突涉及"具体去哪里改"，再就地留一份可读完的说明
    if (isPlanConflict(error)) conflictMedicine.value = selectedMedicine.value?.displayName || '该药品'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="page page--plain page--footer">
    <AppNav title="添加 OTC 用药提醒" />
    <div class="content">
      <div class="stack mt-12">
        <div class="notice notice--warn">
          <van-icon name="warning-o" />
          <span>本页面只能添加非处方药（OTC）提醒。处方药与特殊管理药品仅提供资料查阅，系统不提供其计划创建或剂量建议。</span>
        </div>

        <van-cell-group inset title="目标档案">
          <van-radio-group v-model="form.profileId">
            <van-cell
              v-for="profile in profileStore.items"
              :key="profile.id"
              :title="profile.displayName"
              :label="`${PROFILE_TYPE_LABELS[profile.profileType] || profile.profileType} · ${canAddFor(profile) ? '已获照护授权' : '无添加提醒授权'}`"
              clickable
              :class="{ 'text-danger': !canAddFor(profile) }"
              @click="canAddFor(profile) && (form.profileId = profile.id)"
            >
              <template #right-icon>
                <van-radio :name="profile.id" :disabled="!canAddFor(profile)" />
              </template>
            </van-cell>
          </van-radio-group>
        </van-cell-group>

        <van-cell-group inset title="药品">
          <van-field
            :model-value="selectedMedicine ? selectedMedicine.displayName : ''"
            label="选择药品"
            placeholder="从已发布药品目录中选择"
            readonly
            is-link
            @click="showMedicine = true"
          />
          <van-field v-if="selectedMedicine" :model-value="selectedMedicine.categoryName" label="药品分类" readonly />
        </van-cell-group>

        <div v-if="isSpecial" class="notice notice--danger">
          <van-icon name="close" />
          <span>该药品属于特殊管理药品：系统不提供创建提醒的入口，提交将被阻止。</span>
        </div>

        <div v-if="conflictMedicine" class="notice notice--danger">
          <van-icon name="warning-o" />
          <span>
            同一药品在同一时间段只能有一条计划：该档案已有「{{ conflictMedicine }}」的用药计划。
            请到「用药提醒」打开那条计划修改服药时间或周期；两条计划并行会导致同一时刻重复服药。
            若服药日期完全不重叠，可以直接再提交一次。
          </span>
        </div>

        <van-cell-group inset title="提醒计划">
          <van-field
            v-model="form.dosageText"
            label="用法用量"
            placeholder="例如：1 片（按说明书或医嘱填写）"
          />
          <van-cell
            title="服药间隔"
            :label="`1 = 每天，2 = 隔日，最多 30 天；当前：${intervalLabel(form.intervalDays)}服药`"
            center
          >
            <template #right-icon>
              <van-stepper v-model="form.intervalDays" :min="1" :max="MAX_INTERVAL_DAYS" integer />
            </template>
          </van-cell>
          <van-cell :title="doseCellTitle" label="增减次数会自动增删服药时间" center>
            <template #right-icon>
              <van-stepper :model-value="times.length" :min="1" :max="4" integer @change="onFrequencyChange" />
            </template>
          </van-cell>
          <van-field
            v-for="(time, index) in times"
            :key="index"
            :model-value="time"
            :label="`服药时间 ${index + 1}`"
            readonly
            is-link
            @click="openTime(index)"
          >
            <template #button>
              <van-button v-if="times.length > 1" size="mini" plain type="danger" @click.stop="removeTime(index)">删除</van-button>
            </template>
          </van-field>
          <van-cell title="添加服药时间" icon="plus" clickable @click="addTime" />
          <van-field :model-value="form.startDate" label="开始日期" readonly is-link @click="showDate = true" />
          <van-cell title="持续天数" :label="durationHint" center>
            <template #right-icon>
              <van-stepper v-model="form.durationDays" :min="0" :max="365" integer />
            </template>
          </van-cell>
        </van-cell-group>

        <div class="notice notice--plain">
          <van-icon name="info-o" />
          <span>
            「服药间隔」与「持续天数」是两件事：间隔是每隔几天服一次，天数决定周期有多长。
            例如共 30 天、隔日服药约 15 剂。持续天数填 0 表示长期提醒；
            提醒创建后仍需要你本人或监护人在提醒页面确认服药情况。
          </span>
        </div>
      </div>
    </div>

    <div class="footer-bar">
      <div class="inner">
        <van-button round type="primary" :loading="loading" :disabled="isSpecial" @click="submit">
          {{ isSpecial ? '特殊药品不可直接创建' : '创建提醒' }}
        </van-button>
      </div>
    </div>

    <MedicinePicker
      v-model:show="showMedicine"
      :selected-id="selectedMedicine?.id || ''"
      @select="pickMedicine"
    />

    <van-popup v-model:show="showTime" position="bottom" round>
      <van-time-picker v-model="timeValue" title="选择服药时间" @confirm="onTimeConfirm" @cancel="showTime = false" />
    </van-popup>

    <van-popup v-model:show="showDate" position="bottom" round>
      <van-date-picker v-model="dateValue" title="选择开始日期" :min-date="new Date(2020, 0, 1)" @confirm="onDateConfirm" @cancel="showDate = false" />
    </van-popup>
  </div>
</template>
