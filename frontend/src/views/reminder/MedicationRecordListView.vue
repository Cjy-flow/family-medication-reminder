<script setup>
import { computed, onMounted, ref } from 'vue'
import AppNav from '../../components/AppNav.vue'
import EmptyState from '../../components/EmptyState.vue'
import StatusTag from '../../components/StatusTag.vue'
import { listMedicationRecords } from '../../api/reminders'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'
import { formatDateTime, formatDayLabel, recordActionLabels } from '../../utils/format'

const auth = useAuthStore()
const profileStore = useProfileStore()

const records = ref([])
const loading = ref(true)

const groups = computed(() => {
  const map = new Map()
  records.value.forEach((record) => {
    const label = formatDayLabel(record.actualAt)
    if (!map.has(label)) map.set(label, [])
    map.get(label).push(record)
  })
  return Array.from(map.entries()).map(([label, items]) => ({ label, items }))
})

onMounted(async () => {
  try {
    await profileStore.ensure()
    const list = await listMedicationRecords({ profileId: auth.profileId })
    records.value = list || []
  } catch (error) {
    // 忽略
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div class="page page--plain">
    <AppNav title="服药记录" />
    <div class="content">
      <div class="stack mt-12">
        <div class="notice notice--plain">
          <van-icon name="info-o" />
          <span>服药记录是不可覆盖的事实记录：每次确认、漏服、跳过或延后都会追加一条，用于追溯与告警判断。</span>
        </div>

        <van-skeleton v-if="loading" title :row="4" style="padding: 16px;" />

        <template v-else-if="groups.length">
          <div v-for="group in groups" :key="group.label" class="card card--flat" style="padding: 0;">
            <div class="muted small" style="padding: 12px 16px 4px;">{{ group.label }}</div>
            <div v-for="record in group.items" :key="record.id" class="list-cell">
              <div class="icon"><van-icon name="records" /></div>
              <div class="body">
                <h4>
                  {{ record.medicineName }}
                  <StatusTag :status="record.action" />
                </h4>
                <p>{{ recordActionLabels[record.action] || record.action }} · {{ record.actorName }}（{{ record.actorRole }}）</p>
                <p class="small">
                  {{ formatDateTime(record.actualAt) }}
                  <span v-if="record.profileName"> · {{ record.profileName }}</span>
                </p>
                <p v-if="record.note" class="small">备注：{{ record.note }}</p>
              </div>
            </div>
          </div>
        </template>

        <EmptyState v-else title="暂无服药记录" description="确认提醒后会自动生成不可覆盖的记录" icon="records" />
      </div>
    </div>
  </div>
</template>
