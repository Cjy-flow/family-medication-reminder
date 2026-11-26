<script setup>
import { computed, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showSuccessToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import { useAuthStore } from '../../stores/auth'

const router = useRouter()
const auth = useAuthStore()
const saving = ref(false)
const form = reactive({ currentPassword: '', newPassword: '', confirm: '' })

const passwordError = computed(() => {
  if (!form.newPassword) return ''
  if (form.newPassword.length < 8) return '新密码至少 8 位'
  if (form.newPassword.length > 72) return '新密码最多 72 位'
  return ''
})

const confirmError = computed(() =>
  form.confirm && form.confirm !== form.newPassword ? '两次输入的新密码不一致' : ''
)

const canSubmit = computed(() =>
  !saving.value && !!form.currentPassword && !!form.newPassword &&
  !passwordError.value && form.confirm === form.newPassword
)

const submit = async () => {
  if (!canSubmit.value) return
  saving.value = true
  try {
    await auth.changePassword({ currentPassword: form.currentPassword, newPassword: form.newPassword })
    form.currentPassword = ''
    form.newPassword = ''
    form.confirm = ''
    showSuccessToast('密码已修改，请使用新密码重新登录')
    await router.replace('/login')
  } catch (error) {
    // 请求层统一提示错误；保留输入方便修改后重试。
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="page page--plain">
    <AppNav title="修改密码" />
    <div class="content">
      <van-form @submit="submit">
        <div class="settings-group">
          <van-field
            v-model="form.currentPassword"
            name="current-password"
            type="password"
            label="当前密码"
            placeholder="请输入当前密码"
            autocomplete="current-password"
          />
          <van-field
            v-model="form.newPassword"
            name="new-password"
            type="password"
            label="新密码"
            placeholder="8 至 72 位"
            autocomplete="new-password"
            :error-message="passwordError"
          />
          <van-field
            v-model="form.confirm"
            name="confirm-password"
            type="password"
            label="确认新密码"
            placeholder="再输入一次"
            autocomplete="new-password"
            :error-message="confirmError"
          />
        </div>
        <div class="stack mt-16">
          <p class="muted small" style="margin: 0 0 8px; line-height: 1.7;">
            修改密码后，当前设备及其他设备上的此账号都会退出登录，需要使用新密码重新登录。
          </p>
          <van-button
            block
            round
            type="primary"
            native-type="submit"
            :disabled="!canSubmit"
            :loading="saving"
            loading-text="提交中"
          >
            确认修改
          </van-button>
        </div>
      </van-form>
    </div>
  </div>
</template>
