<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import { useAuthStore } from '../../stores/auth'

const auth = useAuthStore()
const router = useRouter()
const password = ref('')
const acknowledged = ref(false)
const saving = ref(false)
const canSubmit = computed(() => !!password.value && acknowledged.value && !saving.value)

const submit = async () => {
  if (!canSubmit.value) return
  saving.value = true
  try {
    try {
      await showConfirmDialog({
        title: '确认注销账号',
        message: `即将永久注销账号「${auth.user?.username || ''}」。注销后无法恢复，所有设备上的此账号都会退出登录。`,
        confirmButtonText: '确认注销',
        confirmButtonColor: '#ee0a24'
      })
    } catch {
      return
    }
    await auth.closeAccount({ currentPassword: password.value })
    password.value = ''
    showSuccessToast('账号已删除')
    await router.replace('/login')
  } catch (error) {
    // 请求层显示错误，失败时保留页面供重试。
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="page page--plain">
    <AppNav title="注销账号" />
    <div class="content">
      <div class="notice notice--warn mb-12">
        <van-icon name="warning-o" />
        <span>注销后账号及个人数据将被永久删除，无法恢复，也无法再次登录。所有设备上的此账号都会退出，其他账号不受影响。</span>
      </div>
      <p class="muted small" style="line-height: 1.7;">
        用药档案、提醒计划、服药记录与问答记录会随账号一并删除；审计日志只保留与公共数据相关的记录（操作人置空）。原用户名会被释放，可以重新注册。
      </p>
      <van-form @submit="submit">
        <div class="settings-group">
          <van-field :model-value="auth.user?.username || ''" label="当前账号" readonly />
          <van-field v-model="password" type="password" name="current-password" label="当前密码"
            placeholder="请输入当前密码" autocomplete="current-password" :disabled="saving" />
        </div>
        <div class="stack mt-16">
          <van-checkbox v-model="acknowledged" :disabled="saving">我已了解注销后果，确认注销此账号</van-checkbox>
          <van-button block round type="danger" native-type="submit" :disabled="!canSubmit" :loading="saving">
            注销账号
          </van-button>
        </div>
      </van-form>
    </div>
  </div>
</template>
