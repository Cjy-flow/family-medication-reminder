<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showSuccessToast } from 'vant'
import BrandMark from '../../components/BrandMark.vue'
import { useAuthStore } from '../../stores/auth'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

const loading = ref(false)
const passwordVisible = ref(false)
const usernameKey = 'medremind.admin.username'
let remembered = ''
try { remembered = localStorage.getItem(usernameKey) || '' } catch { /* storage may be unavailable */ }
const rememberUsername = ref(Boolean(remembered))
const form = ref({ username: remembered, password: '' })

const submit = async () => {
  if (loading.value) return
  loading.value = true
  try {
    await auth.signIn(form.value)
    if (auth.roles.includes('ADMIN') === false) {
      await auth.signOut()
      throw new Error('该账号不是管理员，无法登录后台')
    }
    try {
      if (rememberUsername.value) localStorage.setItem(usernameKey, form.value.username.trim())
      else localStorage.removeItem(usernameKey)
    } catch { /* remembering a username must not interrupt login */ }
    showSuccessToast('登录成功')
    const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/admin')
      ? route.query.redirect
      : '/admin'
    router.replace(redirect)
  } catch (error) {
    // 错误信息已由请求层统一提示
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <main class="admin-login-page">
    <section class="admin-login-card" aria-labelledby="admin-login-title">
      <header class="admin-login-brand">
        <BrandMark class="admin-login-logo" :size="62" :radius="17" />
        <p class="admin-login-eyebrow">MEDREMIND CONSOLE</p>
        <h1 id="admin-login-title">家庭用药提醒 · 管理后台</h1>
        <p class="admin-login-subtitle">仅管理员可登录，所有操作均写入审计日志</p>
      </header>

      <van-form class="admin-login-form" @submit="submit">
        <div class="admin-login-fields">
          <van-field
            v-model="form.username"
            name="username"
            aria-label="管理员用户名"
            left-icon="user-o"
            placeholder="请输入管理员用户名"
            autocomplete="username"
            autocapitalize="none"
            :spellcheck="false"
            clearable
            :disabled="loading"
            :rules="[{ required: true, message: '请输入用户名' }]"
          />
          <van-field
            v-model="form.password"
            name="password"
            :type="passwordVisible ? 'text' : 'password'"
            aria-label="密码"
            left-icon="lock"
            placeholder="请输入密码"
            autocomplete="current-password"
            :disabled="loading"
            :rules="[{ required: true, message: '请输入密码' }]"
          >
            <template #right-icon>
              <button class="admin-password-toggle" type="button" :aria-label="passwordVisible ? '隐藏密码' : '显示密码'" :disabled="loading" @click="passwordVisible = !passwordVisible">
                <van-icon :name="passwordVisible ? 'eye-o' : 'closed-eye'" />
              </button>
            </template>
          </van-field>
        </div>
        <div class="admin-login-options">
          <van-checkbox v-model="rememberUsername" shape="square" :icon-size="17" :disabled="loading">记住用户名</van-checkbox>
        </div>
        <div class="admin-login-action">
          <van-button block type="primary" native-type="submit" :loading="loading" loading-text="登录中">登录后台</van-button>
        </div>
      </van-form>

      <p class="admin-login-foot">本系统用户端为微信小程序，Web 端仅提供管理功能。</p>
    </section>
  </main>
</template>

<style scoped>
.admin-login-page { min-height:100vh; min-height:100dvh; display:flex; align-items:center; justify-content:center; padding:32px 18px; background:#eef1f5; }
.admin-login-card { width:min(100%, 460px); padding:38px 36px 26px; border:1px solid #dfe5ec; border-radius:16px; background:#fff; box-shadow:0 16px 48px rgba(25,49,77,.06); }
.admin-login-brand { text-align:center; margin-bottom:30px; }
.admin-login-logo { margin:0 auto 16px; }
.admin-login-eyebrow { margin:0 0 9px; color:#0876d1; font-size:11px; font-weight:700; letter-spacing:2px; }
.admin-login-brand h1 { margin:0; color:#172d45; font-size:22px; font-weight:700; line-height:1.5; }
.admin-login-subtitle { margin:9px 0 0; color:#7b8796; font-size:13px; line-height:1.6; }
.admin-login-fields { display:grid; gap:16px; }
.admin-login-fields :deep(.van-field) { min-height:54px; padding:14px 15px; border:1px solid #dce2e9; border-radius:7px; background:#fbfcfe; }
.admin-login-fields :deep(.van-cell::after) { display:none; }
.admin-login-fields :deep(.van-field:focus-within) { border-color:var(--brand); background:#fff; box-shadow:0 0 0 3px rgba(43,125,233,.09); }
.admin-login-fields :deep(.van-field__left-icon) { display:flex; align-items:center; margin-right:10px; color:#75879a; font-size:20px; }
.admin-login-fields :deep(.van-field__control) { font-size:15px; color:#26384b; }
.admin-password-toggle { display:flex; align-items:center; justify-content:center; min-width:28px; min-height:28px; padding:0; border:0; background:transparent; color:#77889a; font-size:20px; cursor:pointer; }
.admin-login-options { margin:18px 0; }
.admin-login-options :deep(.van-checkbox__label) { color:#606e7e; font-size:13px; margin-left:7px; }
.admin-login-action :deep(.van-button) { height:50px; border-radius:7px; border-color:#0876d1; background:#0876d1; font-size:17px; font-weight:600; letter-spacing:3px; }
.admin-login-foot { margin:22px 0 0; text-align:center; color:#98a3b0; font-size:12px; line-height:1.7; }
@media(max-width:520px) { .admin-login-card { padding:30px 22px 22px; } .admin-login-brand h1 { font-size:20px; } }
</style>
