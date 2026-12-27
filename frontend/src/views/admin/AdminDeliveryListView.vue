<script setup>
import { computed, onMounted, ref } from 'vue'
import StatusTag from '../../components/StatusTag.vue'
import { listAdminDeliveries } from '../../api/admin'
import { formatDateTime } from '../../utils/format'

/**
 * 提醒投递台账（只读），channel=SMS_DEMO 时即「虚拟短信箱」。
 *
 * 数据直接来自 reminder_deliveries：每条提醒发出前先在同一事务里登记，
 * 发送后再回写 ACCEPTED/FAILED/SKIPPED 与原因。这里只读不改，
 * 也不展示档案、药品、openid 或手机号——排查送达不需要这些。
 */
const CHANNEL_LABELS = {
  SMS_DEMO: '模拟短信',
  WECHAT: '微信订阅消息',
  IN_APP: '站内消息',
  SMS: '短信'
}

const STATUS_LABELS = {
  CREATED: '已写入',
  PENDING: '待发送',
  SENDING: '提交中',
  ACCEPTED: '已受理',
  SENT: '已提交网关',
  DELIVERED: '已送达',
  SIMULATED: '已模拟',
  FAILED: '发送失败',
  SKIPPED: '已跳过'
}

const channelTabs = [
  { key: '', label: '全部渠道' },
  { key: 'SMS_DEMO', label: '虚拟短信箱' },
  { key: 'WECHAT', label: '微信订阅消息' },
  { key: 'IN_APP', label: '站内消息' },
  { key: 'SMS', label: '短信' }
]

const statusOptions = [
  { text: '全部状态', value: '' },
  ...Object.entries(STATUS_LABELS).map(([value, text]) => ({ text, value }))
]

const items = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = 20
const loading = ref(true)

const channel = ref('')
const status = ref('')
const keyword = ref('')

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))

/** 当前筛选是「虚拟短信箱」时换一套提示，避免管理员误以为真的发了短信 */
const isSmsBox = computed(() => channel.value === 'SMS_DEMO')

const load = async () => {
  loading.value = true
  try {
    const data = await listAdminDeliveries({
      channel: channel.value,
      status: status.value,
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

const changeChannel = (key) => {
  channel.value = key
  applyFilter()
}

const go = (target) => {
  if (target < 1 || target > totalPages.value) return
  page.value = target
  load()
}

const channelText = (value) => CHANNEL_LABELS[value] || value || '—'
</script>

<template>
  <div>
    <div class="admin-toolbar">
      <div class="admin-filters">
        <span
          v-for="tab in channelTabs"
          :key="tab.key || 'all-channel'"
          class="chip"
          :class="channel === tab.key ? 'chip--brand' : 'chip--plain'"
          @click="changeChannel(tab.key)"
        >
          {{ tab.label }}
        </span>
      </div>
      <div class="admin-toolbar-spacer"></div>
      <van-dropdown-menu style="min-width: 150px;">
        <van-dropdown-item v-model="status" :options="statusOptions" @change="applyFilter" />
      </van-dropdown-menu>
      <van-field v-model="keyword" placeholder="搜索接收人 / 备注" clearable style="width: 240px;" @keyup.enter="applyFilter" />
      <van-button size="small" round @click="applyFilter">查询</van-button>
    </div>

    <div class="notice notice--plain mb-12">
      <van-icon name="info-o" />
      <span v-if="isSmsBox">
        虚拟短信箱只保存模拟发送记录，不连接运营商网关、不发到手机；状态为「已模拟」表示已写入本地台账。
      </span>
      <span v-else>
        「已受理 / 已模拟」只代表渠道已接收或已写入本地台账，不等于送达手机，更不等于用户已服药；
        用户是否服药以服药记录为准。「已跳过」为发送前复核发现订阅额度耗尽、任务已暂停或授权已撤销。
      </span>
    </div>

    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="6" style="padding: 16px;" />

      <template v-else-if="items.length">
        <div class="admin-table-wrap">
          <table class="admin-table admin-table--wide">
            <thead>
              <tr>
                <th class="col-nowrap">登记时间</th>
                <th>接收人</th>
                <th class="col-nowrap">渠道</th>
                <th class="col-nowrap">状态</th>
                <th class="col-nowrap">尝试次数</th>
                <th>投递说明</th>
                <th class="col-nowrap">最后更新</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in items" :key="item.id">
                <td data-label="登记时间" class="col-nowrap">{{ formatDateTime(item.createdAt) }}</td>
                <td data-label="接收人">
                  <div class="cell-strong">{{ item.recipientName || '已注销或不存在' }}</div>
                </td>
                <td data-label="渠道" class="col-nowrap">{{ channelText(item.channel) }}</td>
                <td data-label="状态" class="col-nowrap">
                  <StatusTag :status="item.status" :labels="STATUS_LABELS" />
                </td>
                <td data-label="尝试次数" class="col-nowrap">{{ item.attempts ?? 0 }}</td>
                <td data-label="投递说明">{{ item.note || '—' }}</td>
                <td data-label="最后更新" class="col-nowrap">{{ formatDateTime(item.updatedAt) }}</td>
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
        <div class="admin-empty-title">暂无投递记录</div>
        <p class="admin-empty-desc">提醒任务触发后会在这里留下记录，可调整渠道、状态或关键字后重试</p>
      </div>
    </div>
  </div>
</template>