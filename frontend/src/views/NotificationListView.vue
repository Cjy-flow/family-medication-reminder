<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppNav from '../components/AppNav.vue'
import AppTabbar from '../components/AppTabbar.vue'
import { useNotificationStore } from '../stores/notifications'

const router = useRouter()
const store = useNotificationStore()

const filter = ref('all')

const visible = computed(() =>
  filter.value === 'unread' ? store.items.filter((item) => !item.read) : store.items
)

/*
 * 图标与配色按消息来源区分，而不是统一一个铃铛：
 * 一屏里同时有"资质审核"和"家庭邀请"时，靠图标就能分出这条要不要现在处理。
 */
const META = {
  DOCTOR_REVIEW: { icon: 'award-o', tone: 'blue' },
  SPECIAL_PROOF: { icon: 'shield-o', tone: 'amber' },
  FAMILY: { icon: 'friends-o', tone: 'green' },
  SYSTEM: { icon: 'bell', tone: 'gray' }
}
const metaOf = (category) => META[category] || META.SYSTEM

/**
 * 相对时间。
 *
 * 消息最先被关心的是"多久以前"，所以近 7 天用相对说法；
 * 再久就退回日期——"23 天前"不如"10-01"好定位。
 */
const relativeTime = (iso) => {
  const at = new Date(iso).getTime()
  if (!Number.isFinite(at)) return ''
  const diff = Date.now() - at
  if (diff < 60e3) return '刚刚'
  if (diff < 3600e3) return `${Math.floor(diff / 60e3)} 分钟前`
  if (diff < 864e5) return `${Math.floor(diff / 3600e3)} 小时前`
  if (diff < 7 * 864e5) return `${Math.floor(diff / 864e5)} 天前`
  return String(iso).slice(0, 10)
}

const open = (item) => {
  // 不 await：已读状态先落到界面上，跳转不该等一个网络往返
  store.readOne(item.id)
  if (item.link) router.push(item.link)
}

// 每次进入都重新拉一次：消息是别的动作的结果，缓存一份旧列表只会让人以为没更新
onMounted(() => store.refresh())
</script>

<template>
  <div class="page notify-page">
    <AppNav title="消息" />

    <div class="content">
      <div class="notify-head">
        <div>
          <strong class="notify-head-title">
            {{ store.unread ? `${store.unread} 条未读` : '没有未读消息' }}
          </strong>
          <p class="muted small notify-head-sub">审核结果、复核结论与家庭邀请会出现在这里</p>
        </div>
        <button v-if="store.unread" type="button" class="notify-readall" @click="store.readAll()">
          全部已读
        </button>
      </div>

      <div class="notify-filters" role="tablist" aria-label="消息筛选">
        <button
          type="button"
          role="tab"
          :aria-selected="filter === 'all'"
          class="notify-filter"
          :class="{ 'is-active': filter === 'all' }"
          @click="filter = 'all'"
        >
          全部
        </button>
        <button
          type="button"
          role="tab"
          :aria-selected="filter === 'unread'"
          class="notify-filter"
          :class="{ 'is-active': filter === 'unread' }"
          @click="filter = 'unread'"
        >
          未读
          <span v-if="store.unread" class="notify-filter-count">{{ store.unread }}</span>
        </button>
      </div>

      <van-empty
        v-if="!visible.length"
        image-size="76"
        :description="filter === 'unread' ? '没有未读消息' : '暂无消息'"
      >
        <p class="muted small notify-empty-hint">
          消息由系统在审核、复核或家庭邀请等动作发生时生成，<br />
          不支持手动发送，也不含任何聊天内容。
        </p>
      </van-empty>

      <div v-else class="notify-list">
        <button
          v-for="item in visible"
          :key="item.id"
          type="button"
          class="notify-item"
          :class="{ 'is-unread': !item.read }"
          @click="open(item)"
        >
          <span class="notify-icon" :class="`notify-icon--${metaOf(item.category).tone}`">
            <van-icon :name="metaOf(item.category).icon" />
          </span>
          <span class="notify-main">
            <span class="notify-title-row">
              <span class="notify-title">{{ item.title }}</span>
              <span v-if="!item.read" class="notify-dot" aria-label="未读" />
            </span>
            <span v-if="item.body" class="notify-body">{{ item.body }}</span>
            <span class="notify-time">{{ relativeTime(item.createdAt) }}</span>
          </span>
          <van-icon v-if="item.link" name="arrow" class="notify-arrow" />
        </button>
      </div>
    </div>

    <AppTabbar active="home" />
  </div>
</template>

<style scoped>
.notify-head {
  display: flex; align-items: flex-start; justify-content: space-between; gap: 12px;
  padding: 18px 16px 10px;
}
.notify-head-title { font-size: 17px; }
.notify-head-sub { margin: 6px 0 0; line-height: 1.6; }
.notify-readall {
  flex: none; padding: 6px 12px; border: 0; border-radius: 999px;
  background: var(--brand-soft); color: var(--brand);
  font: inherit; font-size: 13px; cursor: pointer;
}
.notify-readall:active { background: #d9ebff; }

.notify-filters { display: flex; gap: 8px; padding: 4px 16px 12px; }
.notify-filter {
  display: inline-flex; align-items: center; gap: 6px;
  padding: 6px 14px; border: 1px solid var(--line); border-radius: 999px;
  background: #fff; color: var(--text-2); font: inherit; font-size: 13px; cursor: pointer;
}
.notify-filter.is-active { border-color: var(--brand); color: var(--brand); background: var(--brand-soft); font-weight: 600; }
.notify-filter-count { font-size: 12px; }

.notify-list { display: flex; flex-direction: column; gap: 10px; padding: 0 12px; }
.notify-item {
  display: flex; align-items: flex-start; gap: 12px; width: 100%;
  padding: 14px; border: 1px solid transparent; border-radius: var(--radius);
  background: var(--card); box-shadow: var(--shadow);
  font: inherit; text-align: left; cursor: pointer;
}
/* 未读只做一条左侧色条 + 圆点，不整块染色：一屏多条未读时整块高亮反而看不出哪条是新的 */
.notify-item.is-unread { border-color: rgba(22, 132, 232, .22); }
.notify-item:active { background: #f7faff; }

.notify-icon {
  flex: none; display: grid; place-items: center;
  width: 38px; height: 38px; border-radius: 12px; font-size: 19px;
}
.notify-icon--blue { color: #1684e8; background: #e9f3ff; }
.notify-icon--amber { color: #b45309; background: #fff4e0; }
.notify-icon--green { color: #0f9d68; background: #e6f8f0; }
.notify-icon--gray { color: #55606e; background: #eef1f6; }

.notify-main { display: flex; flex-direction: column; gap: 5px; min-width: 0; flex: 1; }
.notify-title-row { display: flex; align-items: center; gap: 6px; }
.notify-title { font-size: 15px; font-weight: 600; color: var(--text); }
.notify-dot { flex: none; width: 7px; height: 7px; border-radius: 50%; background: var(--danger); }
.notify-body {
  font-size: 13px; line-height: 1.6; color: var(--text-2);
  display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden;
}
.notify-time { font-size: 12px; color: var(--muted); }
.notify-arrow { flex: none; margin-top: 10px; color: #c8d2e0; font-size: 14px; }

.notify-empty-hint { margin: 6px 0 0; line-height: 1.7; text-align: center; }

/* 恢复设置页那种白块列表的观感：宽屏下不把消息拉满整行 */
@media (min-width: 768px) {
  .notify-list { padding: 0 16px; }
}
</style>
