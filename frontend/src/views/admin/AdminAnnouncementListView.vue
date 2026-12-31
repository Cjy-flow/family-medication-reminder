<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import { listAdminAnnouncements, offlineAdminAnnouncement } from '../../api/admin'
import { adminAnnouncementStatusLabels } from '../../mock/dataset'
import { formatDateTime } from '../../utils/format'

const router = useRouter()
const items = ref([])
const loading = ref(true)

const summaryOf = (content) => {
  const text = String(content || '')
  return text.length > 80 ? `${text.slice(0, 80)}…` : text
}

const load = async () => {
  loading.value = true
  try {
    items.value = (await listAdminAnnouncements()) || []
  } catch (error) {
    items.value = []
  } finally {
    loading.value = false
  }
}

onMounted(load)

const openCreate = () => router.push('/admin/announcements/new')
const openDetail = (item) => router.push(`/admin/announcements/${item.id}`)
const openEdit = (item) => router.push(`/admin/announcements/${item.id}?edit=1`)

const offline = async (item) => {
  try {
    await showConfirmDialog({
      title: '确认下架公告',
      message: `下架后「${item.title}」不再展示，历史公告记录仍会保留。`
    })
  } catch (error) {
    return
  }
  try {
    await offlineAdminAnnouncement(item.id)
    showSuccessToast('公告已下架')
    load()
  } catch (error) {
    // 请求层已统一提示
  }
}
</script>

<template>
  <div>
    <div class="admin-toolbar">
      <span class="muted small">共 {{ items.length }} 条公告，发布后可在用户端展示，下架只隐藏不删除</span>
      <div class="admin-toolbar-spacer"></div>
      <van-button size="small" round type="primary" icon="plus" @click="openCreate">发布公告</van-button>
    </div>

    <div class="notice notice--plain mb-12">
      <van-icon name="info-o" />
      <span>公告正文只展示系统通知与已审核的用药资料说明，不提供诊断、处方或剂量建议。</span>
    </div>

    <div class="admin-card">
      <van-skeleton v-if="loading" title :row="5" style="padding: 16px;" />

      <div v-else-if="items.length" class="admin-table-wrap">
        <table class="admin-table">
          <thead>
            <tr>
              <th>标题</th>
              <th>正文摘要</th>
              <th class="col-nowrap">状态</th>
              <th class="col-nowrap">发布 / 下架时间</th>
              <th class="col-nowrap">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in items" :key="item.id">
              <td data-label="标题">
                <div class="cell-strong link-like" @click="openDetail(item)">{{ item.title }}</div>
                <div class="cell-sub">{{ item.id }} · {{ item.publishedBy || item.publisher || '-' }}</div>
              </td>
              <td data-label="正文摘要" @click="openDetail(item)">{{ summaryOf(item.content) }}</td>
              <td data-label="状态" class="col-nowrap">
                <span v-if="item.status === 'PUBLISHED' && new Date(item.publishedAt).getTime() > Date.now()">待生效</span>
                <StatusTag v-else :status="item.status" :labels="adminAnnouncementStatusLabels" />
              </td>
              <td data-label="发布 / 下架时间" class="col-nowrap">
                <div>{{ formatDateTime(item.publishedAt) }}</div>
                <div v-if="item.status === 'OFFLINE' && item.updatedAt" class="cell-sub">下架于 {{ formatDateTime(item.updatedAt) }}</div>
              </td>
              <td data-label="操作" class="col-actions">
                <van-button size="mini" plain type="primary" @click="openEdit(item)">编辑</van-button>
                <van-button
                  v-if="item.status !== 'OFFLINE'"
                  size="mini"
                  plain
                  type="danger"
                  @click="offline(item)"
                >
                  下架
                </van-button>
                <span v-else class="muted small">已下架</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-else class="admin-empty">
        <div class="admin-empty-title">暂无公告</div>
        <p class="admin-empty-desc">点击「发布公告」以书信格式编写并发布</p>
      </div>
    </div>
  </div>
</template>
