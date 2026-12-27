<script setup>
import { computed, onMounted, ref } from 'vue'
import { showConfirmDialog, showSuccessToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import {
  deleteAdminAiConversation,
  getAdminAiMessages,
  listAdminAiConversations,
  reviewAdminAiConversation
} from '../../api/admin'
import { adminAiReviewStatusLabels } from '../../mock/dataset'
import { formatDateTime } from '../../utils/format'

const items = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = 10
const loading = ref(true)
const status = ref('')
const userId = ref('')

const messagesVisible = ref(false)
const messages = ref([])
const messageTitle = ref('')
const messagesLoading = ref(false)

const reviewVisible = ref(false)
const submitting = ref(false)
const reviewTarget = ref(null)
const reviewForm = ref({ status: 'REVIEWED', note: '' })

const statusTabs = [
  { key: '', label: '全部' },
  { key: 'PENDING', label: '待审核' },
  { key: 'REVIEWED', label: '已复核' },
  { key: 'FLAGGED', label: '已标记' }
]

/** 后端把审核进度与对话生命周期分开：列表筛的是 reviewStatus。 */
const reviewStatusOf = (item) => item.reviewStatus || (item.status === 'ACTIVE' ? 'PENDING' : item.status)

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const canSubmitReview = computed(() => Boolean(reviewForm.value.note.trim()))

const load = async () => {
  loading.value = true
  try {
    const data = await listAdminAiConversations({
      status: status.value,
      userId: userId.value.trim(),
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

const changeStatus = (key) => {
  status.value = key
  applyFilter()
}

const go = (target) => {
  if (target < 1 || target > totalPages.value) return
  page.value = target
  load()
}

const openMessages = async (item) => {
  messageTitle.value = `会话 ${item.id} · ${item.userName || item.userId || '未知用户'}`
  messages.value = []
  messagesVisible.value = true
  messagesLoading.value = true
  try {
    messages.value = (await getAdminAiMessages(item.id)) || []
  } catch (error) {
    messages.value = []
  } finally {
    messagesLoading.value = false
  }
}

const openReview = (item) => {
  reviewTarget.value = item
  reviewForm.value = { status: 'REVIEWED', note: '' }
  reviewVisible.value = true
}

const submitReview = async () => {
  if (!reviewTarget.value || !canSubmitReview.value || submitting.value) return
  submitting.value = true
  try {
    await reviewAdminAiConversation(reviewTarget.value.id, {
      status: reviewForm.value.status,
      note: reviewForm.value.note.trim()
    })
    showSuccessToast('审核结果已提交')
    reviewVisible.value = false
    load()
  } catch (error) {
    // 请求层已统一提示
  } finally {
    submitting.value = false
  }
}

const remove = async (item) => {
  try {
    await showConfirmDialog({
      title: '删除问答会话',
      message: `将删除会话 ${item.id} 及其全部消息，无法恢复。请确认该会话已完成审核或无需留档。`,
      confirmButtonText: '删除',
      confirmButtonColor: '#ef4444'
    })
  } catch (error) {
    return
  }
  try {
    await deleteAdminAiConversation(item.id)
    showSuccessToast('会话已删除')
    load()
  } catch (error) {
    // 请求层已统一提示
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
      <van-field v-model="userId" placeholder="按用户 ID 筛选" clearable style="width: 220px;" @keyup.enter="applyFilter" />
      <van-button size="small" round @click="applyFilter">查询</van-button>
    </div>

    <div class="notice notice--plain mb-12">
      <van-icon name="info-o" />
      <span>审核只针对问答内容与引用来源，管理员不修改服药事实记录，也不提供诊断、处方或剂量建议。</span>
    </div>

    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="6" style="padding: 16px;" />

      <template v-else-if="items.length">
        <div class="admin-table-wrap">
          <table class="admin-table admin-table--wide">
            <thead>
              <tr>
                <th>会话 / 用户</th>
                <th>用户问题</th>
                <th class="col-nowrap">消息数</th>
                <th class="col-nowrap">审核状态</th>
                <th class="col-nowrap">创建时间</th>
                <th class="col-nowrap">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in items" :key="item.id">
                <td data-label="会话 / 用户">
                  <div class="cell-strong">{{ item.userName || item.userId || '未知用户' }}</div>
                  <div class="cell-sub">{{ item.id }} · {{ item.profileId || item.profileName || '未关联档案' }}</div>
                </td>
                <td data-label="用户问题">
                  <div>{{ item.title || item.lastUserQuestion || '-' }}</div>
                  <div v-if="item.reviewNote" class="cell-sub">审核说明：{{ item.reviewNote }}</div>
                </td>
                <td data-label="消息数" class="col-nowrap">{{ item.messageCount ?? 0 }}</td>
                <td data-label="审核状态" class="col-nowrap">
                  <StatusTag :status="reviewStatusOf(item)" :labels="adminAiReviewStatusLabels" />
                </td>
                <td data-label="创建时间" class="col-nowrap">{{ formatDateTime(item.createdAt) }}</td>
                <td data-label="操作" class="col-actions">
                  <van-button size="mini" plain @click="openMessages(item)">查看</van-button>
                  <van-button v-if="reviewStatusOf(item) === 'PENDING'" size="mini" plain type="primary" @click="openReview(item)">审核</van-button>
                  <van-button size="mini" plain type="danger" @click="remove(item)">删除</van-button>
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
        <div class="admin-empty-title">没有匹配的问答会话</div>
        <p class="admin-empty-desc">可调整审核状态或用户 ID 后重试</p>
      </div>
    </div>

    <van-popup v-model:show="messagesVisible" position="bottom" round style="max-height: 80vh; overflow-y: auto;">
      <div style="padding: 16px;">
        <div class="card-title"><span>{{ messageTitle }}</span></div>
        <van-skeleton v-if="messagesLoading" title :row="4" />
        <template v-else-if="messages.length">
          <div v-for="message in messages" :key="message.id" class="notice notice--plain mb-8" style="display: block;">
            <div class="strong">{{ message.role === 'USER' ? '用户提问' : '助手回答' }} · {{ formatDateTime(message.createdAt) }}</div>
            <p style="margin: 6px 0 0; line-height: 1.6;">{{ message.content }}</p>
            <div v-if="message.refusalReason" class="cell-sub text-danger">拒答原因：{{ message.refusalReason }}</div>
            <div v-if="message.citations?.length" class="mt-8">
              <div v-for="citation in message.citations" :key="citation.id" class="cell-sub">
                引用：{{ citation.sourceTitle }} · {{ citation.sourceVersion }} · {{ citation.excerpt }}
              </div>
            </div>
          </div>
        </template>
        <div v-else class="admin-empty">
          <div class="admin-empty-title">暂无消息记录</div>
        </div>
      </div>
    </van-popup>

    <van-popup v-model:show="reviewVisible" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>审核问答会话</span></div>
        <p class="muted small mb-12">{{ reviewTarget?.id }} · {{ reviewTarget?.title || reviewTarget?.lastUserQuestion }}</p>
        <van-field name="reviewStatus" label="审核结论">
          <template #input>
            <van-radio-group v-model="reviewForm.status" direction="horizontal">
              <van-radio name="REVIEWED">复核通过</van-radio>
              <van-radio name="FLAGGED">标记跟进</van-radio>
            </van-radio-group>
          </template>
        </van-field>
        <van-field
          v-model="reviewForm.note"
          label="审核说明"
          type="textarea"
          rows="3"
          maxlength="300"
          show-word-limit
          placeholder="请填写审核说明（必填）"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请填写审核说明' }]"
        />
        <div class="row mt-16">
          <van-button block round plain @click="reviewVisible = false">取消</van-button>
          <van-button block round type="primary" :loading="submitting" :disabled="!canSubmitReview || submitting" @click="submitReview">
            提交审核
          </van-button>
        </div>
      </div>
    </van-popup>
  </div>
</template>
