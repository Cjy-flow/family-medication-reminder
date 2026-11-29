<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppTabbar from '../components/AppTabbar.vue'
import ProfileSwitcher from '../components/ProfileSwitcher.vue'
import StatusTag from '../components/StatusTag.vue'
import EmptyState from '../components/EmptyState.vue'
import { useReminderTicker } from '../composables/useReminderTicker'
import { useAuthStore } from '../stores/auth'
import { useProfileStore } from '../stores/profile'
import { useReminderStore } from '../stores/reminder'
import { useNotificationStore } from '../stores/notifications'
import { PROFILE_TYPE_LABELS, formatTime, groupByTimeSlot, roleText } from '../utils/format'

const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()
const notifications = useNotificationStore()
const unreadBadge=computed(()=>notifications.unread ? (notifications.unread>99 ? '99+' : notifications.unread) : undefined)
const { dueTasks } = useReminderTicker()

const switcher = ref(null)
const loading = ref(true)

const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 6) return '夜深了，注意休息'
  if (hour < 11) return '早上好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

const entries = computed(() => {
  const list = [
    { key: 'profiles', label: '用药档案', icon: 'notes-o', to: '/profiles' },
    { key: 'reminders', label: '用药提醒', icon: 'clock-o', to: '/reminders' },
    // 日历单独给入口：提醒页回答"现在该吃什么"，日历回答"这段时间吃得怎么样"，两件事不该互相找
    { key: 'calendar', label: '服药日历', icon: 'calendar-o', to: '/calendar' },
    { key: 'records', label: '服药记录', icon: 'records', to: '/records' },
    { key: 'statistics', label: '用药统计', icon: 'chart-trending-o', to: '/statistics' },
    { key: 'medicines', label: '药品知识', icon: 'bookmark-o', to: '/medicines' },
    { key: 'family', label: '家庭与照护', icon: 'friends-o', to: '/family' },
    { key: 'prescriptions', label: '家庭计划码', icon: 'orders-o', to: '/plans/invitation' },
    { key: 'import', label: '计划录入助手', icon: 'photograph', to: '/plan-assistant' },
    { key: 'ai', label: '智能问答', icon: 'chat-o', to: '/ai' },
    { key: 'safety', label: '安全边界', icon: 'shield-o', to: '/safety' }
  ]
  if (auth.isAdmin) list.push({ key: 'admin', label: '管理后台', icon: 'setting-o', to: '/admin' })
  return list
})

/**
 * 首页只展示今天靠前的几条，但**按时间槽整体取**。
 *
 * 截断到某个槽的中间会让"08:00 两条"只剩一条，看起来像是漏了一条提醒——
 * 比少显示一条更糟。所以按槽累加，放不下就整槽不取。
 */
const todaySlots = computed(() => {
  const slots = groupByTimeSlot(reminderStore.today)
  const picked = []
  let rows = 0
  slots.forEach((slot) => {
    if (rows && rows + slot.items.length > 4) return
    picked.push(slot)
    rows += slot.items.length
  })
  return picked
})

/** 已到点且尚未确认的任务：首页顶部直接给出入口，不必等用户自己翻列表 */
const dueIds = computed(() => new Set(dueTasks.value.map((task) => task.id)))
const dueCount = computed(() => dueIds.value.size)

onMounted(async () => {
  notifications.refresh()
  try {
    await auth.ensureUser()
    await profileStore.ensure()
    await reminderStore.load(true)
  } catch (error) {
    // 演示模式下依然可以浏览页面
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div class="page page--home">
    <div class="hero">
      <div class="hero-top">
        <p>{{ greeting }}，{{ auth.displayName }}</p>
        <div class="home-header-actions">
        <button type="button" class="hero-action" @click="router.push('/plans/invitation')">
          <van-icon name="invitation" />
          <span>家庭计划码</span>
        </button>
        <button type="button" class="home-message-button" :aria-label="notifications.unread ? `消息，${notifications.unread}条未读` : '消息'" title="消息" @click="router.push('/notifications')"><van-badge :content="unreadBadge" :show-zero="false"><van-icon name="envelop-o" /></van-badge></button>
        </div>
      </div>
      <h1>用药信息一目了然</h1>
      <small>本系统用于家庭用药记录与提醒，不提供诊断、处方或剂量建议。</small>
      <div class="hero-meta">
        <!--
          三张卡片都做成入口，而不是只让"可访问档案"能点。
          同一行里外形完全相同、有的能点有的不能，是最容易被反复试探的陷阱：
          用户会挨个戳一遍，戳不动的那两个被当成"坏了"。
        -->
        <div class="meta-item" @click="router.push('/reminders')"><strong>{{ reminderStore.pendingToday.length }}</strong><span>今日待服药</span></div>
        <div class="meta-item" @click="router.push('/reminders')"><strong>{{ reminderStore.missedToday.length }}</strong><span>今日漏服</span></div>
        <div class="meta-item" @click="router.push('/profiles')"><strong>{{ profileStore.items.length }}</strong><span>可访问档案</span></div>
      </div>
    </div>

    <div v-if="dueCount" class="notice notice--warn" style="margin-bottom: 12px;">
      <van-icon name="clock-o" />
      <span>有 {{ dueCount }} 条用药提醒已到时间，可前往「用药提醒」确认或延后。</span>
    </div>

    <!-- home-grid：移动端为普通纵向排列；桌面端（≥1024px）变为两列栅格 -->
    <div class="home-grid">
      <section class="panel">
        <div class="card card--lift">
          <div class="card-title">
            <span>当前用药档案</span>
            <span class="link" @click="switcher.open()">切换</span>
          </div>
          <template v-if="profileStore.current">
            <div class="row-between">
              <div class="grow">
                <p class="strong" style="margin: 0 0 4px;">{{ profileStore.current.displayName }}</p>
                <p class="muted small" style="margin: 0;">
                  {{ PROFILE_TYPE_LABELS[profileStore.current.profileType] || profileStore.current.profileType }}
                  · {{ profileStore.current.relationLabel || '被授权档案' }}
                </p>
              </div>
              <van-tag round plain type="primary">{{ auth.roles.length ? roleText(auth.roles) : '普通用户' }}</van-tag>
            </div>
            <p v-if="profileStore.current.emergencyContactName" class="muted small mt-8" style="margin-bottom: 0;">
              紧急联系人：{{ profileStore.current.emergencyContactName }}（{{ profileStore.current.emergencyContactPhoneMasked || '未填写' }}）
            </p>
          </template>
          <p v-else class="muted small" style="margin: 0;">暂无可用档案，请先创建或联系管理员授权。</p>
        </div>
      </section>

      <section class="panel">
        <div class="section-title">今日用药提醒</div>
        <div class="card card--flat" style="padding: 0;">
          <template v-if="todaySlots.length">
            <template v-for="slot in todaySlots" :key="slot.time">
              <!-- 同一时间有多个计划并行时，时间只出现一次，下面各计划一行 -->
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
                <div v-if="!slot.shared" class="icon reminder-time">{{ formatTime(task.scheduledAt) }}</div>
                <div class="body">
                  <h4>
                    {{ task.medicineName }}
                    <span v-if="dueIds.has(task.id)" class="due-flag">已到点</span>
                    <span v-if="task.planDeletedAt" class="plan-flag">计划已删除</span>
                  </h4>
                  <p>{{ task.dosageText }} · {{ task.sourceLabel }}</p>
                </div>
                <StatusTag :status="task.status" />
              </div>
            </template>
            <div class="center" style="padding: 12px;">
              <span class="link text-brand small" @click="router.push('/reminders')">查看全部提醒</span>
            </div>
          </template>
          <EmptyState v-else title="今天暂无用药提醒" description="可在“用药提醒”页面添加 OTC 提醒" icon="clock-o" />
        </div>
      </section>

      <section class="panel panel--full">
        <div class="section-title">功能入口</div>
        <div class="card card--flat">
          <div class="quick-grid">
            <div v-for="entry in entries" :key="entry.key" class="quick" @click="router.push(entry.to)">
              <div class="quick-icon"><van-icon :name="entry.icon" /></div>
              <span>{{ entry.label }}</span>
            </div>
          </div>
        </div>
      </section>
    </div>

    <div class="stack mt-16">
      <div class="notice">
        <van-icon name="info-o" />
        <span>智能问答只使用你已授权的数据，且不会替你写入提醒；所有提醒都需要你本人确认。</span>
      </div>
    </div>

    <AppTabbar active="home" />
    <ProfileSwitcher ref="switcher" />
  </div>
</template>

<style scoped>
.hero-top > p { flex:1; min-width:0; overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.home-header-actions { display:flex; align-items:center; gap:8px; flex:none; }
.home-message-button { display:grid; place-items:center; flex:none; width:32px; height:32px; padding:0; border:1px solid #ffffff73; border-radius:50%; background:#ffffff29; color:#fff; font-size:20px; cursor:pointer; -webkit-tap-highlight-color:transparent; }
.home-message-button:active { background:#ffffff57; }
.home-message-button:focus-visible { outline:2px solid #fff; outline-offset:3px; }
.home-message-button :deep(.van-badge) { font-size:9px; min-width:14px; line-height:12px; padding:0 3px; }
</style>
