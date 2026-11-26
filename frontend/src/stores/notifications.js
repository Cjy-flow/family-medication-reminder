import { defineStore } from 'pinia'
import { ref } from 'vue'
import {
  listNotifications,
  markAllNotificationsRead,
  markNotificationRead
} from '../api/notifications'

/**
 * 站内消息与未读角标。
 *
 * 放在 store 而不是页面里：未读数要同时供首页入口、桌面侧栏和消息页使用，
 * 三处各拉一次会得到三个可能不一致的数字（角标显示 2、点进去只剩 1）。
 */
export const useNotificationStore = defineStore('notifications', () => {
  const items = ref([])
  const unread = ref(0)
  const loading = ref(false)
  const loaded = ref(false)

  const refresh = async () => {
    if (loading.value) return
    loading.value = true
    try {
      const data = await listNotifications()
      items.value = data?.items || []
      unread.value = data?.unreadCount || 0
      loaded.value = true
    } catch (error) {
      /*
       * 失败不弹错、不清空已有数据：消息不是页面主体，
       * 一次拉取失败不该把用户正在看的那一屏变成空白。
       * 后端尚未实现该接口时同样走这里，页面呈现空态。
       */
    } finally {
      loading.value = false
    }
  }

  /** 先改本地再发请求：点开一条消息后立刻跳转，不能等一个往返才消掉未读点 */
  const readOne = async (id) => {
    const item = items.value.find((entry) => entry.id === id)
    if (!item || item.read) return
    item.read = true
    unread.value = Math.max(0, unread.value - 1)
    try {
      const data = await markNotificationRead(id)
      if (typeof data?.unreadCount === 'number') unread.value = data.unreadCount
    } catch (error) {
      // 以服务端为准：下次 refresh 会把这条重新标回未读
    }
  }

  const readAll = async () => {
    if (!unread.value) return
    const snapshot = items.value.map((item) => item.read)
    items.value.forEach((item) => { item.read = true })
    unread.value = 0
    try {
      const data = await markAllNotificationsRead()
      if (typeof data?.unreadCount === 'number') unread.value = data.unreadCount
    } catch (error) {
      // 失败则回滚，避免界面显示"全已读"而服务端仍是未读
      items.value.forEach((item, index) => { item.read = snapshot[index] })
      unread.value = snapshot.filter((read) => !read).length
    }
  }

  /** 退出登录必须清空：否则下一个登录的人会看到上一个人的角标数字 */
  const reset = () => {
    items.value = []
    unread.value = 0
    loading.value = false
    loaded.value = false
  }

  return { items, unread, loading, loaded, refresh, readOne, readAll, reset }
})
