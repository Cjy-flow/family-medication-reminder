<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showSuccessToast } from 'vant'
import PostponeSheet from './PostponeSheet.vue'
import { useReminderTicker } from '../composables/useReminderTicker'
import { reminderPrefs } from '../utils/preferences'
import { formatDuration, formatTime } from '../utils/format'
import { confirmAndRecordMedication } from '../utils/confirmMedicationAction'

/**
 * 页内提醒条。
 * 到期扫描命中后固定在视口底部弹出，不依赖浏览器通知授权，
 * 因此即使通知被拒绝、浏览器不支持或处于非安全上下文，提醒依然送得到。
 */
const router = useRouter()
const { dueTasks, act, dismiss } = useReminderTicker()

const busy = ref(false)
const postponeSheet = ref(null)

const visible = computed(() => reminderPrefs.inPage && dueTasks.value.length > 0)
const current = computed(() => dueTasks.value[0] || null)
const extra = computed(() => Math.max(0, dueTasks.value.length - 1))
/** 试用项没有真实任务编号，只能关闭，不能确认或延后 */
const isPreview = computed(() => Boolean(current.value?.preview))
/** 剩余可延后次数来自服务端；试用项没有该字段，给默认值即可 */
const postponeRemaining = computed(() => current.value?.postponeRemaining ?? 2)

const onAct = async (action, payload = {}) => {
  if (busy.value || !current.value) return
  const task = current.value
  const data = { action, ...payload }
  busy.value = true
  try {
    const outcome = await confirmAndRecordMedication(task, data, () => act(task, data),
      { stillCurrent: () => current.value?.id === task.id && !isPreview.value })
    if (!outcome.confirmed) return
    showSuccessToast(
      action === 'POSTPONED'
        ? `已延后 ${formatDuration(payload.postponeMinutes || 30)}，并生成新的提醒任务`
        : '已记录服药情况'
    )
  } catch (error) {
    // 请求层已统一提示
  } finally {
    busy.value = false
  }
}

const onPostpone = (minutes) => onAct('POSTPONED', { postponeMinutes: minutes })

const openDetail = () => {
  if (!current.value || isPreview.value) return
  router.push(`/reminders/${current.value.id}`)
}
</script>

<template>
  <transition name="slide-up">
    <div v-if="visible" class="reminder-alert" role="alert">
      <div class="reminder-alert-head">
        <van-icon name="clock-o" />
        <strong>该服药了</strong>
        <span class="muted small">{{ formatTime(current.scheduledAt) }}</span>
        <van-icon name="cross" class="reminder-alert-close" @click="dismiss(current)" />
      </div>

      <div class="reminder-alert-body" @click="openDetail">
        <p class="reminder-alert-name">{{ current.medicineName }}</p>
        <p class="muted small">{{ [current.dosageText, current.frequencyText].filter(Boolean).join(' · ') }}</p>
        <p v-if="current.sourceLabel" class="muted small">{{ current.sourceLabel }}</p>
      </div>

      <p v-if="extra" class="muted small" style="margin: 8px 0 0;">
        还有 {{ extra }} 条提醒已到时间，可在提醒页统一处理。
      </p>

      <div v-if="isPreview" class="row mt-12">
        <van-button block round type="primary" @click="dismiss(current)">知道了</van-button>
      </div>
      <div v-else class="row mt-12">
        <van-button block round type="primary" :loading="busy" @click="onAct('TAKEN')">确认服药</van-button>
        <van-button block round plain :disabled="busy" @click="postponeSheet.open()">延后</van-button>
      </div>
    </div>
  </transition>

  <PostponeSheet ref="postponeSheet" :task="current" :remaining="postponeRemaining" @select="onPostpone" />
</template>
