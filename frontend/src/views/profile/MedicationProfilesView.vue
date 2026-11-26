<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showSuccessToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import EmptyState from '../../components/EmptyState.vue'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { useReminderStore } from '../../stores/reminder'
import { PROFILE_TYPE_LABELS } from '../../utils/format'

const router = useRouter()
const auth = useAuthStore()
const profileStore = useProfileStore()
const reminderStore = useReminderStore()
const loading = ref(true)
const switching = ref('')

onMounted(async () => {
  try {
    await profileStore.ensure(true)
  } catch (error) {
    // 忽略
  } finally {
    loading.value = false
  }
})

const switchTo = async (profile) => {
  if (profile.id === auth.profileId) return
  switching.value = profile.id
  try {
    await auth.switchProfile(profile.id)
    reminderStore.reset()
    showSuccessToast(`已切换到「${profile.displayName}」`)
  } catch (error) {
    // 已提示
  } finally {
    switching.value = ''
  }
}
</script>

<template>
  <div class="page page--plain page--footer">
    <AppNav title="用药档案" />
    <div class="content">
      <div class="stack mt-12">
        <div class="notice">
          <van-icon name="info-o" />
          <span>账号与用药档案是解耦的：一个账号可以管理本人档案，也可以在获得照护授权后查看被照护者档案。</span>
        </div>

        <van-skeleton v-if="loading" title :row="4" style="padding: 16px;" />

        <EmptyState
          v-else-if="!profileStore.items.length"
          title="暂无可访问的用药档案"
          description="先新建本人档案；家人代录的非处方药计划可通过家庭计划码接收"
          icon="notes-o"
        />

        <template v-else>
          <div v-for="profile in profileStore.items" :key="profile.id" class="card card--flat">
            <div class="row-between">
              <div class="grow">
                <p class="strong" style="margin: 0 0 4px;">
                  {{ profile.displayName }}
                  <van-tag v-if="profile.id === auth.profileId" round plain type="primary" style="margin-left: 6px;">当前档案</van-tag>
                </p>
                <p class="muted small" style="margin: 0;">
                  {{ PROFILE_TYPE_LABELS[profile.profileType] || profile.profileType }} · {{ profile.relationLabel || '-' }}
                </p>
              </div>
              <van-tag round plain>{{ profile.status === 'ACTIVE' ? '可用' : '已归档' }}</van-tag>
            </div>
            <div class="kv mt-8"><span class="kv-label">出生日期</span><span class="kv-value">{{ profile.birthDate || '未填写' }}</span></div>
            <div class="kv"><span class="kv-label">紧急联系人</span><span class="kv-value">{{ profile.emergencyContactName || '未填写' }}</span></div>
            <div class="kv"><span class="kv-label">创建原因</span><span class="kv-value">{{ profile.creationReason }}</span></div>
            <div class="row mt-12">
              <!--
                与详情页同一规则：已经是当前档案的，按钮禁用并把文案改成「当前档案」。
                原来这里是静态文案且不禁用，而 switchTo 里又有一条
                `if (profile.id === auth.profileId) return` —— 于是"点当前档案"成了一个
                可点、无反应、也不报错的按钮。用户只会得出"这个功能坏了"的结论，
                而实际上当前状态本来就是对的，是按钮没有把它说出来。
              -->
              <van-button
                size="small"
                plain
                type="primary"
                :disabled="profile.id === auth.profileId"
                :loading="switching === profile.id"
                @click="switchTo(profile)"
              >
                {{ profile.id === auth.profileId ? '当前档案' : '设为当前档案' }}
              </van-button>
              <van-button size="small" plain @click="router.push(`/profiles/${profile.id}`)">查看详情</van-button>
            </div>
          </div>
        </template>
      </div>
    </div>

    <div class="footer-bar">
      <div class="inner">
        <van-button round type="primary" icon="plus" @click="router.push('/profiles/new')">新建用药档案</van-button>
      </div>
    </div>
  </div>
</template>
