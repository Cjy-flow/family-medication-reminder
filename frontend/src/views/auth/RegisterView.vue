<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { showSuccessToast } from 'vant'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'

const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()

const loading = ref(false)
const form = ref({ displayName: '', username: '', password: '' })
const usernameRule = { pattern: /^[A-Za-z0-9_]{4,64}$/, message: '用户名为 4 至 64 位字母、数字或下划线' }

const submit = async () => {
  if (loading.value) return
  loading.value = true
  try {
    await auth.signUp(form.value)
    profileStore.items = []
    profileStore.loaded = false
    reminderStore.reset()
    showSuccessToast('注册成功')
    router.replace('/')
  } catch (error) {
    // 错误信息已由请求层统一提示
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <main class="auth-page">
    <section class="auth-card">
      <div class="brand">
        <span>💊</span>
        <h1>创建账号</h1>
        <p>注册后可管理本人档案，并通过照护授权与家人共享提醒</p>
      </div>

      <van-form @submit="submit">
        <van-cell-group inset>
          <van-field
            v-model="form.displayName"
            name="displayName"
            label="姓名"
            placeholder="用于页面展示的称呼"
            autocomplete="name"
            :rules="[{ required: true, message: '请输入展示名称' }]"
          />
          <van-field
            v-model="form.username"
            name="username"
            label="用户名"
            placeholder="4 至 64 位字母、数字或下划线"
            autocomplete="username"
            :rules="[{ required: true, message: '请输入用户名' }, usernameRule]"
          />
          <van-field
            v-model="form.password"
            name="password"
            type="password"
            label="密码"
            placeholder="至少 8 位"
            autocomplete="new-password"
            :rules="[{ required: true, message: '请输入密码' }, { pattern: /^.{8,72}$/, message: '密码长度须为 8 至 72 位' }]"
          />
        </van-cell-group>
        <div class="action">
          <van-button block round type="primary" native-type="submit" :loading="loading" loading-text="提交中">
            注册并登录
          </van-button>
        </div>
      </van-form>

      <div style="margin: 18px 26px 0;">
        <div class="notice notice--plain">
          <van-icon name="shield-o" />
          <span>本系统不诊断、不生成处方、不调整剂量、不销售药品；演示数据均为虚构数据。</span>
        </div>
      </div>

      <p class="switch">已有账号？<router-link to="/login">去登录</router-link></p>
    </section>
  </main>
</template>
