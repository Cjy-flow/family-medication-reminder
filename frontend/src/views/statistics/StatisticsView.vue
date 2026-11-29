<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { showToast } from 'vant'
import AppNav from '../../components/AppNav.vue'
import EmptyState from '../../components/EmptyState.vue'
import { getStatistics, getExpiring, exportStatisticsCsv } from '../../api/statistics'
import { useAuthStore } from '../../stores/auth'
import { useProfileStore } from '../../stores/profile'

const auth = useAuthStore()
const profileStore = useProfileStore()

const today = new Date().toISOString().slice(0, 10)
const daysAgo = (n) => new Date(Date.now() - n * 86400000).toISOString().slice(0, 10)

const from = ref(daysAgo(29))
const to = ref(today)
const profileId = ref('')
const loading = ref(true)
const exporting = ref(false)
const data = ref(null)
const expiring = ref(null)
const errorText = ref('')

const profiles = computed(() => profileStore.items || [])

const params = computed(() => ({
  profileId: profileId.value || undefined,
  from: from.value,
  to: to.value
}))

const summary = computed(() => data.value?.summary || null)
const plans = computed(() => data.value?.plans || [])
const expiringItems = computed(() => expiring.value?.items || [])

/** 按时服药率：后端没数据时为 null，不能拿 0% 冒充"一次都没按时吃" */
const rateText = computed(() => {
  const rate = summary.value?.adherenceRate
  return typeof rate === 'number' ? `${rate}%` : '暂无数据'
})

const load = async () => {
  if (from.value > to.value) {
    showToast('开始日期不能晚于结束日期')
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    const [statistics, expiringResult] = await Promise.all([
      getStatistics(params.value),
      getExpiring({ profileId: profileId.value || undefined, days: 30 })
    ])
    data.value = statistics || null
    expiring.value = expiringResult || null
  } catch (error) {
    data.value = null
    expiring.value = null
    errorText.value = '统计暂时无法加载，请稍后重试'
  } finally {
    loading.value = false
  }
}

const doExport = async () => {
  exporting.value = true
  try {
    await exportStatisticsCsv(params.value)
  } catch (error) {
    showToast({ message: error?.message || '报告导出失败', position: 'bottom' })
  } finally {
    exporting.value = false
  }
}

const number = (value) => (value === null || value === undefined || value === '' ? '-' : String(value))

onMounted(async () => {
  try { await profileStore.ensure() } catch (error) { /* 侧栏已有提示 */ }
  profileId.value = auth.profileId || profiles.value[0]?.id || ''
  await load()
})

watch([from, to, profileId], () => { load() })
</script>

<template>
  <div class="page page--plain">
    <AppNav title="用药统计" />
    <div class="content">
      <div class="hero hero--tight">
        <p>统计与管理</p>
        <h1>按时服药与药品消耗</h1>
        <small>按已登记的服药记录汇总，未登记不代表未服药</small>
      </div>

      <div class="card card--lift" style="margin-top: 12px;">
        <div class="card-title"><span>统计条件</span></div>
        <div class="row-wrap">
          <label class="filter-field">
            <span class="muted small">档案</span>
            <select v-model="profileId" class="filter-select">
              <option value="">当前档案</option>
              <option v-for="item in profiles" :key="item.id" :value="item.id">{{ item.displayName }}</option>
            </select>
          </label>
          <label class="filter-field">
            <span class="muted small">开始</span>
            <input v-model="from" type="date" class="filter-select" :max="to" />
          </label>
          <label class="filter-field">
            <span class="muted small">结束</span>
            <input v-model="to" type="date" class="filter-select" :max="today" />
          </label>
        </div>
        <div class="row mt-12">
          <van-button size="small" plain type="primary" @click="load">重新统计</van-button>
          <van-button size="small" type="primary" :loading="exporting" @click="doExport">导出 CSV 报告</van-button>
        </div>
      </div>

      <van-skeleton v-if="loading" title :row="6" style="padding: 16px;" />

      <template v-else-if="errorText">
        <EmptyState :title="errorText" description="确认后端已启动后重试" icon="warning-o" />
      </template>

      <template v-else>
        <!-- 按时服药率 -->
        <div class="section-title">依从性概览</div>
        <div class="card card--flat">
          <div class="rate-block">
            <strong class="rate-value">{{ rateText }}</strong>
            <span class="muted small">按时服药率 = 已服 ÷（已服 + 漏服）</span>
          </div>
          <div class="metric-grid">
            <div class="metric"><strong>{{ number(summary?.expected) }}</strong><span>应服次数</span></div>
            <div class="metric"><strong>{{ number(summary?.taken) }}</strong><span>已服</span></div>
            <div class="metric"><strong>{{ number(summary?.missed) }}</strong><span>漏服</span></div>
            <div class="metric"><strong>{{ number(summary?.skipped) }}</strong><span>跳过</span></div>
            <div class="metric"><strong>{{ number(summary?.pending) }}</strong><span>待确认</span></div>
            <div class="metric"><strong>{{ number(summary?.activeDays) }}</strong><span>有安排天数</span></div>
          </div>
          <p class="muted small mt-12" style="margin-bottom: 0; line-height: 1.7;">
            {{ data?.from }} 至 {{ data?.to }} · {{ data?.profileName || '未选择档案' }}
          </p>
        </div>

        <!-- 有效期预警 -->
        <div class="section-title">有效期预警（{{ expiring?.withinDays || 30 }} 天内）</div>
        <div class="card card--flat">
          <template v-if="expiringItems.length">
            <div v-for="item in expiringItems" :key="item.planId" class="expiry-row">
              <div class="expiry-days" :class="{ 'is-urgent': item.daysToExpiry <= 7 }">
                {{ item.daysToExpiry }}<small>天</small>
              </div>
              <div class="expiry-body">
                <strong>{{ item.medicineName }}</strong>
                <span class="muted small">{{ item.profileName }} · 有效期至 {{ item.expiryDate }}</span>
                <span v-if="item.remainingQuantity !== null && item.remainingQuantity !== undefined" class="muted small">
                  剩余 {{ item.remainingQuantity }}{{ item.quantityUnit || '' }}
                </span>
                <span class="muted small">{{ item.dosageText || '' }}</span>
              </div>
            </div>
          </template>
          <p v-else class="muted small" style="margin: 0;">近 30 天没有到期的在服药品。</p>
        </div>

        <!-- 消耗与剩余 -->
        <div class="section-title">药品消耗与剩余估算</div>
        <div class="card card--flat">
          <template v-if="plans.length">
            <div v-for="plan in plans" :key="plan.planId" class="plan-row">
              <div class="plan-head">
                <strong>{{ plan.medicineName }}</strong>
                <span class="muted small">{{ plan.dosageText || '用法未填写' }}</span>
              </div>
              <div class="plan-metrics">
                <span>已服 {{ plan.takenDoses }} 次</span>
                <span>漏服 {{ plan.missedDoses }} 次</span>
                <span>区间消耗 {{ number(plan.consumed) }}</span>
              </div>
              <div class="plan-metrics">
                <span>剩余 {{ number(plan.remainingQuantity) }}{{ plan.quantityUnit || '' }}</span>
                <span v-if="plan.dailyConsumption !== null && plan.dailyConsumption !== undefined">日均 {{ plan.dailyConsumption }}</span>
                <span v-if="plan.daysRemaining !== null && plan.daysRemaining !== undefined">预计可用 {{ plan.daysRemaining }} 天</span>
                <span v-if="plan.expiryDate">有效期 {{ plan.expiryDate }}</span>
              </div>
              <p v-if="plan.remainingQuantity === null || plan.remainingQuantity === undefined" class="muted small" style="margin: 6px 0 0;">
                未登记库存数量，剩余与耗尽时间不作估算。
              </p>
            </div>
          </template>
          <p v-else class="muted small" style="margin: 0;">所选区间内没有服药记录。</p>
        </div>

        <p class="muted small" style="margin: 12px 0 24px; line-height: 1.7;">{{ data?.disclaimer }}</p>
      </template>
    </div>
  </div>
</template>

<style scoped>
.filter-field { display: flex; flex-direction: column; gap: 4px; flex: 1; min-width: 96px; }
.filter-select {
  width: 100%; padding: 8px 10px; font-size: 13px; color: #1a1f29;
  background: #fff; border: 1px solid #e3e8f0; border-radius: 10px; outline: none;
}
.rate-block { display: flex; flex-direction: column; align-items: center; gap: 6px; padding: 12px 0 18px; }
.rate-value { font-size: 40px; line-height: 1.1; color: #1677ff; font-weight: 700; }
.metric-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; }
.metric { display: flex; flex-direction: column; align-items: center; gap: 4px; padding: 12px 4px; background: #f7f9fc; border-radius: 12px; }
.metric strong { font-size: 20px; color: #1a1f29; }
.metric span { font-size: 12px; color: #6b7385; }
.expiry-row { display: flex; gap: 12px; align-items: flex-start; padding: 12px 0; border-bottom: 1px solid #eef1f6; }
.expiry-row:last-child { border-bottom: none; }
.expiry-days { flex: 0 0 62px; display: flex; align-items: baseline; justify-content: center; gap: 2px; padding: 8px 0; border-radius: 12px; background: #fff5e6; color: #d46b08; font-size: 24px; font-weight: 700; }
.expiry-days.is-urgent { background: #fff1f0; color: #cf1322; }
.expiry-days small { font-size: 12px; font-weight: 400; }
.expiry-body { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
.plan-row { padding: 14px 0; border-bottom: 1px solid #eef1f6; }
.plan-row:last-child { border-bottom: none; }
.plan-head { display: flex; flex-direction: column; gap: 3px; margin-bottom: 8px; }
.plan-metrics { display: flex; flex-wrap: wrap; gap: 8px 16px; font-size: 13px; color: #404858; margin-bottom: 4px; }
</style>
