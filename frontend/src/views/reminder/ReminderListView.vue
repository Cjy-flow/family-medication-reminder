<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import AppTabbar from '../../components/AppTabbar.vue'
import ProfileSwitcher from '../../components/ProfileSwitcher.vue'
import StatusTag from '../../components/StatusTag.vue'
import EmptyState from '../../components/EmptyState.vue'
import { useReminderTicker } from '../../composables/useReminderTicker'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'
import { formatDayLabel, formatTime, groupByTimeSlot } from '../../utils/format'

const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()
const { dueTasks } = useReminderTicker()

const switcher = ref(null)
const active = ref('all')

/** 已到点且尚未确认的任务，用于在列表里做轻量强调；随扫描周期自动刷新 */
const dueIds = computed(() => new Set(dueTasks.value.map((task) => task.id)))

const tabs = [
  { key: 'all', label: '全部' },
  { key: 'PENDING', label: '待服药' },
  { key: 'POSTPONED', label: '已延后' },
  { key: 'COMPLETED', label: '已服用' },
  { key: 'MISSED', label: '漏服' }
]

const filtered = computed(() =>
  active.value === 'all' ? reminderStore.items : reminderStore.items.filter((item) => item.status === active.value)
)

/**
 * 先按天分组，再在每天内部按「服药时间」归并成时间槽。
 *
 * 多份计划并行时同一时刻会有多条提醒，平铺出来只差药名、扫一眼分不清；
 * 归到同一个时间槽后时间只出现一次，下面各计划一行、各自独立的状态。
 */
const groups = computed(() => {
  const map = new Map()
  filtered.value.forEach((task) => {
    const label = formatDayLabel(task.scheduledAt)
    if (!map.has(label)) map.set(label, [])
    map.get(label).push(task)
  })
  return Array.from(map.entries()).map(([label, items]) => ({ label, slots: groupByTimeSlot(items) }))
})

const load = async () => {
  try {
    await profileStore.ensure()
    await reminderStore.load(true)
  } catch (error) {
    // 忽略加载错误
  }
}

onMounted(load)

/*
 * 档案换了就必须立刻换人，不能只在 onMounted 拉一次。
 *
 * 日历页早就有这一步（ReminderCalendarView 的 watch），提醒列表页漏了：
 * 漏掉之后唯一的补拉是到期扫描那个 20 秒的 tick，于是切换后要等 0～20 秒；
 * 更糟的是那个扫描可以用 VITE_REMINDER_TICKER=false 关掉，关掉后本页就再也不会刷新。
 *
 * 与弹层里的那次加载会重叠，代价是多一次请求；换来的是"不依赖调用方是否记得刷新"——
 * 切换入口有 5 处，靠调用方自觉迟早会漏一个。
 */
watch(() => auth.profileId, () => { load() })
</script>

<template>
  <div class="page">
    <div class="hero hero--tight">
      <p>当前用药档案</p>
      <h1>{{ profileStore.current?.displayName || '未选择档案' }}</h1>
      <small>今日待服药 {{ reminderStore.pendingToday.length }} 条 · 今日共 {{ reminderStore.today.length }} 条</small>
      <div class="hero-meta">
        <div class="meta-item" @click="switcher.open()"><strong>切换</strong><span>用药档案</span></div>
        <div class="meta-item" @click="router.push('/plans/import')"><strong>添加</strong><span>录入用药计划</span></div>
        <div class="meta-item" @click="router.push('/records')"><strong>查看</strong><span>服药记录</span></div>
        <div class="meta-item" @click="router.push('/calendar')"><strong>日历</strong><span>服药周期</span></div>
        <div class="meta-item" @click="router.push('/plans/invitation')"><strong>家庭计划码</strong><span>接收家人代录计划</span></div>
        <div class="meta-item" @click="router.push('/reminder-channels')"><strong>提醒方式</strong><span>日历、语音与短信</span></div>
        <div class="meta-item" @click="router.push('/reminders/plans')"><strong>调整计划</strong><span>按计划管理</span></div>
        <div class="meta-item" @click="router.push('/reminders/plan-history')"><strong>过往计划</strong><span>历史记录与溯源</span></div>
      </div>
    </div>

    <div class="card card--lift" style="padding: 0;">
      <div class="row-wrap" style="padding: 12px 16px 0;">
        <span
          v-for="tab in tabs"
          :key="tab.key"
          class="chip"
          :class="active === tab.key ? 'chip--brand' : 'chip--plain'"
          @click="active = tab.key"
        >
          {{ tab.label }}
        </span>
      </div>

      <van-skeleton v-if="reminderStore.loading && !reminderStore.items.length" title :row="4" style="padding: 16px;" />

      <template v-else-if="groups.length">
        <div v-for="group in groups" :key="group.label">
          <div class="muted small" style="padding: 12px 16px 4px; background: #fafbfd;">{{ group.label }}</div>
          <template v-for="slot in group.slots" :key="slot.time">
            <!--
              同一时间有多条提醒：时间只出现一次，下面每个用药计划一行、各自独立的状态。
              平铺的话同一时刻会排出好几行只差药名的条目，看不出是并行计划还是重复显示。
            -->
            <div v-if="slot.shared" class="slot-head">
              <span class="slot-time">{{ slot.time }}</span>
              <span class="slot-count">{{ slot.items.length }} 个用药计划</span>
            </div>
            <div
              v-for="task in slot.items"
              :key="task.id"
              class="list-cell"
              :class="{
                'list-cell--due': dueIds.has(task.id),
                'list-cell--history': task.planDeletedAt,
                'list-cell--in-slot': slot.shared
              }"
              @click="router.push(`/reminders/${task.id}`)"
            >
              <!-- 只有一条提醒时保留时间图标；归到槽里的条目时间已在上方给出 -->
              <div v-if="!slot.shared" class="icon reminder-time">{{ formatTime(task.scheduledAt) }}</div>
              <div class="body">
                <h4>
                  {{ task.medicineName }}
                  <span v-if="dueIds.has(task.id)" class="due-flag">已到点</span>
                  <!-- 已删除计划的残留记录必须和在建计划区分开，否则会被当成"还在生效的提醒" -->
                  <span v-if="task.planDeletedAt" class="plan-flag">计划已删除</span>
                </h4>
                <p>{{ task.dosageText }} · {{ task.frequencyText }}</p>
                <p class="small">{{ task.sourceLabel }}</p>
              </div>
              <StatusTag :status="task.status" />
            </div>
          </template>
        </div>
      </template>

      <EmptyState v-else title="暂无该状态的提醒" description="可点击下方按钮添加 OTC 用药提醒" icon="clock-o" />
    </div>

    <div class="stack mt-16">
      <div class="notice notice--plain">
        <van-icon name="info-o" />
        <span>同一提醒不会被重复确认；延后会生成一条新的提醒任务，原记录不可覆盖。</span>
      </div>
      <van-button block round type="primary" icon="plus" @click="router.push('/plans/import')">录入用药计划</van-button>
    </div>

    <AppTabbar active="reminders" />
    <ProfileSwitcher ref="switcher" />
  </div>
</template>
