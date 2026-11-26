import { onMounted, onUnmounted, watch } from 'vue'
import { useRouter } from 'vue-router'
import http from '../api/http'
import { useAuthStore } from '../stores/auth'
import { useProfileStore } from '../stores/profile'
import { useReminderStore } from '../stores/reminder'
import { getToken } from '../utils/session'
import { setPreferenceOwner } from '../utils/preferences'

export function useSessionMonitor() {
  const auth = useAuthStore()
  const router = useRouter()
  const profiles = useProfileStore()
  const reminders = useReminderStore()
  let timer = null
  let checking = false

  const expire = () => {
    if (!auth.loggedIn) return
    auth.clearLocalSession()
    profiles.reset()
    reminders.reset()
    router.replace('/login')
  }

  const check = async () => {
    if (!auth.loggedIn || checking) return
    if (getToken() !== auth.token) return expire()
    checking = true
    try {
      // 直接访问后端，不能让演示数据掩盖真实的会话失效。
      await http.get('/me')
    } catch (error) {
      // 401 由统一响应拦截器触发退出；临时网络故障不清除会话。
    } finally {
      checking = false
    }
  }

  watch(() => auth.token, (token) => {
    clearInterval(timer)
    timer = token ? setInterval(check, 15000) : null
    profiles.reset()
    reminders.reset()
  }, { immediate: true, flush: 'sync' })
  watch(() => auth.user?.id, (userId) => setPreferenceOwner(userId), { immediate: true, flush: 'sync' })

  onMounted(() => {
    window.addEventListener('session-expired', expire)
    window.addEventListener('focus', check)
    check()
  })
  onUnmounted(() => {
    clearInterval(timer)
    window.removeEventListener('session-expired', expire)
    window.removeEventListener('focus', check)
  })
}
