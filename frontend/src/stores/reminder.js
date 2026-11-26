import { defineStore } from 'pinia'
import { listReminders, submitReminderAction } from '../api/reminders'
import { useAuthStore } from './auth'
import { isToday } from '../utils/format'

const PENDING_STATUS = ['PENDING', 'POSTPONED']

export const useReminderStore = defineStore('reminder', {
  // seq 是请求序号，用于丢弃过期响应（见 load）
  state: () => ({ items: [], loadedKey: '', loading: false, seq: 0 }),
  getters: {
    pending() {
      return this.items.filter((item) => PENDING_STATUS.includes(item.status))
    },
    today() {
      return this.items.filter((item) => isToday(item.scheduledAt))
    },
    pendingToday() {
      return this.today.filter((item) => PENDING_STATUS.includes(item.status))
    },
    missedToday() {
      return this.today.filter((item) => item.status === 'MISSED')
    }
  },
  actions: {
    async load(force = false) {
      const auth = useAuthStore()
      const key = auth.profileId || 'default'
      if (this.loadedKey === key && !force) return this.items
      /*
       * 请求序号：切换档案时，切换之前发出的请求可能后到，
       * 直接写入会把新档案的数据覆盖成旧档案的——表现是"档案名是新的、列表是旧的"，
       * 而且 loadedKey 会被写成旧档案 id，后续 load() 还会因此被误判为已加载而跳过。
       * 只接受最新一次请求的结果，过期响应直接丢弃。
       */
      const seq = ++this.seq
      this.loading = true
      try {
        const list = await listReminders({ profileId: auth.profileId })
        if (seq !== this.seq) return this.items
        this.items = Array.isArray(list) ? list : []
        this.loadedKey = key
        return this.items
      } finally {
        // 过期请求不负责收尾：否则它会把后发请求的 loading 提前关掉，界面又开始闪空态
        if (seq === this.seq) this.loading = false
      }
    },
    async act(id, payload) {
      const result = await submitReminderAction(id, payload)
      await this.load(true)
      return result
    },
    /**
     * 批量写动作。
     * 到期扫描一次可能处理多条超时任务，逐条调用 act() 会触发多次整表重载，
     * 这里串行提交后只重载一次，保证最终列表一致。
     */
    async actMany(items) {
      const results = []
      for (const item of items) {
        results.push(await submitReminderAction(item.id, item.payload))
      }
      await this.load(true)
      return results
    },
    reset() {
      this.seq++
      this.loading = false
      this.items = []
      this.loadedKey = ''
    }
  }
})
