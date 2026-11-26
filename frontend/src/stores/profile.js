import { defineStore } from 'pinia'
import { listMedicationProfiles } from '../api/profiles'
import { useAuthStore } from './auth'
import { demoRuntime } from '../mock/runtime'

export const useProfileStore = defineStore('profile', {
  // fromDemo：档案列表来自演示数据而非真实后端。
  // 演示层生成的档案 id 不属于后端，向真实接口传递会被判定为越权，因此这类 id 只在本地区域使用。
  state: () => ({ items: [], loaded: false, loading: false, fromDemo: false, seq: 0 }),
  getters: {
    current() {
      const auth = useAuthStore()
      return this.items.find((item) => item.id === auth.profileId) || this.items[0] || null
    },
    isOwnerOfCurrent() {
      const auth = useAuthStore()
      return this.current?.ownerUserId === auth.user?.id
    }
  },
  actions: {
    reset() {
      this.seq++
      this.items = []
      this.loaded = false
      this.loading = false
      this.fromDemo = false
    },
    async ensure(force = false) {
      if (this.loaded && !force) return this.items
      this.loading = true
      const seq = ++this.seq
      try {
        const list = await listMedicationProfiles()
        if (seq !== this.seq) return this.items
        this.items = Array.isArray(list) ? list : []
        this.fromDemo = demoRuntime.active
        this.loaded = true
        const auth = useAuthStore()
        if (!this.items.some((item) => item.id === auth.profileId)) {
          // 没有任何可访问档案时也要清掉本地残留的档案 id，避免后续请求带上失效档案
          auth.setProfile(this.items[0]?.id || '')
        }
        return this.items
      } finally {
        if (seq === this.seq) this.loading = false
      }
    }
  }
})
