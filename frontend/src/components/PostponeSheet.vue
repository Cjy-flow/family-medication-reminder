<script setup>
import { computed, ref } from 'vue'
import { showToast } from 'vant'
import { missedWindowMinutes } from '../utils/preferences'
import { formatDuration, formatTime } from '../utils/format'

/**
 * 延后时长选择。
 *
 * 预设只覆盖最常见的情况，用户可以「自定义」任意分钟数——
 * 现实里"我 40 分钟后才有空吃"比"延后 30 或 60 分钟"常见得多。
 *
 * **上限来自漏服判定窗口**：延后只能把这一剂药在窗口内往后挪，
 * 不能推到"系统已经认为漏服"的时点之后。
 * 窗口起点是这一剂药的**原定时间**（服务端随任务下发的 doseOriginAt），
 * 不是当前任务的 scheduledAt——否则每延后一次窗口就重置一次，等于可以无限拖延。
 *
 * 剩余次数与上限由服务端给出（task.postponeRemaining），这里只负责展示与提前拦截，
 * 真正的规则校验仍在服务端，避免前后端各写一套。
 */
const props = defineProps({
  /** 当前这一条提醒：取剩余次数、原定时间与延后窗口 */
  task: { type: Object, default: null },
  /** 这条提醒还能延后几次，来自服务端返回的 postponeRemaining */
  remaining: { type: Number, default: 2 }
})

const emit = defineEmits(['select'])

const CUSTOM_MAX_MINUTES = 12 * 60

const show = ref(false)
const showCustom = ref(false)
const customMinutes = ref('45')

const presets = [
  { name: '延后 15 分钟', minutes: 15 },
  { name: '延后 30 分钟', minutes: 30 },
  { name: '延后 60 分钟', minutes: 60 },
  { name: '延后 2 小时', minutes: 120 }
]

const quickCustom = [45, 90, 180]

const exhausted = computed(() => props.remaining <= 0)

/** 漏服判定窗口的截止时刻：这一剂药最晚可以推到什么时候 */
const deadline = computed(() => {
  const origin = props.task?.doseOriginAt || props.task?.scheduledAt
  if (!origin) return null
  const at = new Date(origin).getTime()
  return Number.isNaN(at) ? null : at + missedWindowMinutes() * 60000
})

/**
 * 本次最多还能延后多少分钟；窗口已过时为 0。
 *
 * 必须用"打开时快照的现在"，不能直接在 computed 里调 Date.now()：
 * Date.now() 不是响应式的，computed 首次求值后会被永久缓存，
 * 于是 12:50 打开的弹层到了 13:26 仍显示"还剩 39 分钟"，
 * 甚至还放过了已经超出窗口的选项。
 * 弹层是一次瞬时交互，打开时快照既正确又稳定。
 */
const nowAtOpen = ref(Date.now())

const maxMinutes = computed(() => {
  if (deadline.value === null) return null
  return Math.max(0, Math.floor((deadline.value - nowAtOpen.value) / 60000))
})

const deadlineText = computed(() => (deadline.value ? formatTime(new Date(deadline.value).toISOString()) : ''))
const windowText = computed(() => formatDuration(missedWindowMinutes()))
const expired = computed(() => maxMinutes.value !== null && maxMinutes.value < 1)

const actions = computed(() => [
  ...presets.map((item) => {
    const blocked = maxMinutes.value !== null && item.minutes > maxMinutes.value
    return {
      name: item.name,
      minutes: item.minutes,
      disabled: blocked,
      // 说明为什么不能选，而不是让用户对着灰按钮猜
      subname: blocked ? `超出漏服判定窗口（最晚 ${deadlineText.value}）` : ''
    }
  }),
  // 预设放不下时仍然保留自定义：窗口还剩几分钟时，只有它能用
  { name: '自定义时长…', custom: true, disabled: maxMinutes.value !== null && maxMinutes.value < 1 }
])

const title = computed(() =>
  exhausted.value ? '已到延后次数上限，请确认服药或标记漏服' : `延后本次提醒（还可延后 ${props.remaining} 次）`
)

const open = () => {
  // 先取"现在"，下面所有判断与展示都基于同一时刻
  nowAtOpen.value = Date.now()
  if (exhausted.value) {
    showToast('该提醒已到延后次数上限，请确认服药或标记漏服')
    return
  }
  // 已经超出窗口就不再打开表单：一个所有选项都灰掉的弹层更像是坏了
  if (expired.value) {
    showToast(`已超过漏服判定窗口（${deadlineText.value}），请确认服药或标记漏服`)
    return
  }
  show.value = true
}

const onSelect = (option) => {
  if (option.custom) {
    show.value = false
    // 默认值取"还能延后多少"，用户少调几次；窗口很短时不给出超过上限的默认值
    customMinutes.value = String(Math.max(1, Math.min(45, maxMinutes.value ?? 45)))
    showCustom.value = true
    return
  }
  emit('select', option.minutes)
}

const confirmCustom = () => {
  const minutes = Math.round(Number(customMinutes.value))
  if (!Number.isFinite(minutes) || minutes < 1) {
    showToast('请输入大于 0 的分钟数')
    return
  }
  if (minutes > CUSTOM_MAX_MINUTES) {
    showToast('单次最多延后 12 小时')
    return
  }
  if (maxMinutes.value !== null && minutes > maxMinutes.value) {
    showToast(`超出漏服判定窗口，本剂最多还可延后 ${maxMinutes.value} 分钟`)
    return
  }
  showCustom.value = false
  emit('select', minutes)
}

defineExpose({ open })
</script>

<template>
  <van-action-sheet
    v-model:show="show"
    :actions="actions"
    cancel-text="取消"
    close-on-click-action
    :title="title"
    @select="onSelect"
  >
    <div
      v-if="deadlineText && !exhausted"
      class="muted small"
      style="display: flex; gap: 6px; padding: 0 16px 12px; line-height: 1.6;"
    >
      <van-icon name="clock-o" style="margin-top: 2px;" />
      <span>
        漏服判定时长 {{ windowText }}，这一剂最晚可延后至
        <b>{{ deadlineText }}</b>（还剩 {{ maxMinutes }} 分钟）。
        需要更长延后，请先到「提醒设置」调大漏服判定时长。
      </span>
    </div>

  </van-action-sheet>

  <van-popup v-model:show="showCustom" position="bottom" round>
    <div style="padding: 16px;">
      <div class="card-title"><span>自定义延后时长</span></div>
      <van-field v-model="customMinutes" type="digit" label="延后" placeholder="例如 45" maxlength="4">
        <template #button><span class="muted small">分钟</span></template>
      </van-field>
      <div class="row-wrap" style="margin-top: 10px;">
        <span
          v-for="minutes in quickCustom"
          :key="minutes"
          class="chip chip--plain"
          :style="maxMinutes !== null && minutes > maxMinutes ? 'opacity: .45;' : ''"
          @click="minutes <= (maxMinutes ?? Infinity) && (customMinutes = String(minutes))"
        >
          {{ minutes }} 分钟
        </span>
      </div>
      <p class="muted small" style="margin: 10px 0 0;">
        可填 1 ~ {{ maxMinutes !== null ? Math.min(CUSTOM_MAX_MINUTES, maxMinutes) : CUSTOM_MAX_MINUTES }} 分钟。
        延后只推迟这一剂药，不会改动用药计划；上限就是漏服判定窗口，所以延后本身不会把这一剂变成漏服。
      </p>
      <div class="row mt-16">
        <van-button block round plain @click="showCustom = false">取消</van-button>
        <van-button block round type="primary" @click="confirmCustom">确定延后</van-button>
      </div>
    </div>
  </van-popup>
</template>
