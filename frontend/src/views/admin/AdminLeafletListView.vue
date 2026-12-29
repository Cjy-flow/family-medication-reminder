<script setup>
import { computed, onMounted, ref } from 'vue'
import { showConfirmDialog, showSuccessToast } from 'vant'
import { isDemoAccountSession } from '../../api/request'
import { listAdminMedicines, listLeaflets, createLeaflet, updateLeaflet, setLeafletStatus } from '../../api/admin'

const medicines = ref([])
const selected = ref('')
const entries = ref([])
const loading = ref(false)
const saving = ref(false)
const failed = ref(false)
const editor = ref(null)
const labels = { DRAFT: '草稿', PUBLISHED: '已发布', RETIRED: '已下架' }
const required = [{ required: true, message: '请填写此项' }]
const medicine = computed(() => medicines.value.find(item => item.id === selected.value))

async function load() {
  // 模拟令牌不能访问真实审核接口，避免 401 使整个演示会话失效。
  if (isDemoAccountSession()) {
    failed.value = true
    entries.value = []
    return
  }
  loading.value = true
  failed.value = false
  entries.value = []
  try {
    if (!medicines.value.length) {
      medicines.value = await listAdminMedicines()
      selected.value = medicines.value[0]?.id || ''
    }
    if (selected.value) entries.value = await listLeaflets(selected.value)
  } catch {
    failed.value = true
  } finally {
    loading.value = false
  }
}
onMounted(load)

async function mutate(action) {
  if (saving.value) return
  saving.value = true
  try {
    await action()
    editor.value = null
    showSuccessToast('已保存')
    await load()
  } catch {
    // 请求层显示服务端错误，保留原输入。
  } finally {
    saving.value = false
  }
}

function save() {
  const { id, title, versionLabel, content } = editor.value
  const data = { title, versionLabel, content }
  return mutate(() => id ? updateLeaflet(id, data) : createLeaflet(selected.value, data))
}

async function change(row, status) {
  try {
    await showConfirmDialog({ title: labels[status], message: '确认将「' + row.title + '」' + row.versionLabel + ' 的状态改为“' + labels[status] + '”？' })
  } catch { return }
  return mutate(() => setLeafletStatus(row.id, status))
}
</script>

<template>
  <section>
    <div class="admin-toolbar">
      <select v-model="selected" aria-label="选择药品" :disabled="loading || saving" @change="load">
        <option v-for="item in medicines" :key="item.id" :value="item.id">
          {{ item.displayName || item.name }} · {{ item.spec || item.barcode || item.id }}
        </option>
      </select>
      <van-button type="primary" size="small" round icon="plus" :disabled="!medicine || loading || saving || failed"
                  @click="editor = { title: '', versionLabel: '', content: '' }">新增说明书</van-button>
    </div>
    <van-loading v-if="loading" />
    <van-empty v-else-if="failed" description="说明书读取失败，请连接后台并使用管理员账号登录">
      <van-button size="small" @click="load">重试</van-button>
    </van-empty>
    <van-empty v-else-if="!entries.length" :description="medicine ? '该药品暂无说明书' : '请先添加药品资料'" />
    <article v-for="row in entries" :key="row.id">
      <van-tag :type="row.status === 'PUBLISHED' ? 'success' : 'default'">{{ labels[row.status] }}</van-tag>
      <strong>{{ row.title }} · {{ row.versionLabel }}</strong>
      <p>审核人 {{ row.reviewerName || row.reviewedBy || '—' }}　发布时间 {{ row.publishedAt?.replace('T', ' ') || '—' }}</p>
      <details><summary>查看正文</summary><p class="content">{{ row.content }}</p></details>
      <van-button size="small" :disabled="saving" @click="editor = { ...row }">编辑</van-button>
      <van-button v-if="row.status !== 'PUBLISHED'" size="small" type="primary" :disabled="saving" @click="change(row, 'PUBLISHED')">发布</van-button>
      <van-button v-else size="small" type="danger" plain :disabled="saving" @click="change(row, 'RETIRED')">下架</van-button>
      <van-button v-if="row.status !== 'DRAFT'" size="small" :disabled="saving" @click="change(row, 'DRAFT')">转草稿</van-button>
    </article>
    <van-popup :show="!!editor" round :close-on-click-overlay="false" :style="{ width: 'min(94vw, 600px)', maxHeight: '90vh' }">
      <van-form v-if="editor" @submit="save">
        <h3>{{ editor.id ? '编辑说明书' : '新增说明书' }} · {{ medicine.displayName || medicine.name }}</h3>
        <p v-if="editor.status === 'PUBLISHED'">保存后立即更新已发布内容并记录本次审核。</p>
        <van-field v-model.trim="editor.title" label="标题 / 来源" maxlength="200" :rules="required" />
        <van-field v-model.trim="editor.versionLabel" label="版本号" maxlength="64" :rules="required" />
        <van-field v-model="editor.content" type="textarea" rows="9" label="正文" :rules="required" />
        <van-button native-type="button" :disabled="saving" @click="editor = null">取消</van-button>
        <van-button type="primary" native-type="submit" :loading="saving">{{ editor.id ? '保存修改' : '保存草稿' }}</van-button>
      </van-form>
    </van-popup>
  </section>
</template>

<style scoped>
select { padding: 8px; max-width: 65%; border: 1px solid #dde4ef; border-radius: 8px; background: white; }
article, .van-form { padding: 18px; background: white; border-radius: 12px; overflow-wrap: anywhere; }
article { margin-top: 12px; }
strong { margin-left: 8px; }
p { color: #586781; font-size: 14px; }
.content { white-space: pre-wrap; }
summary { cursor: pointer; }
.van-button { margin: 10px 8px 0 0; }
</style>
