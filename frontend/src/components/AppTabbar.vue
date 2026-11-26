<script setup>
import { useRouter } from 'vue-router'
defineProps({ active: { type: String, default: 'home' } })
const router=useRouter()

const items = [
  { key: 'home', to: '/', icon: 'wap-home-o', label: '首页' },
  { key: 'reminders', to: '/reminders', icon: 'clock-o', label: '提醒' },
  { key: 'ai', to: '/ai', icon: 'chat-o', label: 'AI助手' },
  { key: 'me', to: '/profile', icon: 'user-o', label: '我的' }
]

</script>

<template>
  <!-- 外层容器用于在桌面端整体隐藏（此时由 AppSidebar 承担导航） -->
  <nav class="app-tabbar-wrap" aria-label="主要导航">
    <van-tabbar class="floating-tabbar" :model-value="active" fixed :border="false" :safe-area-inset-bottom="false">
      <van-tabbar-item
        v-for="item in items"
        :key="item.key"
        :name="item.key"
        @click="router.replace(item.to)"
        :icon="item.icon"
      >
        {{ item.label }}
      </van-tabbar-item>
    </van-tabbar>
  </nav>
</template>
