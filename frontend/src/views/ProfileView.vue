<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppTabbar from '../components/AppTabbar.vue'
import ProfileSwitcher from '../components/ProfileSwitcher.vue'
import UserAvatar from '../components/UserAvatar.vue'
import { useAuthStore } from '../stores/auth'
import { useProfileStore } from '../stores/profile'
import { PROFILE_TYPE_LABELS, roleText } from '../utils/format'

const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()

const switcher = ref(null)

onMounted(async () => {
  try {
    await profileStore.ensure()
  } catch (error) {
    // 忽略加载错误：下面几行读到空值会显示 "-"，不影响其它入口
  }
})
</script>

<template>
  <div class="page">
    <!--
      头像区沿用首页的品牌蓝渐变：左边方形头像，右边昵称与身份。
      整块可点，进入「个人资料」——和点头像进个人信息的路径一致。
      右侧留一个箭头：这一页其它可点的地方都带箭头，只这里没有的话，
      用户不会想到头像能点。
    -->
    <button type="button" class="me-header" @click="router.push('/account')">
      <UserAvatar :name="auth.displayName" :avatar="auth.user?.avatar" />
      <div class="me-identity">
        <h1>{{ auth.displayName }}</h1>
        <span class="chip chip--plain">{{ roleText(auth.roles) || '普通用户' }}</span>
      </div>
      <van-icon name="arrow" class="me-arrow" />
    </button>

    <div class="card">
      <div class="kv"><span class="kv-label">用户名</span><span class="kv-value">{{ auth.user?.username || '-' }}</span></div>
      <div class="kv">
        <span class="kv-label">当前档案</span>
        <span class="kv-value">
          {{ profileStore.current?.displayName || '-' }}
          <van-icon name="exchange" class="text-brand" style="margin-left: 6px;" @click="switcher.open()" />
        </span>
      </div>
      <div class="kv">
        <span class="kv-label">档案类型</span>
        <span class="kv-value">{{ PROFILE_TYPE_LABELS[profileStore.current?.profileType] || '-' }}</span>
      </div>
      <!--
        可访问档案做成入口：这行数字背后就是"我能看哪几位家人"，而"看"只能在用药档案页做；
        想查却点不动，用户就只能自己去找菜单。箭头只加在这一行——整列同形、其中一行悄悄能点，
        用户会挨个戳一遍，戳不动的被当成"坏了"。
      -->
      <button type="button" class="kv kv--link" @click="router.push('/profiles')">
        <span class="kv-label">可访问档案</span>
        <span class="kv-value">
          {{ profileStore.items.length }} 个
          <van-icon name="arrow" class="text-brand" />
        </span>
      </button>
    </div>

    <!--
      设置入口。这一页只保留"我是谁、我在看哪个档案"，
      功能与权限、提醒设置、切换用户、退出登录都收进了 /settings，
      否则这一页会像原来那样被一长串列表和开关淹掉。
    -->
    <div class="card card--flat" style="padding: 0;">
      <van-cell title="设置" icon="setting-o" is-link @click="router.push('/settings')" />
    </div>

    <AppTabbar active="me" />
    <ProfileSwitcher ref="switcher" />
  </div>
</template>
