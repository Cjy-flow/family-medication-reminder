<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { showSuccessToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import ReviewSheet from '../../components/ReviewSheet.vue'
import { listAlarms, submitAlarmAction } from '../../api/admin'
import { alarmActionLabels } from '../../mock/dataset'
import { formatDateTime } from '../../utils/format'

const route = useRoute()
const openStatuses = ['PENDING', 'PROCESSING', 'ESCALATED']
const items = ref([])
const loading = ref(true)
const submitting = ref(false)
const status = ref(route.query.status === 'OPEN' ? 'OPEN' : '')
const riskLevel = ref('')
const reviewSheet = ref(null)
const pendingAction = ref(null)

const statusTabs = [
  { key: '', label: '全部' },
  { key: 'OPEN', label: '待处置' },
  { key: 'PENDING', label: '待处理' },
  { key: 'PROCESSING', label: '处理中' },
  { key: 'ESCALATED', label: '升级处理' },
  { key: 'CLOSED', label: '已关闭' }
]

const riskTabs = [
  { key: '', label: '全部等级' },
  { key: 'HIGH', label: '高风险' },
  { key: 'MEDIUM', label: '中风险' },
  { key: 'LOW', label: '低风险' }
]

/** 可选处置动作：高风险告警默认保持限制，解除限制需要单独动作 */
const ALARM_ACTIONS = ['START_PROCESSING', 'CLOSE', 'MARK_FALSE_POSITIVE', 'ESCALATE', 'KEEP_RESTRICTED', 'LIFT_RESTRICTION']
const sheetActions = computed(() => ALARM_ACTIONS.map((code) => ({ code, name: alarmActionLabels[code] || code })))

const load = async () => {
  loading.value = true
  try {
    const alarms = (await listAlarms({ status: status.value === 'OPEN' ? '' : status.value, riskLevel: riskLevel.value })) || []
    items.value = status.value === 'OPEN' ? alarms.filter((item) => openStatuses.includes(item.status)) : alarms
  } catch (error) {
    items.value = []
  } finally {
    loading.value = false
  }
}

onMounted(load)

const changeStatus = (key) => {
  status.value = key
  load()
}

const changeRisk = (key) => {
  riskLevel.value = key
  load()
}

const openAction = (alarm) => {
  pendingAction.value = alarm
}

const chooseAction = (action) => {
  const alarm = pendingAction.value
  pendingAction.value = null
  reviewSheet.value.open({ id: alarm.id, action: action.code, label: action.name, name: alarm.alarmTypeLabel })
}

const onConfirm = async ({ note, payload }) => {
  submitting.value = true
  try {
    await submitAlarmAction(payload.id, { action: payload.action, resultNote: note })
    reviewSheet.value.close()
    showSuccessToast(`已执行：${payload.label}`)
    load()
  } catch (error) {
    // 请求层已统一提示
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div>
    <div class="admin-toolbar">
      <div class="admin-filters">
        <span
          v-for="tab in statusTabs"
          :key="tab.key || 'all'"
          class="chip"
          :class="status === tab.key ? 'chip--brand' : 'chip--plain'"
          @click="changeStatus(tab.key)"
        >
          {{ tab.label }}
        </span>
      </div>
      <div class="admin-toolbar-spacer"></div>
      <div class="admin-filters">
        <span
          v-for="tab in riskTabs"
          :key="tab.key || 'all-risk'"
          class="chip"
          :class="riskLevel === tab.key ? 'chip--brand' : 'chip--plain'"
          @click="changeRisk(tab.key)"
        >
          {{ tab.label }}
        </span>
      </div>
    </div>

    <div class="notice notice--danger mb-12">
      <van-icon name="shield-o" />
      <span>
        高风险告警在处置前会持续冻结相关操作；每条告警保存触发用户、目标档案/药品、请求摘要与处置结果，
        每次处置都必须填写说明并写入审计日志。
      </span>
    </div>

    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="5" style="padding: 16px;" />

      <div v-else-if="items.length" class="admin-table-wrap">
        <table class="admin-table admin-table--wide">
          <thead>
            <tr>
              <th class="col-nowrap">风险</th>
              <th>告警类型</th>
              <th>触发账号</th>
              <th>目标</th>
              <th>请求摘要与处置记录</th>
              <th class="col-nowrap">触发时间</th>
              <th class="col-nowrap">限制</th>
              <th class="col-nowrap">状态</th>
              <th class="col-nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="alarm in items" :key="alarm.id">
              <td data-label="风险" class="col-nowrap"><StatusTag :status="alarm.riskLevel" /></td>
              <td data-label="告警类型">
                <div class="cell-strong">{{ alarm.alarmTypeLabel || alarm.alarmType }}</div>
                <div class="cell-sub">{{ alarm.id }}</div>
              </td>
              <td data-label="触发账号">{{ alarm.triggerUserName || '未知' }}</td>
              <td data-label="目标">
                <div>{{ alarm.targetProfileName || '-' }}</div>
                <div v-if="alarm.targetMedicineName" class="cell-sub">药品 {{ alarm.targetMedicineName }}</div>
              </td>
              <td data-label="请求摘要与处置记录">
                <div>{{ alarm.requestSummary }}</div>
                <div v-if="alarm.actions?.length" class="admin-action-list">
                  <p v-for="action in alarm.actions" :key="action.id">
                    · {{ alarmActionLabels[action.action] || action.action }}：{{ action.resultNote }}
                    （{{ action.operatorName }}，{{ formatDateTime(action.createdAt) }}）
                  </p>
                </div>
              </td>
              <td data-label="触发时间" class="col-nowrap">{{ formatDateTime(alarm.triggeredAt) }}</td>
              <td data-label="限制" class="col-nowrap">
                <span v-if="alarm.restrictionActive" class="text-danger">限制生效中</span>
                <span v-else class="muted">未限制</span>
              </td>
              <td data-label="状态" class="col-nowrap">
                <StatusTag :status="alarm.status" :text="alarm.status === 'PENDING' ? '待处理' : ''" />
              </td>
              <td data-label="操作" class="col-actions">
                <van-button size="mini" plain type="primary" @click="openAction(alarm)">处置</van-button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-else class="admin-empty">
        <div class="admin-empty-title">没有匹配的告警</div>
        <p class="admin-empty-desc">可切换风险等级或状态筛选</p>
      </div>
    </div>

    <van-popup :show="Boolean(pendingAction)" position="bottom" round @update:show="(value) => !value && (pendingAction = null)">
      <div style="padding: 16px;">
        <div class="card-title"><span>选择处置动作</span></div>
        <van-cell
          v-for="action in sheetActions"
          :key="action.code"
          :title="action.name"
          clickable
          @click="chooseAction(action)"
        />
      </div>
    </van-popup>

    <ReviewSheet
      ref="reviewSheet"
      title="填写处置说明"
      placeholder="处置结果会写入告警处置记录与审计日志"
      :submitting="submitting"
      @confirm="onConfirm"
    />
  </div>
</template>
