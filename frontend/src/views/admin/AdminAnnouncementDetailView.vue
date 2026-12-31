<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showSuccessToast } from 'vant'
import StatusTag from '../../components/StatusTag.vue'
import { createAdminAnnouncement, getAdminAnnouncement, updateAdminAnnouncement } from '../../api/admin'
import { adminAnnouncementStatusLabels } from '../../mock/dataset'
import { formatDateTime } from '../../utils/format'

const route = useRoute()
const router = useRouter()
const isEditRoute = Boolean(route.params.id)

const item = ref(null)
const loading = ref(isEditRoute)
const notFound = ref(false)
const submitting = ref(false)
const editing = ref(!isEditRoute || route.query.edit === '1')

const form = reactive({
  title: '',
  salutation: '',
  content: '',
  signature: '',
  signDate: ''
})

const load = async (targetId) => {
  loading.value = true
  notFound.value = false
  try {
    const data = await getAdminAnnouncement(targetId)
    item.value = data
    Object.assign(form, {
      title: data.title || '',
      salutation: data.salutation || '',
      content: data.content || '',
      signature: data.signature || '',
      signDate: data.signDate || ''
    })
  } catch (error) {
    notFound.value = true
  } finally {
    loading.value = false
  }
}

const initFromRoute = () => {
  const targetId = route.params.id
  if (targetId) {
    editing.value = route.query.edit === '1'
    load(targetId)
  } else {
    editing.value = true
    item.value = null
    Object.assign(form, { title: '', salutation: '', content: '', signature: '', signDate: '' })
    notFound.value = false
    loading.value = false
  }
}

onMounted(initFromRoute)
watch(() => route.params.id, (nextId) => {
  if (nextId) {
    editing.value = route.query.edit === '1'
    load(nextId)
  }
})

/** 书信内容：编辑态取表单实时值，查看态取已保存值。 */
const letter = computed(() => {
  if (editing.value) {
    return {
      title: form.title,
      salutation: form.salutation,
      content: form.content,
      signature: form.signature,
      signDate: form.signDate,
      publishedAt: item.value?.publishedAt || null
    }
  }
  return item.value || {}
})

const displayDate = computed(() => {
  if (editing.value) return '（保存后立即发布）'
  const at = letter.value.publishedAt
  if (!at) return formatDateTime(new Date().toISOString())
  if (new Date(at).getTime() > Date.now()) return `（计划于 ${formatDateTime(at)} 生效）`
  return formatDateTime(at)
})

/** 落款日期：优先用填写的落款日期，否则降级为发布日期。 */
const signDateText = computed(() => {
  const sd = (letter.value.signDate || '').trim()
  if (sd) return sd
  if (editing.value) return '（保存后自动取发布当天）'
  const at = letter.value.publishedAt
  return at ? formatDateTime(at) : ''
})

const canSubmit = computed(() => Boolean(form.title.trim() && form.content.trim()) && !notFound.value)

const goEdit = () => {
  editing.value = true
}

const submit = async () => {
  if (!canSubmit.value || submitting.value) return
  submitting.value = true
  try {
    const payload = {
      title: form.title.trim(),
      salutation: form.salutation.trim(),
      content: form.content.trim(),
      signature: form.signature.trim(),
      signDate: form.signDate.trim()
    }
    const saved = isEditRoute
      ? await updateAdminAnnouncement(route.params.id, payload)
      : await createAdminAnnouncement(payload)
    item.value = saved
    showSuccessToast(isEditRoute ? '公告已重新发布' : '公告已发布')
    editing.value = false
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
      <router-link to="/admin/announcements" class="admin-back-link"><van-icon name="arrow-left" /> 返回公告列表</router-link>
      <div class="admin-toolbar-spacer"></div>
      <template v-if="!editing">
        <van-button v-if="item && item.status !== 'OFFLINE'" size="small" round plain type="primary" icon="edit" @click="goEdit">编辑并重新发布</van-button>
      </template>
      <template v-else>
        <van-button size="small" round type="primary" :loading="submitting" :disabled="!canSubmit" @click="submit">
          {{ isEditRoute ? '保存并重新发布' : '发布公告' }}
        </van-button>
      </template>
    </div>

    <div v-if="loading" class="admin-card"><van-skeleton title :row="8" style="padding: 16px;" /></div>

    <template v-else-if="notFound">
      <div class="notice notice--warn mb-12">
        <van-icon name="warning-o" />
        <span>没有找到这条公告，可能已被删除或尚未同步。请返回列表刷新后重试。</span>
      </div>
      <van-button size="small" round @click="router.replace('/admin/announcements')">返回公告列表</van-button>
    </template>

    <template v-else>
      <!-- 编辑态：表单在上，书信纸实时预览在下 -->
      <van-form v-if="editing" class="admin-card" @submit="submit">
        <div class="card-title" style="padding: 16px 16px 0;">{{ isEditRoute ? '编辑公告（重新发布）' : '发布新公告' }}</div>
        <van-field
          v-model="form.title"
          label="标题"
          placeholder="请输入公告标题（必填）"
          maxlength="200"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入公告标题' }]"
        />
        <van-field
          v-model="form.salutation"
          label="称呼"
          placeholder="例如：各位用户 / 尊敬的用户（可留空）"
          maxlength="200"
        />
        <van-field
          v-model="form.content"
          label="正文"
          type="textarea"
          rows="8"
          autosize
          show-word-limit
          maxlength="20000"
          placeholder="请输入公告正文（必填）"
          :rules="[{ validator: (value) => Boolean(value.trim()), message: '请输入公告正文' }]"
        />
        <van-field
          v-model="form.signature"
          label="落款署名"
          placeholder="例如：家庭用药提醒系统（可留空）"
          maxlength="200"
        />
        <van-field
          v-model="form.signDate"
          label="落款日期"
          placeholder="例如：2026年12月30日（留空自动用发布日期）"
          maxlength="100"
        />
        <div class="notice notice--plain" style="margin: 12px 16px 0;">
          <van-icon name="info-o" />
          <span>{{ isEditRoute ? '保存后将立即替换旧的已发布公告并在用户端生效。' : '发布后立即在用户端生效。' }}</span>
        </div>
      </van-form>

      <!-- 书信纸：管理员看到的版式与用户端一致 -->
      <div class="admin-card" style="padding: 0;">
        <div class="letter-caption">
          <van-icon name="eye-o" />
          <span>{{ editing ? '用户端预览（管理员看到的内容与用户端一致）' : '公告详情（与用户端展示一致）' }}</span>
        </div>
        <div class="letter-paper">
          <div class="letter-head">
            <div class="letter-title">{{ letter.title || '（未填写标题）' }}</div>
            <div class="letter-meta">
              <span v-if="item && !editing" class="letter-badge">{{ adminAnnouncementStatusLabels[item.status] || item.status }}</span>
              <span class="letter-date">{{ displayDate }}</span>
            </div>
          </div>

          <div v-if="letter.salutation" class="letter-salutation">{{ letter.salutation }}</div>

          <div class="letter-body">{{ letter.content || '（暂无正文）' }}</div>

          <div class="letter-closing">
            <div v-if="letter.signature" class="letter-signature">{{ letter.signature }}</div>
            <div v-if="signDateText" class="letter-sign-date">{{ signDateText }}</div>
          </div>

          <div class="letter-footnote">本公告仅供系统通知与用药资料说明参考，不提供诊断、处方或剂量建议。</div>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.letter-caption {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 12px 16px;
  color: #8a94a6;
  font-size: 13px;
  border-bottom: 1px solid #f0f2f5;
}

.letter-paper {
  padding: 32px 28px 28px;
  background: #fff;
}

.letter-head {
  text-align: center;
  margin-bottom: 20px;
}

.letter-title {
  font-size: 20px;
  font-weight: 600;
  color: #1f2329;
  line-height: 1.4;
}

.letter-meta {
  margin-top: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  font-size: 12px;
  color: #8a94a6;
}

.letter-badge {
  display: inline-block;
  padding: 1px 8px;
  border-radius: 10px;
  background: #eef3ff;
  color: #2f6bff;
  font-size: 12px;
}

.letter-salutation {
  font-size: 15px;
  font-weight: 600;
  color: #1f2329;
  margin-bottom: 14px;
}

.letter-body {
  font-size: 15px;
  line-height: 1.9;
  color: #3a3f47;
  white-space: pre-wrap;
  word-break: break-word;
}

.letter-closing {
  margin-top: 28px;
  text-align: right;
}

.letter-signature {
  font-size: 15px;
  font-weight: 500;
  color: #1f2329;
}

.letter-sign-date {
  margin-top: 6px;
  font-size: 12px;
  color: #8a94a6;
}

.letter-footnote {
  margin-top: 24px;
  padding-top: 12px;
  border-top: 1px dashed #e5e8ec;
  font-size: 12px;
  color: #b0b6bf;
  line-height: 1.6;
}
</style>
