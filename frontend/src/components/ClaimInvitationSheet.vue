<script setup>
import { ref, watch } from 'vue'
import { showSuccessToast, showToast } from 'vant'
import { claimFamilyInvitation } from '../api/family'

/**
 * 输入邀请码认领邀请。
 *
 * 抽成组件而不是各页各写一份：首页要给被邀请人一个快捷入口，
 * 家庭页也要有——而"认领"只有一种正确行为（落账号、不变状态、失败要说话），
 * 抄成两份的那一份迟早会漏掉其中一条。
 *
 * 用法：<ClaimInvitationSheet v-model:show="showClaim" @claimed="onClaimed" />
 */
const props = defineProps({
  show: { type: Boolean, default: false }
})
const emit = defineEmits(['update:show', 'claimed'])

const code = ref('')
const saving = ref(false)

// 每次打开都清空：上次输错的码留在框里，用户会以为"我改过了"，反复提交同一个错码
watch(() => props.show, (visible) => {
  if (visible) code.value = ''
})

const close = () => emit('update:show', false)

const submit = async () => {
  const value = code.value.trim()
  if (!value) {
    showToast('请输入邀请码')
    return
  }
  saving.value = true
  try {
    await claimFamilyInvitation({ code: value })
    close()
    showSuccessToast('已认领，请在「待处理邀请」中确认')
    emit('claimed')
  } catch (error) {
    // 请求层已提示（邀请码无效 / 已被认领 / 不能认领自己发起的）
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <van-popup :show="show" position="bottom" round @update:show="emit('update:show', $event)">
    <div style="padding: 16px;">
      <div class="card-title"><span>输入邀请码</span></div>
      <p class="muted small" style="margin: 0 0 12px;">
        请向发起人索取邀请码（形如 FAM-A5B71B70）。认领只是把邀请挂到你的账号上，之后你可以再决定接受还是拒绝。
      </p>
      <van-field
        v-model="code"
        label="邀请码"
        placeholder="FAM-XXXXXXXX"
        name="invitation-code"
        autocomplete="off"
        autocorrect="off"
        autocapitalize="characters"
        :spellcheck="false"
        @keyup.enter="submit"
      />
      <van-button block round type="primary" class="mt-16" :loading="saving" @click="submit">认领邀请</van-button>
    </div>
  </van-popup>
</template>
