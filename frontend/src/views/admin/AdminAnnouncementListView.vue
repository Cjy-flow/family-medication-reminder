<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { showConfirmDialog, showSuccessToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import { createAdminAnnouncement, listAdminAnnouncements, offlineAdminAnnouncement } from '../../api/admin'
import { adminAnnouncementStatusLabels } from '../../mock/dataset'
import { formatDateTime } from '../../utils/format'

const items = ref([])
const loading = ref(true)
const submitting = ref(false)
const formVisible = ref(false)
const form = reactive({ title: '', content: '' })

const canSave = computed(() => Boolean(form.title.trim() && form.content.trim()))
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

const openCreate = () => {
  Object.assign(form, { title: '', content: '' })
  formVisible.value = true
}

const save = async () => {
  if (!canSave.value || submitting.value) return
  submitting.value = true
  try {
    await createAdminAnnouncement({ title: form.title.trim(), content: form.content.trim() })
    showSuccessToast('公告已发布')
    formVisible.value = false
    load()
  } catch (error) {
    // 请求层已统一提示
  } finally {
    submitting.value = false
  }
}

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
                <div class="cell-strong">{{ item.title }}</div>
                <div class="cell-sub">{{ item.id }} · {{ item.publishedBy || item.publisher || '-' }}</div>
              </td>
              <td data-label="正文摘要">{{ summaryOf(item.content) }}</td>
              <td data-label="状态" class="col-nowrap">
                <StatusTag :status="item.status" :labels="adminAnnouncementStatusLabels" />
              </td>
              <td data-label="发布 / 下架时间" class="col-nowrap">
                <div>{{ formatDateTime(item.publishedAt) }}</div>
                <div v-if="item.status === 'OFFLINE' && item.updatedAt" class="cell-sub">下架于 {{ formatDateTime(item.updatedAt) }}</div>
              </td>
              <td data-label="操作" class="col-actions">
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
        <p class="admin-empty-desc">点击「发布公告」填写标题与正文</p>
      </div>
    </div>

    <van-popup v-model:show="formVisible" position="bottom" round>
      <div style="padding: 16px;">
        <div class="card-title"><span>发布公告</span></div>
        <van-field
          v-model="form.title"
          label="标题"
          placeholder="请输入公告标题（必填）"
          maxlength="200"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入公告标题' }]"
        />
        <van-field
          v-model="form.content"
          label="正文"
          type="textarea"
          rows="4"
          maxlength="1000"
          show-word-limit
          placeholder="请输入公告正文（必填）"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入公告正文' }]"
        />
        <div class="row mt-16">
          <van-button block round plain @click="formVisible = false">取消</van-button>
          <van-button block round type="primary" :loading="submitting" :disabled="!canSave || submitting" @click="save">发布</van-button>
        </div>
      </div>
    </van-popup>
  </div>
</template>
