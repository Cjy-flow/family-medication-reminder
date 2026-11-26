import { ref, watch } from 'vue'
import http from '../api/http'
import { useAuthStore } from '../stores/auth'

export function usePrivateAvatar(avatar) {
  const auth = useAuthStore()
  const source = ref('')
  watch([avatar, () => auth.token], async ([value], _, onCleanup) => {
    let active = true
    let objectUrl = ''
    source.value = ''
    onCleanup(() => {
      active = false
      if (objectUrl) URL.revokeObjectURL(objectUrl)
    })
    if (!value?.startsWith('/api/v1/avatars/')) {
      source.value = value || ''
      return
    }
    if (!auth.loggedIn) return
    try {
      const blob = await http.get(value.slice('/api/v1'.length), {
        responseType: 'blob', params: { account: auth.user?.id }, headers: { 'Cache-Control': 'no-cache' }
      })
      if (active) {
        objectUrl = URL.createObjectURL(blob)
        source.value = objectUrl
      }
    } catch (error) {
      // 头像无权限、会话失效或网络故障时不显示旧图片。
    }
  }, { immediate: true, flush: 'sync' })
  return source
}
