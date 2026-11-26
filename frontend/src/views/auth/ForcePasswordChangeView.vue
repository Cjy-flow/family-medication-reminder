<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'


/*
 * 初始密码的强制改密页。
 *
 * 用户是被管理员重置过密码的人：他不知道自己的密码、也没主动想改，
 * 所以这一页要回答三个问题——为什么会到这里（密码被重置）、现在要做什么（设新密码）、
 * 做完之后去哪（使用新密码重新登录）。少任何一句，他都会以为账号出问题了。
 *
 * 措辞统一用"初始密码"而不是"临时密码"：它确实是固定的 11112222，
 * 说成"临时"会让人以为这串值只用这一次、下次登录还得再要一个。
 */
const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()

const loading = ref(false)
const form = ref({ currentPassword: '', newPassword: '', confirm: '' })

const passwordError = computed(() => {
  if (!form.value.newPassword) return ''
  if (form.value.newPassword.length < 8) return '新密码至少 8 位'
  if (form.value.newPassword === form.value.currentPassword) return '新密码不能与初始密码相同'
  if (form.value.confirm && form.value.confirm !== form.value.newPassword) return '两次输入的新密码不一致'
  return ''
})

const canSubmit = computed(
  () =>
    !loading.value &&
    !!form.value.currentPassword &&
    form.value.newPassword.length >= 8 &&
    form.value.newPassword !== form.value.currentPassword &&
    form.value.confirm === form.value.newPassword &&
    !passwordError.value
)

const submit = async () => {
  if (!canSubmit.value) return
  loading.value = true
  try {
    await auth.changePassword({
      currentPassword: form.value.currentPassword,
      newPassword: form.value.newPassword
    })
    // 退出旧会话后清理初始密码登录期间的缓存
    profileStore.items = []
    profileStore.loaded = false
    reminderStore.reset()
    showSuccessToast('密码已修改，请使用新密码重新登录')
    form.value = { currentPassword: '', newPassword: '', confirm: '' }
    router.replace('/login')
  } catch (error) {
    // 初始密码不对等错误已由请求层提示；保留输入，方便就地改
  } finally {
    loading.value = false
  }
}

const signOut = async () => {
  try {
    await showConfirmDialog({ title: '退出登录', message: '退出后需要重新登录，密码仍是管理员重置后的初始密码。' })
  } catch (error) {
    return
  }
  await auth.signOut()
  router.replace('/login')
}
</script>

<template>
  <main class="auth-page">
    <section class="auth-card">
      <div class="brand">
        <span>🔐</span>
        <h1>请先修改密码</h1>
        <p>当前密码是管理员重置的初始密码</p>
      </div>

      <div class="notice notice--plain mb-12">
        <van-icon name="info-o" />
        <span>
          为保护账号，初始密码登录后只能用来改密，其它功能暂时不可用。
          设置新密码后，所有设备上的此账号都会退出，请使用新密码重新登录。初始密码忘了，可以再联系管理员重置一次。
        </span>
      </div>

      <van-form @submit="submit">
        <van-cell-group inset>
          <van-field
            :model-value="auth.user?.username || ''"
            label="账号"
            readonly
            name="profile-username"
            autocomplete="off"
          />
          <van-field
            v-model="form.currentPassword"
            type="password"
            label="初始密码"
            placeholder="管理员重置后告知的密码"
            name="initial-password"
            autocomplete="current-password"
            :rules="[{ required: true, message: '请输入初始密码' }]"
          />
          <van-field
            v-model="form.newPassword"
            type="password"
            label="新密码"
            placeholder="8 至 72 位"
            name="new-password"
            autocomplete="new-password"
            :rules="[{ required: true, message: '请设置新密码' }]"
          />
          <van-field
            v-model="form.confirm"
            type="password"
            label="确认新密码"
            placeholder="再输入一次"
            name="confirm-password"
            autocomplete="new-password"
            :error-message="passwordError"
            :rules="[{ required: true, message: '请再输入一次新密码' }]"
          />
        </van-cell-group>
        <div class="action">
          <van-button
            block
            round
            type="primary"
            native-type="submit"
            :disabled="!canSubmit"
            :loading="loading"
            loading-text="提交中"
          >
            设置新密码并重新登录
          </van-button>
        </div>
      </van-form>

      <p class="switch"><a href="javascript:;" @click="signOut">退出登录</a></p>
    </section>
  </main>
</template>
