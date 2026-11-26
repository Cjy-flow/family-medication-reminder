<script setup>
import { computed, ref } from 'vue'
import { showSuccessToast } from 'vant'
import { useAuthStore } from '../stores/auth'
import { useProfileStore } from '../stores/profile'
import { useReminderStore } from '../stores/reminder'
import { PROFILE_TYPE_LABELS } from '../utils/format'

const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()

const show = ref(false)
const selected = ref('')
const submitting = ref(false)

const open = () => {
  selected.value = auth.profileId || profileStore.items[0]?.id || ''
  show.value = true
}

/**
 * 重名计数：只在存在同名档案时才补辨识信息。
 * 演示库里可以有三条都叫「李四」的档案，而 relationLabel 为空时三行一模一样，
 * 用户根本看不出自己选中了哪一条——"切换后没反应"有一半是这个造成的。
 */
const nameCounts = computed(() => {
  const counts = {}
  profileStore.items.forEach((item) => {
    counts[item.displayName] = (counts[item.displayName] || 0) + 1
  })
  return counts
})

const profileLabel = (profile) => {
  const base = `${PROFILE_TYPE_LABELS[profile.profileType] || profile.profileType}`
    + (profile.relationLabel ? ` · ${profile.relationLabel}` : '')
  // 单档案用户不该看到一串 id，因此只在重名时追加短标识
  return nameCounts.value[profile.displayName] > 1 && profile.id
    ? `${base} · 档案 ${String(profile.id).slice(-6)}`
    : base
}

const confirm = async () => {
  if (!selected.value) return
  if (selected.value === auth.profileId) {
    show.value = false
    return
  }
  submitting.value = true
  try {
    await auth.switchProfile(selected.value)

    /*
     * 切换后必须**立即重新拉取**，只 reset 是不够的。
     *
     * reset 清空 items，但此后没有任何人会再去拉：提醒页只在 onMounted 拉一次，
     * 唯一的补拉是到期扫描那个 20 秒的 tick。于是用户要等 0～20 秒才看到新档案的提醒，
     * 而这段空窗期页面渲染的是"暂无提醒"空态——看起来像这个档案根本没有数据。
     *
     * 放在弹层里而不是各页面里：切换入口有 5 处（首页/提醒/日历/我的/AI），
     * 改这里一次全覆盖；放在页面里就得改五遍，迟早漏一个。
     */
    reminderStore.reset()
    try {
      await reminderStore.load(true)
    } catch (error) {
      // 切换本身已经成功，刷新失败只影响本页显示，由请求层统一提示
    }

    showSuccessToast('已切换用药档案')
    show.value = false
  } catch (error) {
    // 错误信息已统一提示
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <van-popup v-model:show="show" position="bottom" round>
    <div class="card-title" style="padding: 18px 16px 6px;">
      <span>切换用药档案</span>
    </div>
    <p class="muted small" style="padding: 0 16px 8px; margin: 0;">切换后所有页面按新档案重新鉴权，可访问范围由后端授权决定。</p>
    <van-radio-group v-model="selected">
      <van-cell-group>
        <van-cell
          v-for="profile in profileStore.items"
          :key="profile.id"
          :title="profile.displayName"
          :label="profileLabel(profile)"
          clickable
          @click="selected = profile.id"
        >
          <template #right-icon>
            <van-radio :name="profile.id" />
          </template>
        </van-cell>
      </van-cell-group>
    </van-radio-group>
    <div style="padding: 16px;">
      <van-button block round type="primary" :loading="submitting" @click="confirm">确认切换</van-button>
    </div>
  </van-popup>
</template>
