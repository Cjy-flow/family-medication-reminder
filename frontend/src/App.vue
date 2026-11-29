<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import DemoBanner from './components/DemoBanner.vue'
import AppSidebar from './components/AppSidebar.vue'
import ReminderAlert from './components/ReminderAlert.vue'
import AiFloatingBall from './components/AiFloatingBall.vue'
import { aiFloatingPreferences, setAiFloatingOwner } from './utils/aiFloatingPreferences'
import AdminLayout from './layouts/AdminLayout.vue'
import { useReminderTicker } from './composables/useReminderTicker'
import { useAuthStore } from './stores/auth'
import { useNotificationStore } from './stores/notifications'
import { useSessionMonitor } from './composables/useSessionMonitor'
import { useKeyboardViewport } from './composables/useKeyboardViewport'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const ticker = useReminderTicker()
const notifications = useNotificationStore()
useSessionMonitor()
useKeyboardViewport()
watch(()=>auth.user?.id,setAiFloatingOwner,{immediate:true,flush:'sync'})
const showAiFloatingBall=computed(()=>auth.loggedIn && Boolean(auth.user?.id) && !auth.user?.mustChangePassword && route.meta.layout !== 'admin' && !route.meta.bare && !['/login','/register'].includes(route.path) && aiFloatingPreferences.enabled)

/**
 * 首次导航完成前，route 仍是初始位置，meta 里没有 layout 标记。
 * 若此时就按 meta 判断布局，硬刷新管理后台页面会先渲染出业务系统的骨架
 * （左侧导航栏闪一下），因此首帧只显示演示数据条，等路由就绪再决定用哪套布局。
 */
const bootstrapped = ref(false)

onMounted(async () => {
  if (auth.loggedIn) auth.ensureUser().catch(() => {})
  try {
    await router.isReady()
  } finally {
    bootstrapped.value = true
  }
})

/**
 * 到期扫描只在登录后运行：它需要令牌与当前档案才能取到提醒列表，
 * 且提醒应该在任何页面都能弹出，所以放在根组件而不是某个页面上。
 * 退出登录必须停掉，否则定时器会带着已失效的令牌继续请求。
 */
watch(
  () => auth.loggedIn,
  (loggedIn) => {
    if (loggedIn) {
      ticker.start()
      // 未读角标要在任何页面都正确，所以在根组件登录后取一次
      notifications.refresh()
    } else {
      ticker.stop()
      notifications.reset()
    }
  },
  { immediate: true }
)

// 管理后台（/admin/*）使用独立的桌面布局，不再复用业务系统的侧栏与底部导航
const isAdminLayout = computed(() => route.meta.layout === 'admin')

/*
 * 桌面端左侧导航：登录后显示，登录/注册页、管理后台与"强制改密"页不显示。
 *
 * 强制改密页刻意不给侧栏：这时候除了改密什么都不能做（后端会拦），
 * 侧栏上的每一个入口点下去都只会被弹回来，白白让人以为系统坏了。
 */
const showSidebar = computed(
  () => auth.loggedIn && !isAdminLayout.value && !route.meta.bare && !['/login', '/register'].includes(route.path)
)
</script>

<template>
  <DemoBanner />
  <ReminderAlert />
  <template v-if="bootstrapped">
    <AppSidebar v-if="showSidebar" />
    <AdminLayout v-if="isAdminLayout">
      <router-view :key="auth.token" />
    </AdminLayout>
    <router-view v-else :key="auth.token" />
    <AiFloatingBall v-if="showAiFloatingBall" :key="auth.user.id" />
  </template>
</template>
