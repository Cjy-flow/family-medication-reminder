<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog } from 'vant'
import BrandMark from './BrandMark.vue'
import { useAuthStore } from '../stores/auth'
import { useProfileStore } from '../stores/profile'
import { useReminderStore } from '../stores/reminder'
import { useNotificationStore } from '../stores/notifications'
import { PROFILE_TYPE_LABELS, roleText } from '../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()
const notifications = useNotificationStore()

/** 常用功能：所有角色都有 */
const mainMenus = [
  { key: 'home', label: '首页', icon: 'wap-home-o', to: '/' },
  // 与底部导航保持同一顺序：消息紧跟首页
  { key: 'messages', label: '消息', icon: 'envelop-o', to: '/notifications' },
  { key: 'reminders', label: '用药提醒', icon: 'clock-o', to: '/reminders' },
  { key: 'ai', label: '智能问答', icon: 'chat-o', to: '/ai' },
  { key: 'plan-assistant', label: '计划录入助手', icon: 'edit', to: '/plan-assistant' },
  { key: 'profiles', label: '用药档案', icon: 'notes-o', to: '/profiles' },
  { key: 'records', label: '服药记录', icon: 'records', to: '/records' },
  { key: 'statistics', label: '用药统计', icon: 'chart-trending-o', to: '/statistics' },
  { key: 'medicines', label: '药品知识', icon: 'bookmark-o', to: '/medicines' },
  { key: 'family', label: '家庭与照护', icon: 'friends-o', to: '/family' },
  { key: 'prescriptions', label: '家庭计划码', icon: 'orders-o', to: '/plans/invitation' }
]

const roleMenus = computed(() => {
  const list = []
  if (auth.isAdmin) list.push({ key: 'admin', label: '管理后台', icon: 'setting-o', to: '/admin' })
  list.push({ key: 'me', label: '我的', icon: 'user-o', to: '/profile' })
  list.push({ key: 'safety', label: '安全边界', icon: 'shield-o', to: '/safety' })
  return list
})

const isActive = (path) => (path === '/' ? route.path === '/' : route.path.startsWith(path))

const logout = async () => {
  try {
    await showConfirmDialog({ title: '退出登录', message: '退出后需要重新登录才能查看用药信息。' })
  } catch (error) {
    return
  }
  await auth.signOut()
  profileStore.items = []
  profileStore.loaded = false
  reminderStore.reset()
  router.replace('/login')
}
</script>

<template>
  <!-- 仅在 ≥1024px 的桌面端显示，移动端由底部 tabbar 负责导航 -->
  <aside class="app-sidebar">
    <div class="sb-brand">
      <BrandMark class="sb-logo" :size="30" :radius="9" :tile="false" />
      <div class="sb-brand-text">
        <strong>家庭用药提醒</strong>
        <small>家庭用药管理与提醒</small>
      </div>
    </div>

    <div class="sb-user">
      <p class="sb-user-name">{{ auth.displayName }}</p>
      <p class="sb-user-role">{{ roleText(auth.roles) || '普通用户' }}</p>
      <p v-if="profileStore.current" class="sb-user-profile">
        当前档案：{{ profileStore.current.displayName }}
        <span class="muted">（{{ PROFILE_TYPE_LABELS[profileStore.current.profileType] || '-' }}）</span>
      </p>
      <p v-else class="sb-user-profile muted">当前档案：未选择</p>
    </div>

    <nav class="sb-nav">
      <router-link
        v-for="item in mainMenus"
        :key="item.key"
        :to="item.to"
        class="sb-item"
        :class="{ 'is-active': isActive(item.to) }"
      >
        <van-icon :name="item.icon" />
        <span>{{ item.label }}</span>
        <span v-if="item.key === 'messages' && notifications.unread" class="sb-badge">
          {{ notifications.unread > 99 ? '99+' : notifications.unread }}
        </span>
      </router-link>
    </nav>

    <p class="sb-sep">账户与帮助</p>
    <nav class="sb-nav">
      <router-link
        v-for="item in roleMenus"
        :key="item.key"
        :to="item.to"
        class="sb-item"
        :class="{ 'is-active': isActive(item.to) }"
      >
        <van-icon :name="item.icon" />
        <span>{{ item.label }}</span>
      </router-link>
    </nav>

    <div class="sb-foot">
      <a class="sb-item sb-item--danger" @click="logout">
        <van-icon name="cross" />
        <span>退出登录</span>
      </a>
      <p class="sb-version">校内教学原型 · 数据均为虚构</p>
    </div>
  </aside>
</template>
