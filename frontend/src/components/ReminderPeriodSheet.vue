<script setup>
import { computed, ref, watch } from 'vue'
import { showSuccessToast } from 'vant'
import { updateReminderPlanCycle } from '../api/reminders'
import { MAX_INTERVAL_DAYS, doseDayCount, intervalLabel } from '../utils/format'

/**
 * 调整用药周期：持续天数 + 服药间隔。
 *
 * 提醒详情页与服药日历都提供这个入口，所以抽成组件：
 * 两处要改的其实是同一件事，各写一份的话，预览算法、影响说明、边界文案会慢慢漂开。
 *
 * 「持续天数」是**日历天数**（周期有多长），「服药间隔」是每隔几天服一次，
 * 两者必须分开：共 30 天、隔日服药 = 约 15 个服药日，不能混为一谈。
 *
 * 组件只负责"取输入 → 调接口 → 回报结果"，列表刷新交给父组件（它才知道该重载什么）。
 */
const props = defineProps({
  show: { type: Boolean, default: false },
  planId: { type: String, default: '' },
  medicineName: { type: String, default: '' },
  startDate: { type: String, default: '' },
  durationDays: { type: Number, default: null },
  intervalDays: { type: Number, default: 1 }
})
const emit = defineEmits(['update:show', 'saved'])

const saving = ref(false)
const form = ref(7)
const intervalForm = ref(1)

/** 每次打开都按所选计划重置，避免沿用上一个计划的数值 */
watch(
  () => [props.show, props.planId, props.durationDays, props.intervalDays],
  () => {
    if (!props.show) return
    form.value = props.durationDays || 7
    intervalForm.value = Math.min(MAX_INTERVAL_DAYS, Math.max(1, Math.round(Number(props.intervalDays) || 1)))
  },
  { immediate: true }
)

const nextDays = computed(() => Math.max(1, Math.round(Number(form.value) || 0)))
const nextInterval = computed(() => Math.min(MAX_INTERVAL_DAYS, Math.max(1, Math.round(Number(intervalForm.value) || 1))))

/** 调整后的周期区间与服药日数量，让改动在保存前就看得见 */
const preview = computed(() => {
  if (!props.startDate) return ''
  const start = new Date(`${props.startDate}T12:00:00`)
  const end = new Date(start)
  end.setDate(end.getDate() + nextDays.value - 1)
  const text = (date) => `${date.getMonth() + 1} 月 ${date.getDate()} 日`
  const doses = doseDayCount(nextDays.value, nextInterval.value)
  return `${text(start)} 起共 ${nextDays.value} 天，至 ${text(end)}；${intervalLabel(nextInterval.value)}服药，共 ${doses} 个服药日`
})

/** 明确告知这次调整会影响什么：补出还是取消待服药提醒 */
const impact = computed(() => {
  const currentDays = props.durationDays
  const currentInterval = Math.max(1, Math.round(Number(props.intervalDays) || 1))
  const parts = []

  if (currentDays && nextDays.value !== currentDays) {
    parts.push(
      nextDays.value > currentDays
        ? `周期延长 ${nextDays.value - currentDays} 天`
        : `周期缩短 ${currentDays - nextDays.value} 天`
    )
  }
  if (nextInterval.value !== currentInterval) {
    parts.push(
      nextInterval.value > currentInterval
        ? `服药间隔由「${intervalLabel(currentInterval)}」改为「${intervalLabel(nextInterval.value)}」，服药日减少`
        : `服药间隔由「${intervalLabel(currentInterval)}」改为「${intervalLabel(nextInterval.value)}」，服药日增加`
    )
  }

  if (!parts.length) return '周期与服药间隔都没有变化。'
  return `${parts.join('；')}；待服药提醒会按新周期补出或取消，已确认或已漏服的记录会保留。`
})

const close = () => emit('update:show', false)

const submit = async () => {
  saving.value = true
  try {
    const result = await updateReminderPlanCycle(props.planId, {
      durationDays: nextDays.value,
      intervalDays: nextInterval.value
    })
    close()
    const parts = []
    if (result?.added) parts.push(`新增 ${result.added} 条`)
    if (result?.restored) parts.push(`恢复 ${result.restored} 条`)
    if (result?.cancelled) parts.push(`取消 ${result.cancelled} 条`)
    showSuccessToast(
      result?.changed === false
        ? '周期没有变化'
        : `周期已设为 ${result.durationDays} 天 · ${intervalLabel(result.intervalDays)}服药${
            parts.length ? `，${parts.join('、')}` : ''
          }`
    )
    emit('saved', result)
  } catch (error) {
    // 请求层已统一提示
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <van-popup :show="show" position="bottom" round @update:show="emit('update:show', $event)">
    <div style="padding: 16px;">
      <div class="card-title"><span>调整用药周期</span></div>
      <van-cell-group inset>
        <van-field :model-value="medicineName" label="药品" readonly />
        <van-field :model-value="startDate || '-'" label="开始日期" readonly />
        <van-cell title="持续天数" :label="preview" center>
          <template #right-icon>
            <van-stepper v-model="form" :min="1" :max="365" integer />
          </template>
        </van-cell>
        <van-cell title="服药间隔" label="1 = 每天，2 = 隔日；天数按周期长度算，剂数由它推导" center>
          <template #right-icon>
            <van-stepper v-model="intervalForm" :min="1" :max="MAX_INTERVAL_DAYS" integer />
          </template>
        </van-cell>
      </van-cell-group>

      <div class="notice notice--warn mt-12">
        <van-icon name="warning-o" />
        <span>
          延长周期、缩短间隔会为新增的服药日补出提醒；缩短周期、拉长间隔会取消不再需要的待服药提醒。
          已经确认、漏服或跳过的记录属于既成事实，不会被删除。
        </span>
      </div>
      <p class="muted small" style="margin: 10px 0 0;">{{ impact }}</p>

      <div class="row mt-16">
        <van-button block round plain @click="close">取消</van-button>
        <van-button block round type="primary" :loading="saving" @click="submit">保存</van-button>
      </div>
    </div>
  </van-popup>
</template>
