<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog } from 'vant'
import BrandMark from '../components/BrandMark.vue'
import { useAuthStore } from '../stores/auth'
import { roleText } from '../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

/**
 * 管理后台导航（按业务职责分组，可展开/折叠）。
 * 管理员做的是合规与运营工作，与患者侧的移动端导航不是同一套心智模型，
 * 因此这里独立成一份菜单，不复用 AppSidebar。
 * 分组与重命名只影响前端展示，不改变任何路由 path 与服务端 /api/v1/admin/** 的权限。
 */
const menuGroups = [
  {
    key: 'workspace',
    label: '工作台',
    items: [
      { key: 'overview', label: '概览', icon: 'chart-trending-o', to: '/admin' }
    ]
  },
  {
    key: 'users-security',
    label: '用户与安全',
    items: [
      { key: 'users', label: '用户管理', icon: 'friends-o', to: '/admin/users' },
      { key: 'alarms', label: '安全告警处置', icon: 'warning-o', to: '/admin/alarms' },
      { key: 'audits', label: '审计日志', icon: 'records', to: '/admin/audit-logs' }
    ]
  },
  {
    key: 'knowledge',
    label: '药品知识库',
    items: [
      { key: 'medicines', label: '药品目录', icon: 'shop-o', to: '/admin/medicines' },
      { key: 'leaflets', label: '说明书管理', icon: 'description', to: '/admin/leaflets' },
      { key: 'categories', label: '药品分类', icon: 'label-o', to: '/admin/categories' },
      { key: 'interactions', label: '药物相互作用', icon: 'link-o', to: '/admin/interactions' }
    ]
  },
  {
    key: 'operations',
    label: '运营管理',
    items: [
      { key: 'announcements', label: '公告管理', icon: 'volume-o', to: '/admin/announcements' },
      { key: 'deliveries', label: '投递台账', icon: 'envelop-o', to: '/admin/deliveries' },
      { key: 'ai-review', label: '问答审核', icon: 'chat-o', to: '/admin/ai-review' }
    ]
  }
]

const isActive = (path) => (path === '/admin' ? route.path === '/admin' : route.path.startsWith(path))
const groupOf = (path) => menuGroups.find((g) => g.items.some((item) => isActive(item.to)))

// 分组默认全部展开；当前路由所在分组在路由变化时强制展开，保证直达/刷新都能看到当前菜单。
const openState = reactive({})
menuGroups.forEach((g) => { openState[g.key] = true })
const syncOpen = () => {
  const g = groupOf(route.path)
  if (g) openState[g.key] = true
}
onMounted(syncOpen)
watch(() => route.fullPath, syncOpen)
const isOpen = (key) => !!openState[key]
const toggleGroup = (key) => { openState[key] = !openState[key] }

// 移动端底部导航：固定前四项 + “更多”抽屉（其余菜单）。
const flatMenus = menuGroups.flatMap((g) => g.items)
const mobileKeys = ['overview', 'users', 'alarms', 'audits']
const mobileMenus = mobileKeys.map((k) => flatMenus.find((item) => item.key === k)).filter(Boolean)
const mobileLabels = ['概览', '用户', '告警', '审计']
const moreMenus = flatMenus.filter((item) => !mobileKeys.includes(item.key))
const showMore = ref(false)
const moreActive = computed(() => moreMenus.some((item) => isActive(item.to)))

watch(() => route.fullPath, () => { showMore.value = false })
let desktopQuery
const closeMoreOnDesktop = () => {
  if (desktopQuery.matches) showMore.value = false
}
onMounted(() => {
  desktopQuery = window.matchMedia('(min-width: 1024px)')
  desktopQuery.addEventListener('change', closeMoreOnDesktop)
})
onUnmounted(() => desktopQuery?.removeEventListener('change', closeMoreOnDesktop))

const title = computed(() => route.meta.adminTitle || '管理后台')
const subtitle = computed(() => route.meta.adminSubtitle || '所有处置动作都会写入审计日志')

const backToApp = () => router.push('/admin')

const logout = async () => {
  try {
    await showConfirmDialog({ title: '退出登录', message: '退出后需要重新登录才能查看管理后台。' })
  } catch (error) {
    return
  }
  await auth.signOut()
  router.replace('/admin/login')
}
</script>

<template>
  <div class="admin-shell">
    <aside class="admin-side">
      <div class="admin-side-brand">
        <BrandMark class="admin-side-logo" :size="30" :radius="9" :tile="false" />
        <div>
          <strong>管理后台</strong>
          <small>家庭用药提醒 · 合规与运营</small>
        </div>
      </div>

      <nav class="admin-nav">
        <div v-for="group in menuGroups" :key="group.key" class="admin-nav-group">
          <button
            type="button"
            class="admin-nav-group-title"
            :aria-expanded="isOpen(group.key)"
            :aria-controls="`admin-group-${group.key}`"
            @click="toggleGroup(group.key)"
          >
            <span>{{ group.label }}</span>
            <van-icon :name="isOpen(group.key) ? 'arrow-down' : 'arrow'" class="admin-nav-group-arrow" />
          </button>
          <div :id="`admin-group-${group.key}`" v-show="isOpen(group.key)" class="admin-nav-group-items">
            <router-link
              v-for="item in group.items"
              :key="item.key"
              :to="item.to"
              class="admin-nav-item"
              :class="{ 'is-active': isActive(item.to) }"
            >
              <van-icon :name="item.icon" />
              <span>{{ item.label }}</span>
            </router-link>
          </div>
        </div>
      </nav>

      <div class="admin-side-foot">
        <p class="admin-side-user">{{ auth.displayName }}</p>
        <p class="admin-side-role">{{ roleText(auth.roles) || '管理员' }}</p>
        <p class="admin-side-note">管理员不修改服药事实记录，也不提供诊断、处方或剂量建议。</p>
      </div>
    </aside>

    <div class="admin-main">
      <header class="admin-top">
        <div class="admin-top-title">
          <h1>{{ title }}</h1>
          <p>{{ subtitle }}</p>
        </div>
        <div class="admin-top-actions">
          <van-button size="small" plain round @click="backToApp">后台首页</van-button>
          <van-button size="small" plain round type="danger" @click="logout">退出登录</van-button>
        </div>
      </header>

      <div class="admin-body">
        <slot />
      </div>
    </div>

    <nav class="admin-mobile-nav" aria-label="后台管理导航">
      <router-link
        v-for="(item, index) in mobileMenus"
        :key="item.key"
        :to="item.to"
        :aria-label="item.label"
        :aria-current="isActive(item.to) ? 'page' : undefined"
        class="admin-mobile-nav-item"
        :class="{ 'is-active': isActive(item.to) }"
      >
        <van-icon :name="item.icon" />
        <span>{{ mobileLabels[index] }}</span>
      </router-link>
      <button
        v-if="moreMenus.length"
        type="button"
        class="admin-mobile-nav-item"
        :class="{ 'is-active': moreActive || showMore }"
        :aria-expanded="showMore"
        aria-controls="admin-more-menu"
        aria-label="更多管理功能"
        @click="showMore = true"
      >
        <van-icon name="apps-o" />
        <span>更多</span>
      </button>
    </nav>

    <van-popup v-if="moreMenus.length" v-model:show="showMore" position="bottom" round closeable safe-area-inset-bottom>
      <section id="admin-more-menu" class="admin-more-menu" aria-labelledby="admin-more-title">
        <h2 id="admin-more-title">更多管理功能</h2>
        <p>药品目录、说明书、公告与问答审核</p>
        <router-link
          v-for="item in moreMenus"
          :key="item.key"
          :to="item.to"
          class="admin-more-item"
          :class="{ 'is-active': isActive(item.to) }"
          :aria-current="isActive(item.to) ? 'page' : undefined"
          @click="showMore = false"
        >
          <van-icon :name="item.icon" />
          <span>{{ item.label }}</span>
          <van-icon name="arrow" />
        </router-link>
      </section>
    </van-popup>
  </div>
</template>
