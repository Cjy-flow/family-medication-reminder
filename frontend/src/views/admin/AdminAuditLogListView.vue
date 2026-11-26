<script setup>
import { computed, onMounted, ref } from 'vue'
import StatusTag from '../../components/StatusTag.vue'
import { listAuditLogs } from '../../api/admin'
import { auditActionLabels } from '../../mock/dataset'
import { formatDateTime } from '../../utils/format'

const items = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = 10
const loading = ref(true)

const action = ref('')
const result = ref('')
const keyword = ref('')

const resultTabs = [
  { key: '', label: '全部结果' },
  { key: 'SUCCESS', label: '成功' },
  { key: 'REJECTED', label: '已驳回' },
  { key: 'DENIED', label: '被拒绝' }
]

const actionOptions = computed(() => [
  { text: '全部动作', value: '' },
  ...Object.entries(auditActionLabels).map(([value, text]) => ({ text, value }))
])

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))

const load = async () => {
  loading.value = true
  try {
    const data = await listAuditLogs({
      action: action.value,
      result: result.value,
      keyword: keyword.value.trim(),
      page: page.value,
      pageSize
    })
    items.value = data?.items || []
    total.value = data?.total || 0
  } catch (error) {
    items.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

onMounted(load)

const applyFilter = () => {
  page.value = 1
  load()
}

const changeResult = (key) => {
  result.value = key
  applyFilter()
}

const go = (target) => {
  if (target < 1 || target > totalPages.value) return
  page.value = target
  load()
}
</script>

<template>
  <div>
    <div class="admin-toolbar">
      <van-dropdown-menu style="min-width: 200px;">
        <van-dropdown-item v-model="action" :options="actionOptions" @change="applyFilter" />
      </van-dropdown-menu>
      <div class="admin-filters">
        <span
          v-for="tab in resultTabs"
          :key="tab.key || 'all-result'"
          class="chip"
          :class="result === tab.key ? 'chip--brand' : 'chip--plain'"
          @click="changeResult(tab.key)"
        >
          {{ tab.label }}
        </span>
      </div>
      <div class="admin-toolbar-spacer"></div>
      <van-field v-model="keyword" placeholder="搜索操作人 / 对象 / 说明 / 请求号" clearable style="width: 280px;" @keyup.enter="applyFilter" />
      <van-button size="small" round @click="applyFilter">查询</van-button>
    </div>

    <div class="notice notice--plain mb-12">
      <van-icon name="info-o" />
      <span>
        审计日志只记录「谁、什么时候、对谁、做了什么、结果如何」，不保存证件影像与病历正文。
        越权访问也会留痕，便于回溯。
      </span>
    </div>

    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="6" style="padding: 16px;" />

      <template v-else-if="items.length">
        <div class="admin-table-wrap">
          <table class="admin-table admin-table--wide">
            <thead>
              <tr>
                <th class="col-nowrap">时间</th>
                <th>操作人</th>
                <th class="col-nowrap">动作</th>
                <th>对象</th>
                <th>说明</th>
                <th class="col-nowrap">结果</th>
                <th class="col-nowrap">请求号 / 来源</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in items" :key="item.id">
                <td data-label="时间" class="col-nowrap">{{ formatDateTime(item.createdAt) }}</td>
                <td data-label="操作人">
                  <div class="cell-strong">{{ item.operatorName }}</div>
                  <div class="cell-sub">{{ item.operatorRole }}</div>
                </td>
                <td data-label="动作" class="col-nowrap">{{ auditActionLabels[item.action] || item.action }}</td>
                <td data-label="对象">
                  <div>{{ item.targetName }}</div>
                  <div class="cell-sub">{{ item.targetType }}</div>
                </td>
                <td data-label="说明">{{ item.detail }}</td>
                <td data-label="结果" class="col-nowrap"><StatusTag :status="item.result" /></td>
                <td data-label="请求号 / 来源" class="col-nowrap">
                  <div>{{ item.requestId }}</div>
                  <div class="cell-sub">{{ item.ip }}</div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="admin-pager">
          <span>共 {{ total }} 条，第 {{ page }} / {{ totalPages }} 页</span>
          <div class="admin-pager-actions">
            <van-button size="mini" plain :disabled="page <= 1" @click="go(page - 1)">上一页</van-button>
            <van-button size="mini" plain :disabled="page >= totalPages" @click="go(page + 1)">下一页</van-button>
          </div>
        </div>
      </template>

      <div v-else class="admin-empty">
        <div class="admin-empty-title">没有匹配的审计记录</div>
        <p class="admin-empty-desc">可调整动作、结果或关键字后重试</p>
      </div>
    </div>
  </div>
</template>
