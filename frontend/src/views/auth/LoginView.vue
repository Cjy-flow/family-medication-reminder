<script setup>
import { ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showDialog, showSuccessToast } from 'vant'
import BrandMark from '../../components/BrandMark.vue'
import { requestPasswordReset } from '../../api/auth'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'
import { landingFor } from '../../utils/landing'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()

const loading = ref(false)
const rememberedUsernameKey = 'medremind.login.username'
let rememberedUsername = ''
try { rememberedUsername = localStorage.getItem(rememberedUsernameKey) || '' } catch { /* storage may be unavailable */ }
const rememberUsername = ref(Boolean(rememberedUsername))
const passwordVisible = ref(false)
watch(rememberUsername, (enabled) => {
  if (!enabled) { try { localStorage.removeItem(rememberedUsernameKey) } catch { /* optional preference */ } }
})
/*
 * 支持 ?username= 预填：从设置页「切换用户」过来时会带上记得的账号名，
 * 省掉重新敲一遍。只预填用户名——密码任何时候都不落本地（见 utils/recentAccounts.js）。
 */
const form = ref({
  username: typeof route.query.username === 'string' ? route.query.username : rememberedUsername,
  password: ''
})

/* ------------------------------- 忘记密码 ------------------------------- */

const forgotVisible = ref(false)
const forgotLoading = ref(false)
const forgot = ref({ username: '', note: '' })

/**
 * 打开申请面板，并把已输入的用户名带过去。
 *
 * 大多数人是"输完账号、卡在密码"才想起点这个链接的，让他再敲一遍账号
 * 只会增加输错的机会——而账号一旦输错，这条申请就不会出现在管理员那边。
 */
const openForgot = () => {
  forgot.value = { username: form.value.username || '', note: '' }
  forgotVisible.value = true
}

const submitForgot = async () => {
  if (forgotLoading.value || !forgot.value.username.trim()) return
  forgotLoading.value = true
  try {
    await requestPasswordReset({
      username: forgot.value.username.trim(),
      note: forgot.value.note.trim() || null
    })
    forgotVisible.value = false
    await showDialog({
      title: '申请已提交',
      message:
        '管理员核对账号后，会把密码重置为初始密码并告知你。\n\n用初始密码登录后，系统会要求你先设置自己的新密码。\n\n如果用户名填错了，管理员看不到这条申请——可以重新提交一次。'
    })
  } catch (error) {
    // 失败原因已由请求层提示；面板保持打开，方便就地重试
  } finally {
    forgotLoading.value = false
  }
}

const submit = async () => {
  if (loading.value) return
  loading.value = true
  try {
    await auth.signIn(form.value)
    try {
      if (rememberUsername.value) localStorage.setItem(rememberedUsernameKey, form.value.username.trim())
      else localStorage.removeItem(rememberedUsernameKey)
    } catch { /* remembering a username must not interrupt login */ }
    profileStore.items = []
    profileStore.loaded = false
    reminderStore.reset()
    showSuccessToast('登录成功')
    // 带着 redirect 进来时以它为准（被某个页面弹回登录的场景，用户本就想去那儿）；
    // 否则按角色分流。分流必须放在登录成功之后：角色正是这次登录的响应带回来的，
    // 在登录前无从得知。
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : landingFor(auth.roles)
    router.replace(redirect)
  } catch (error) {
    // 错误信息已由请求层统一提示
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <main class="auth-page login-page">
    <section class="auth-card login-card" aria-labelledby="login-title">
      <header class="login-brand">
        <BrandMark class="login-logo" :size="68" :radius="19" />
        <p class="login-eyebrow">家庭用药 · 贴心守护</p>
        <h1 id="login-title">家庭用药智能问答提醒系统</h1>
        <p class="login-subtitle">记住每次用药，让提醒有据可查</p>
      </header>

      <van-form class="login-form" @submit="submit">
        <div class="login-fields">
          <van-field
            v-model="form.username"
            name="username"
            aria-label="用户名"
            left-icon="user-o"
            placeholder="请输入用户名"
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
          ><template #right-icon><button class="password-toggle" type="button" :aria-label="passwordVisible ? '隐藏密码' : '显示密码'" :aria-pressed="passwordVisible" :disabled="loading" @click="passwordVisible = !passwordVisible"><van-icon :name="passwordVisible ? 'eye-o' : 'closed-eye'" /></button></template></van-field>
        </div>
        <div class="login-options">
          <van-checkbox v-model="rememberUsername" shape="square" :icon-size="17" :disabled="loading">记住用户名</van-checkbox>
          <button type="button" class="login-text-button" @click="openForgot">忘记密码？</button>
        </div>
        <div class="login-action">
          <van-button block type="primary" native-type="submit" :loading="loading" loading-text="登录中">
            登录
          </van-button>
        </div>
      </van-form>

      <p class="login-register">
        还没有账号？<router-link to="/register">立即注册 <span aria-hidden="true">→</span></router-link>
      </p>

      <aside class="login-help" aria-labelledby="login-help-title">
        <h2 id="login-help-title"><van-icon name="info-o" aria-hidden="true" /> 登录操作提示</h2>
        <ol>
          <li>使用注册时的用户名和密码登录，各类用户共用此入口。</li>
          <li>手机浏览器支持时，可将网址添加到主屏幕，方便下次打开。</li>
          <li>忘记密码可提交重置申请，由管理员核对处理。</li>
        </ol>
        <p>“记住用户名”仅用于下次预填，不保存密码。</p>
      </aside>
      <p class="login-footer">用药提醒 · 服药记录 · 来源可查</p>

      <!-- 申请面板：这一步发生在"进不了系统"的时候，所以只问账号和一句说明 -->
      <van-popup v-model:show="forgotVisible" position="bottom" round>
        <div class="forgot-panel">
          <div class="card-title"><span>忘记密码</span></div>
          <p class="muted small" style="margin: 0 0 16px; line-height: 1.7;">
            提交后由管理员核对账号，把密码重置为初始密码。用初始密码登录后，
            系统会要求你先设置新密码。
          </p>

          <van-form @submit="submitForgot">
            <van-field
              v-model="forgot.username"
              name="forgot-username"
              autocomplete="username"
              label="账号"
              placeholder="注册时用的用户名"
              :rules="[{ required: true, message: '请输入用户名' }]"
            />
            <van-field
              v-model="forgot.note"
              name="forgot-note"
              autocomplete="off"
              label="说明"
              type="textarea"
              rows="2"
              maxlength="200"
              show-word-limit
              placeholder="可选：注册时用的姓名、手机号等，便于管理员确认是你本人"
            />
            <div class="row mt-16">
              <van-button block round plain @click="forgotVisible = false">取消</van-button>
              <van-button
                block
                round
                type="primary"
                native-type="submit"
                :loading="forgotLoading"
                loading-text="提交中"
              >
                提交申请
              </van-button>
            </div>
          </van-form>
        </div>
      </van-popup>
    </section>
  </main>
</template>

<style scoped>
.login-page { min-height:100vh; min-height:100dvh; padding:40px 20px; background:#eef1f5; }
.login-card { width:min(100%, 540px); padding:40px 38px 24px; border:1px solid #dfe5ec; border-radius:16px; background:#fff; box-shadow:0 16px 48px rgba(25, 49, 77, .06); }
.login-brand { text-align:center; margin-bottom:32px; }
/* 图形本身由 BrandMark 统一提供，这里只管位置 */
.login-logo { margin:0 auto 18px; }
.login-eyebrow { margin:0 0 10px; color:#0876d1; font-size:12px; font-weight:600; letter-spacing:2px; }
.login-brand h1 { margin:0; color:#172d45; font-size:23px; font-weight:700; line-height:1.5; letter-spacing:-.5px; text-wrap:balance; }
.login-subtitle { margin:10px 0 0; font-size:14px; color:#7b8796; line-height:1.6; }
.login-fields { display:grid; gap:18px; }
.login-fields :deep(.van-field) { min-height:56px; padding:15px 16px; border:1px solid #dce2e9; border-radius:7px; background:#fbfcfe; transition:border-color .15s,box-shadow .15s; overflow:visible; }
.login-fields :deep(.van-cell::after) { display:none; }
.login-fields :deep(.van-field:focus-within) { border-color:#1684e8; background:#fff; box-shadow:0 0 0 3px rgba(22,132,232,.09); }
.login-fields :deep(.van-field__left-icon) { display:flex; align-items:flex-start; margin-right:12px; color:#75879a; font-size:21px; }
.login-fields :deep(.van-field:focus-within .van-field__left-icon) { color:#1684e8; }
.login-fields :deep(.van-field__control) { font-size:16px; color:#26384b; }
.login-fields :deep(.van-field__control::placeholder) { color:#97a2b0; }
.login-fields :deep(.van-field__error-message) { margin-top:6px; }
.password-toggle { display:flex; align-items:center; justify-content:center; min-width:28px; min-height:28px; margin:-2px -4px; padding:0; border:0; background:transparent; color:#77889a; font-size:21px; cursor:pointer; }
.login-options { display:flex; align-items:center; justify-content:space-between; gap:12px; margin:21px 0; }
.login-options :deep(.van-checkbox__label) { color:#606e7e; font-size:13px; margin-left:7px; }
.login-text-button { padding:5px 0; background:transparent; border:0; color:#0876d1; font:inherit; font-size:13px; cursor:pointer; }
.login-action :deep(.van-button) { height:52px; border-radius:7px; border-color:#0876d1; background:#0876d1; font-size:18px; font-weight:600; letter-spacing:5px; box-shadow:0 5px 12px rgba(8,118,209,.12); }
.login-register { margin:20px 0 26px; text-align:center; color:#7a8796; font-size:13px; }
.login-register a { color:#0876d1; font-weight:600; margin-left:5px; }
.login-register span { margin-left:4px; }
.login-help { border:1px solid #e6ebf1; border-radius:9px; overflow:hidden; background:#f9fbfe; }
.login-help h2 { display:flex; align-items:center; gap:8px; margin:0; padding:13px 16px; border-bottom:1px solid #e6ebf1; color:#33465b; font-size:14px; font-weight:600; background:#f3f7fc; }
.login-help h2 :deep(.van-icon) { color:#1684e8; font-size:17px; }
.login-help ol { margin:14px 15px 8px 33px; padding:0; color:#6c7989; font-size:12px; line-height:1.85; }
.login-help li { padding-left:3px; margin-bottom:6px; }
.login-help p { margin:10px 16px 14px; padding-top:10px; border-top:1px dashed #e0e7ef; color:#8b97a5; font-size:11px; line-height:1.7; }
.login-footer { margin:19px 0 0; text-align:center; font-size:11px; color:#98a3b0; letter-spacing:1px; }
.login-text-button:focus-visible,.password-toggle:focus-visible,.login-register a:focus-visible { outline:2px solid #1684e8; outline-offset:4px; border-radius:3px; }
@media(max-width:580px) {
  .login-page { padding:16px 12px; align-items:start; }
  .login-card { padding:30px 22px 22px; border-radius:13px; }
  .login-brand { margin-bottom:27px; }
  .login-brand h1 { font-size:21px; }
  .login-subtitle { font-size:13px; }
  .login-logo { margin-bottom:17px; }
}
@media(prefers-reduced-motion:reduce) { .login-fields :deep(.van-field) { transition:none; } }
</style>
