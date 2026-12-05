<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AdminLayout from './layouts/AdminLayout.vue'
import { useAuthStore } from './stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

/**
 * 首次导航完成前，route 仍是初始位置，meta 里没有 layout 标记。
 * 若此时就按 meta 判断布局，硬刷新管理后台页面会先闪一下错误的骨架。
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

const isAdminLayout = computed(() => route.meta.layout === 'admin')
</script>

<template>
  <template v-if="bootstrapped">
    <AdminLayout v-if="isAdminLayout">
      <router-view :key="auth.token" />
    </AdminLayout>
    <router-view v-else :key="auth.token" />
  </template>
</template>
